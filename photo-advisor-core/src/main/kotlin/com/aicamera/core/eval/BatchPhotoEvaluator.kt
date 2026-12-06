package com.aicamera.core.eval

import com.aicamera.core.AdvisorEngine
import com.aicamera.core.geometry.CompositionGeometryEngine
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
import java.util.Locale
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 桌面端照片批测 + 同模型 v1.0.0 vs v1.0.1 A/B 可视化评测工具：
 * 用法：
 *   AICAMERA_API_KEY="sk-xxx" ./gradlew :photo-advisor-core:run --args="/path/to/photos"
 *   AICAMERA_API_KEY="sk-xxx" ./gradlew :photo-advisor-core:run --args="--ab /path/to/photos"
 * 可选环境变量：
 *   AICAMERA_PROVIDER=QWEN_FLASH | DOUBAO_VISION | ZHIPU_GLM
 *   AICAMERA_MODEL=qwen3-vl-plus
 *   AICAMERA_BASE_URL=https://...
 *   AICAMERA_EVAL_AB=1
 */
fun main(args: Array<String>) {
    val abFlag = args.any { it == "--ab" } || System.getenv("AICAMERA_EVAL_AB") == "1"
    val inputDirPath = args.firstOrNull { it != "--ab" } ?: run {
        println("用法: AICAMERA_API_KEY=\"sk-xxx\" ./gradlew :photo-advisor-core:run --args=\"[--ab] <照片目录路径>\"")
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
        println("未找到可测试的图片文件（支持 jpg/jpeg/png/webp）")
        return
    }

    val outputDir = File("eval_output").apply { mkdirs() }
    if (abFlag) {
        runAbEvaluation(engine, model, config, imageFiles, outputDir)
    } else {
        runSinglePass(engine, model, config, imageFiles, outputDir)
    }
}

private fun runSinglePass(
    engine: AdvisorEngine,
    model: String,
    config: ProviderConfig,
    imageFiles: List<File>,
    outputDir: File
) {
    println("=== aiCamera 批测开始 (v1.0.1 内核) | 模型: $model | 共 ${imageFiles.size} 张图片 ===")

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
            val annotated = renderAdviceOverlay(original, advice, badge = "v1.0.1")
            val outFile = File(outputDir, "${file.nameWithoutExtension}_advice.jpg")
            ImageIO.write(annotated, "jpg", outFile)
            println("OK | ${advice.latencyMs}ms | ${advice.usageTokens} tok | [${advice.diagnosis}] ${advice.moveHint} (${advice.plainParamSummary}) | LUT=${advice.recommendedLutId ?: "无"} -> ${outFile.path}")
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

private data class AbEvalRow(
    val fileName: String,
    val imageRelPath: String,
    val v1: PhotoAdvice?,
    val v2: PhotoAdvice?,
    val v1Consistent: Boolean,
    val v2Consistent: Boolean,
    val distractorAvoided: Boolean,
    val hasDistinctAlt: Boolean
)

private fun runAbEvaluation(
    engine: AdvisorEngine,
    model: String,
    config: ProviderConfig,
    imageFiles: List<File>,
    outputDir: File
) {
    val abDir = File(outputDir, "ab_compare").apply { mkdirs() }
    println("=== aiCamera 同模型 A/B 对比评测 (v1.0.0 vs v1.0.1) | 模型: $model | 共 ${imageFiles.size} 张 ===")

    val rows = mutableListOf<AbEvalRow>()
    for (file in imageFiles) {
        val original = ImageIO.read(file) ?: continue
        val meta = computeOfflineLuminanceMeta(original)
        val compressed = compressToJpeg(original, config.maxLongEdgePx, config.jpegQuality)

        print("A/B 评测: ${file.name} ... ")
        val v1Advice = engine.analyzeFrameV1(compressed, meta).getOrNull()
        val v2Advice = engine.analyzeFrame(compressed, meta).getOrNull()

        val v1Consistent = v1Advice?.let {
            CompositionGeometryEngine.isDirectionConsistent(it.cropBox, it.moveHint)
        } ?: false
        val v2Consistent = v2Advice?.let {
            CompositionGeometryEngine.isDirectionConsistent(it.cropBox, it.moveHint)
        } ?: false
        val distractorAvoided = v2Advice?.distractor?.let { d ->
            val b = v2Advice.cropBox
            !(d.box.x1 >= b.x1 && d.box.x2 <= b.x2 && d.box.y1 >= b.y1 && d.box.y2 <= b.y2)
        } ?: true
        val hasDistinctAlt = v2Advice?.altPlan != null

        val abName = "${file.nameWithoutExtension}_ab.jpg"
        if (v1Advice != null && v2Advice != null) {
            val left = renderAdviceOverlay(original, v1Advice, badge = "v1.0.0 (基线)")
            val right = renderAdviceOverlay(original, v2Advice, badge = "v1.0.1 (AI v2)")
            val combined = stitchSideBySide(left, right)
            ImageIO.write(combined, "jpg", File(abDir, abName))
            println("OK | v1=${v1Advice.usageTokens}tok(${v1Advice.latencyMs}ms) vs v2=${v2Advice.usageTokens}tok(${v2Advice.latencyMs}ms) | alt=${hasDistinctAlt} | lut=${v2Advice.recommendedLutId ?: "-"}")
        } else {
            println("部分或全部失败")
        }

        rows.add(
            AbEvalRow(
                fileName = file.name,
                imageRelPath = "ab_compare/$abName",
                v1 = v1Advice,
                v2 = v2Advice,
                v1Consistent = v1Consistent,
                v2Consistent = v2Consistent,
                distractorAvoided = distractorAvoided,
                hasDistinctAlt = hasDistinctAlt
            )
        )
    }

    val reportFile = File(outputDir, "ab_report.html")
    writeAbHtmlReport(reportFile, model, rows)
    println("=== A/B 评测完成 | HTML 报告已生成: ${reportFile.absolutePath} ===")
}

private fun stitchSideBySide(left: BufferedImage, right: BufferedImage): BufferedImage {
    val gap = 16
    val out = BufferedImage(left.width + right.width + gap, max(left.height, right.height), BufferedImage.TYPE_INT_RGB)
    val g = out.createGraphics()
    g.color = Color(18, 18, 20)
    g.fillRect(0, 0, out.width, out.height)
    g.drawImage(left, 0, 0, null)
    g.drawImage(right, left.width + gap, 0, null)
    g.dispose()
    return out
}

private fun writeAbHtmlReport(reportFile: File, model: String, rows: List<AbEvalRow>) {
    val total = rows.size.coerceAtLeast(1)
    val v1Ok = rows.mapNotNull { it.v1 }
    val v2Ok = rows.mapNotNull { it.v2 }
    val v1AvgTok = if (v1Ok.isNotEmpty()) v1Ok.map { it.usageTokens }.average().roundToInt() else 0
    val v2AvgTok = if (v2Ok.isNotEmpty()) v2Ok.map { it.usageTokens }.average().roundToInt() else 0
    val v1AvgMs = if (v1Ok.isNotEmpty()) v1Ok.map { it.latencyMs }.average().roundToInt() else 0
    val v2AvgMs = if (v2Ok.isNotEmpty()) v2Ok.map { it.latencyMs }.average().roundToInt() else 0
    val v1ConsistRate = (rows.count { it.v1Consistent } * 100) / total
    val v2ConsistRate = (rows.count { it.v2Consistent } * 100) / total
    val altRate = (rows.count { it.hasDistinctAlt } * 100) / total
    val avoidRate = (rows.count { it.distractorAvoided } * 100) / total

    val html = buildString {
        appendLine("<!DOCTYPE html><html lang='zh-CN'><head><meta charset='utf-8'>")
        appendLine("<title>aiCamera 同模型 A/B 评测报告 ($model)</title>")
        appendLine("<style>body{font-family:-apple-system,sans-serif;background:#111214;color:#eee;padding:24px;} .card{background:#1c1d21;border-radius:14px;padding:16px;margin:16px 0;} .kpi{display:flex;gap:16px;flex-wrap:wrap;} .kpi div{background:#25272d;padding:12px 16px;border-radius:10px;} img{max-width:100%;border-radius:10px;margin-top:10px;} .tag{color:#f5b942;font-weight:600;}</style></head><body>")
        appendLine("<h1>aiCamera 同模型 A/B 评测报告（模型：$model）</h1>")
        appendLine("<div class='kpi'>")
        appendLine("<div>样本数：<b>${rows.size}</b></div>")
        appendLine("<div>框-文方向自洽率：v1 <b>$v1ConsistRate%</b> → v2 <b class='tag'>$v2ConsistRate%</b></div>")
        appendLine("<div>双方案差异有效率：<b class='tag'>$altRate%</b></div>")
        appendLine("<div>干扰物避让率：<b class='tag'>$avoidRate%</b></div>")
        appendLine("<div>平均耗时：v1 <b>${v1AvgMs}ms</b> vs v2 <b>${v2AvgMs}ms</b></div>")
        appendLine("<div>平均 Token：v1 <b>$v1AvgTok</b> vs v2 <b>$v2AvgTok</b></div>")
        appendLine("</div>")
        for (row in rows) {
            appendLine("<div class='card'>")
            appendLine("<h3>${row.fileName}</h3>")
            appendLine("<p><b>v1.0.0：</b>${row.v1?.moveHint ?: "失败"} (${row.v1?.plainParamSummary ?: "-"})</p>")
            appendLine("<p><b>v1.0.1：</b><span class='tag'>[${row.v2?.sceneType ?: "-"}] ${row.v2?.diagnosis ?: "-"}</span> | 方案1：${row.v2?.moveHint ?: "-"} (${row.v2?.plainParamSummary ?: "-"}) | 方案2：${row.v2?.altPlan?.moveHint ?: "无"} | 推荐风格：${row.v2?.recommendedLutId ?: "无"}</p>")
            appendLine("<img src='${row.imageRelPath}'/>")
            appendLine("</div>")
        }
        appendLine("</body></html>")
    }
    reportFile.writeText(html, Charsets.UTF_8)
}

private fun computeOfflineLuminanceMeta(image: BufferedImage): FrameMeta {
    val gridSums = LongArray(9)
    val gridCounts = IntArray(9)
    var total = 0
    var highlights = 0
    var shadows = 0
    val stepX = max(1, image.width / 80)
    val stepY = max(1, image.height / 80)

    var y = 0
    while (y < image.height) {
        val gy = ((y * 3) / image.height).coerceIn(0, 2)
        var x = 0
        while (x < image.width) {
            val gx = ((x * 3) / image.width).coerceIn(0, 2)
            val rgb = image.getRGB(x, y)
            val r = (rgb shr 16) and 0xFF
            val g = (rgb shr 8) and 0xFF
            val b = rgb and 0xFF
            val luma = (0.299 * r + 0.587 * g + 0.114 * b).roundToInt()
            if (luma > 240) highlights++
            if (luma < 30) shadows++
            val cell = gy * 3 + gx
            gridSums[cell] += luma.toLong()
            gridCounts[cell]++
            total++
            x += stepX
        }
        y += stepY
    }

    val means = FloatArray(9) { idx ->
        if (gridCounts[idx] > 0) gridSums[idx].toFloat() / gridCounts[idx] else 128f
    }
    val centerMean = means[4]
    val edgeMean = (means[0] + means[1] + means[2] + means[3] + means[5] + means[6] + means[7] + means[8]) / 8f
    val topMean = (means[0] + means[1] + means[2]) / 3f
    val leftMean = (means[0] + means[3] + means[6]) / 3f
    val rightMean = (means[2] + means[5] + means[8]) / 3f

    val highRatio = if (total > 0) highlights.toFloat() / total else 0f
    val shadowRatio = if (total > 0) shadows.toFloat() / total else 0f

    val lightingSummary = when {
        edgeMean - centerMean > 36f && centerMean < 105f -> "逆光主体偏暗"
        topMean - centerMean > 48f && highRatio > 0.10f -> "顶部高光偏亮"
        abs(leftMean - rightMean) > 42f -> if (leftMean > rightMean) "左侧强光右侧偏暗" else "右侧强光左侧偏暗"
        highRatio > 0.16f -> "整体高光过曝"
        shadowRatio > 0.38f -> "整体画面偏暗"
        else -> "光比均衡"
    }

    return FrameMeta(
        currentZoom = 1.0f,
        minZoom = 0.6f,
        maxZoom = 10.0f,
        highlightRatio = highRatio,
        shadowRatio = shadowRatio,
        lightingSummary = lightingSummary,
        installedLutTags = listOf(
            "fuji_classic_neg:富士·经典负片",
            "fuji_classic_chrome:富士·经典正片",
            "kodak_portra_400:柯达·Portra 400",
            "insta360_vivid_day:Insta360·鲜明旅拍",
            "leica_mono_hc:徕卡·高反差黑白",
            "cinema_teal_orange:电影·青橙质感"
        )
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

private fun renderAdviceOverlay(
    original: BufferedImage,
    advice: PhotoAdvice,
    badge: String = ""
): BufferedImage {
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

    g.color = Color(0, 0, 0, 110)
    g.fillRect(0, 0, w, y1)
    g.fillRect(0, y2, w, h - y2)
    g.fillRect(0, y1, x1, boxH)
    g.fillRect(x2, y1, w - x2, boxH)

    val amber = Color(0xF5, 0xB9, 0x42)
    val strokePx = max(3f, minOf(w, h) * 0.006f)
    val cornerLen = max(24, (minOf(boxW, boxH) * 0.12).roundToInt())

    g.color = Color(0xF5, 0xB9, 0x42, 120)
    g.stroke = BasicStroke(max(1.5f, strokePx * 0.35f))
    g.drawRect(x1, y1, boxW, boxH)

    g.color = amber
    g.stroke = BasicStroke(strokePx, BasicStroke.CAP_SQUARE, BasicStroke.JOIN_MITER)
    g.drawLine(x1, y1, x1 + cornerLen, y1)
    g.drawLine(x1, y1, x1, y1 + cornerLen)
    g.drawLine(x2, y1, x2 - cornerLen, y1)
    g.drawLine(x2, y1, x2, y1 + cornerLen)
    g.drawLine(x1, y2, x1 + cornerLen, y2)
    g.drawLine(x1, y2, x1, y2 - cornerLen)
    g.drawLine(x2, y2, x2 - cornerLen, y2)
    g.drawLine(x2, y2, x2, y2 - cornerLen)

    // 干扰物虚线标注
    advice.distractor?.let { dist ->
        val dx1 = (dist.box.x1 * w).roundToInt()
        val dy1 = (dist.box.y1 * h).roundToInt()
        val dx2 = (dist.box.x2 * w).roundToInt()
        val dy2 = (dist.box.y2 * h).roundToInt()
        g.color = Color(0xFF, 0x6B, 0x57)
        g.stroke = BasicStroke(
            max(2f, strokePx * 0.6f),
            BasicStroke.CAP_BUTT,
            BasicStroke.JOIN_MITER,
            10f,
            floatArrayOf(12f, 8f),
            0f
        )
        g.drawRect(dx1, dy1, max(1, dx2 - dx1), max(1, dy2 - dy1))
    }

    // 方案 2 淡虚线标注
    advice.altPlan?.let { alt ->
        val ax1 = (alt.cropBox.x1 * w).roundToInt()
        val ay1 = (alt.cropBox.y1 * h).roundToInt()
        val ax2 = (alt.cropBox.x2 * w).roundToInt()
        val ay2 = (alt.cropBox.y2 * h).roundToInt()
        g.color = Color(0x34, 0xD3, 0x99, 180)
        g.stroke = BasicStroke(
            max(1.8f, strokePx * 0.45f),
            BasicStroke.CAP_BUTT,
            BasicStroke.JOIN_MITER,
            10f,
            floatArrayOf(10f, 8f),
            0f
        )
        g.drawRect(ax1, ay1, max(1, ax2 - ax1), max(1, ay2 - ay1))
    }

    val fx = (advice.focusPoint.x * w).roundToInt()
    val fy = (advice.focusPoint.y * h).roundToInt()
    val fSize = max(20, (minOf(w, h) * 0.05).roundToInt())
    g.color = amber
    g.stroke = BasicStroke(max(2f, strokePx * 0.5f))
    g.drawRoundRect(fx - fSize / 2, fy - fSize / 2, fSize, fSize, 8, 8)

    if (badge.isNotBlank()) {
        val pad = max(14, (w * 0.025).roundToInt())
        val tagH = max(38, (h * 0.052).roundToInt())
        g.color = Color(20, 20, 20, 210)
        g.fillRoundRect(pad, pad, max(180, (w * 0.28).roundToInt()), tagH, 14, 14)
        g.font = Font("PingFang SC", Font.BOLD, max(16, (tagH * 0.45).roundToInt()))
        g.color = amber
        g.drawString(badge, pad + 14, pad + (tagH * 0.68).roundToInt())
    }

    val barH = max(56, (h * 0.085).roundToInt())
    val pad = max(16, (w * 0.03).roundToInt())
    g.color = Color(20, 20, 20, 215)
    g.fillRoundRect(pad, h - barH - pad, w - pad * 2, barH, 20, 20)

    val fontSize = max(17, (barH * 0.32).roundToInt())
    g.font = Font("PingFang SC", Font.BOLD, fontSize)
    g.color = Color.WHITE
    val diagPrefix = if (advice.diagnosis.isNotBlank()) "[${advice.diagnosis}] " else ""
    g.drawString("$diagPrefix${advice.moveHint}  |  ${advice.plainParamSummary}", pad * 2, h - pad - (barH * 0.38).roundToInt())

    g.dispose()
    return out
}
