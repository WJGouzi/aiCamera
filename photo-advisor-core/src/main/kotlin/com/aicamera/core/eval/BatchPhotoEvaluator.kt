package com.aicamera.core.eval

import com.aicamera.core.AdvisorEngine
import com.aicamera.core.model.FrameMeta
import com.aicamera.core.model.PhotoAdvice
import com.aicamera.core.model.ProviderConfig
import com.aicamera.core.model.ProviderPreset
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 桌面端照片批测 + 可视化画框验证工具：
 * 用法：
 *   AICAMERA_API_KEY="sk-xxx" ./gradlew :photo-advisor-core:run --args="/path/to/photos"
 * 可选环境变量：
 *   AICAMERA_PROVIDER=QWEN_FLASH | DOUBAO_VISION | ZHIPU_GLM
 *   AICAMERA_MODEL=qwen-vl-flash
 *   AICAMERA_BASE_URL=https://...
 */
fun main(args: Array<String>) {
    val inputDirPath = args.firstOrNull() ?: run {
        println("用法: AICAMERA_API_KEY=\"sk-xxx\" ./gradlew :photo-advisor-core:run --args=\"<照片目录路径>\"")
        return
    }
    val apiKey = System.getenv("AICAMERA_API_KEY").orEmpty()
    if (apiKey.isBlank()) {
        System.err.println("错误: 请先设置环境变量 AICAMERA_API_KEY（例如阿里云百炼 API Key）")
        return
    }

    val presetName = System.getenv("AICAMERA_PROVIDER")?.uppercase() ?: ProviderPreset.QWEN_FLASH.name
    val preset = ProviderPreset.entries.find { it.name == presetName } ?: ProviderPreset.QWEN_FLASH
    val baseUrl = System.getenv("AICAMERA_BASE_URL")?.takeIf { it.isNotBlank() } ?: preset.baseUrl
    val model = System.getenv("AICAMERA_MODEL")?.takeIf { it.isNotBlank() } ?: preset.defaultModel

    val config = ProviderConfig(
        baseUrl = baseUrl,
        apiKey = apiKey,
        model = model
    )
    val engine = AdvisorEngine(config)

    val inputDir = File(inputDirPath)
    if (!inputDir.exists()) {
        System.err.println("错误: 路径不存在 -> ${inputDir.absolutePath}")
        return
    }

    val imageFiles = if (inputDir.isFile) {
        listOf(inputDir)
    } else {
        inputDir.listFiles { f ->
            f.isFile && f.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp")
        }?.sortedBy { it.name }.orEmpty()
    }

    if (imageFiles.isEmpty()) {
        println("未找到可测试的图片文件（支持 jpg/jpeg/png）")
        return
    }

    val outputDir = File("eval_output").apply { mkdirs() }
    println("=== aiCamera 批测开始 | 模型: $model | 共 ${imageFiles.size} 张图片 ===")

    var totalTokens = 0
    var totalLatency = 0L
    var successCount = 0

    for (file in imageFiles) {
        val original = ImageIO.read(file)
        if (original == null) {
            println("[跳过] 无法读取图片: ${file.name}")
            continue
        }
        val meta = computeOfflineLuminanceMeta(original)
        val compressedBytes = compressToJpeg(original, config.maxLongEdgePx, config.jpegQuality)

        print("分析中: ${file.name} (${compressedBytes.size / 1024}KB) ... ")
        val result = engine.analyzeFrame(compressedBytes, meta)
        result.onSuccess { advice ->
            successCount++
            totalTokens += advice.usageTokens
            totalLatency += advice.latencyMs
            val annotated = renderAdviceOverlay(original, advice)
            val outFile = File(outputDir, "${file.nameWithoutExtension}_advice.jpg")
            ImageIO.write(annotated, "jpg", outFile)
            println("OK | ${advice.latencyMs}ms | ${advice.usageTokens} tok | ${advice.moveHint} (${advice.plainParamSummary}) -> ${outFile.path}")
        }.onFailure { err ->
            println("失败: ${err.message}")
        }
    }

    if (successCount > 0) {
        val avgTok = totalTokens / successCount
        val avgMs = totalLatency / successCount
        println("=== 批测完成 | 成功 $successCount/${imageFiles.size} | 平均耗时 ${avgMs}ms | 平均消耗 $avgTok tokens/次 ===")
        println("可视化效果图已输出至: ${outputDir.absolutePath}")
    }
}

private fun computeOfflineLuminanceMeta(image: BufferedImage): FrameMeta {
    var total = 0
    var highlights = 0
    var shadows = 0
    val stepX = max(1, image.width / 80)
    val stepY = max(1, image.height / 80)

    var y = 0
    while (y < image.height) {
        var x = 0
        while (x < image.width) {
            val rgb = image.getRGB(x, y)
            val r = (rgb shr 16) and 0xFF
            val g = (rgb shr 8) and 0xFF
            val b = rgb and 0xFF
            val luma = (0.299 * r + 0.587 * g + 0.114 * b).roundToInt()
            if (luma > 240) highlights++
            if (luma < 30) shadows++
            total++
            x += stepX
        }
        y += stepY
    }

    return FrameMeta(
        currentZoom = 1.0f,
        minZoom = 0.6f,
        maxZoom = 10.0f,
        highlightRatio = if (total > 0) highlights.toFloat() / total else 0f,
        shadowRatio = if (total > 0) shadows.toFloat() / total else 0f
    )
}

private fun compressToJpeg(source: BufferedImage, maxLongEdge: Int, qualityPercent: Int): ByteArray {
    val longEdge = max(source.width, source.height)
    val scale = if (longEdge > maxLongEdge) maxLongEdge.toDouble() / longEdge else 1.0
    val targetW = max(1, (source.width * scale).roundToInt())
    val targetH = max(1, (source.height * scale).roundToInt())

    val resized = BufferedImage(targetW, targetH, BufferedImage.TYPE_INT_RGB)
    val g = resized.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
    g.drawImage(source, 0, 0, targetW, targetH, null)
    g.dispose()

    val baos = ByteArrayOutputStream()
    val writer = ImageIO.getImageWritersByFormatName("jpg").next()
    val param = writer.defaultWriteParam.apply {
        compressionMode = ImageWriteParam.MODE_EXPLICIT
        compressionQuality = (qualityPercent.coerceIn(30, 95)) / 100f
    }
    ImageIO.createImageOutputStream(baos).use { ios ->
        writer.output = ios
        writer.write(null, IIOImage(resized, null, null), param)
    }
    writer.dispose()
    return baos.toByteArray()
}

private fun renderAdviceOverlay(original: BufferedImage, advice: PhotoAdvice): BufferedImage {
    val out = BufferedImage(original.width, original.height, BufferedImage.TYPE_INT_RGB)
    val g = out.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    g.drawImage(original, 0, 0, null)

    val w = original.width
    val h = original.height
    val x1 = (advice.cropBox.x1 * w).roundToInt()
    val y1 = (advice.cropBox.y1 * h).roundToInt()
    val x2 = (advice.cropBox.x2 * w).roundToInt()
    val y2 = (advice.cropBox.y2 * h).roundToInt()
    val boxW = max(1, x2 - x1)
    val boxH = max(1, y2 - y1)

    // 1. 柔和压暗取景框外区域
    g.color = Color(0, 0, 0, 110)
    g.fillRect(0, 0, w, y1)
    g.fillRect(0, y2, w, h - y2)
    g.fillRect(0, y1, x1, boxH)
    g.fillRect(x2, y1, w - x2, boxH)

    // 2. 绘制暖琥珀金四角括号（与 vivo X200 Pro mini 蔡司暗黑主题一致）
    val amber = Color(0xF5, 0xB9, 0x42)
    val strokePx = max(3f, minOf(w, h) * 0.006f)
    val cornerLen = max(24, (minOf(boxW, boxH) * 0.12).roundToInt())

    g.color = Color(0xF5, 0xB9, 0x42, 120)
    g.stroke = BasicStroke(max(1.5f, strokePx * 0.35f))
    g.drawRect(x1, y1, boxW, boxH)

    g.color = amber
    g.stroke = BasicStroke(strokePx, BasicStroke.CAP_SQUARE, BasicStroke.JOIN_MITER)
    // Top-left
    g.drawLine(x1, y1, x1 + cornerLen, y1)
    g.drawLine(x1, y1, x1, y1 + cornerLen)
    // Top-right
    g.drawLine(x2, y1, x2 - cornerLen, y1)
    g.drawLine(x2, y1, x2, y1 + cornerLen)
    // Bottom-left
    g.drawLine(x1, y2, x1 + cornerLen, y2)
    g.drawLine(x1, y2, x1, y2 - cornerLen)
    // Bottom-right
    g.drawLine(x2, y2, x2 - cornerLen, y2)
    g.drawLine(x2, y2, x2, y2 - cornerLen)

    // 3. 对焦框
    val fx = (advice.focusPoint.x * w).roundToInt()
    val fy = (advice.focusPoint.y * h).roundToInt()
    val fSize = max(20, (minOf(w, h) * 0.05).roundToInt())
    g.stroke = BasicStroke(max(2f, strokePx * 0.5f))
    g.drawRoundRect(fx - fSize / 2, fy - fSize / 2, fSize, fSize, 8, 8)

    // 4. 底部极简大白话提示条
    val barH = max(56, (h * 0.085).roundToInt())
    val pad = max(16, (w * 0.03).roundToInt())
    g.color = Color(20, 20, 20, 215)
    g.fillRoundRect(pad, h - barH - pad, w - pad * 2, barH, 20, 20)

    val fontSize = max(18, (barH * 0.34).roundToInt())
    g.font = Font("PingFang SC", Font.BOLD, fontSize)
    g.color = Color.WHITE
    g.drawString("${advice.moveHint}  |  ${advice.plainParamSummary}", pad * 2, h - pad - (barH * 0.38).roundToInt())

    g.dispose()
    return out
}
