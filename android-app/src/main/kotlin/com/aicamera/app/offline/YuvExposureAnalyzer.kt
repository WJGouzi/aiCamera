package com.aicamera.app.offline

import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import kotlin.math.abs

data class ExposureStats(
    val highlightRatio: Float = 0f,
    val shadowRatio: Float = 0f,
    val centerMeanLuma: Float = 128f,
    val edgeMeanLuma: Float = 128f,
    val lightingSummary: String = "光比均衡",
    val plainHint: String? = null
)

/**
 * B 引擎（纯离线 0 Token）：
 * 每 500ms 抽样一次预览帧的 Y（亮度）平面，计算 3x3 九宫格分区测光，
 * 自动识别逆光主体偏暗、顶部过亮、左右强侧光及整体过曝/欠曝，并输出大白话提醒。
 */
class YuvExposureAnalyzer(
    private val onStats: (ExposureStats) -> Unit
) : ImageAnalysis.Analyzer {

    private var lastAnalyzedMs = 0L
    private val gridSums = LongArray(9)
    private val gridCounts = IntArray(9)
    private val gridMeans = FloatArray(9)

    override fun analyze(image: ImageProxy) {
        val now = System.currentTimeMillis()
        if (now - lastAnalyzedMs < 500L) {
            image.close()
            return
        }
        lastAnalyzedMs = now

        try {
            val yPlane = image.planes.firstOrNull() ?: return
            val buffer = yPlane.buffer
            val rowStride = yPlane.rowStride
            val width = image.width
            val height = image.height
            if (width <= 0 || height <= 0) return

            gridSums.fill(0L)
            gridCounts.fill(0)

            var total = 0
            var highlights = 0
            var shadows = 0
            val rotation = image.imageInfo.rotationDegrees

            val step = 8
            var y = 0
            while (y < height) {
                val rowOffset = y * rowStride
                val normY = y.toFloat() / height
                var x = 0
                while (x < width) {
                    val index = rowOffset + x
                    if (index < buffer.limit()) {
                        val luma = buffer.get(index).toInt() and 0xFF
                        if (luma > 240) highlights++
                        if (luma < 30) shadows++
                        total++

                        val normX = x.toFloat() / width
                        // 映射到竖屏正向 3x3 宫格
                        val (ux, uy) = mapToPortraitCoords(normX, normY, rotation)
                        val gx = (ux * 3f).toInt().coerceIn(0, 2)
                        val gy = (uy * 3f).toInt().coerceIn(0, 2)
                        val cell = gy * 3 + gx
                        gridSums[cell] += luma.toLong()
                        gridCounts[cell]++
                    }
                    x += step
                }
                y += step
            }

            if (total > 0) {
                for (i in 0 until 9) {
                    gridMeans[i] = if (gridCounts[i] > 0) gridSums[i].toFloat() / gridCounts[i] else 128f
                }
                val centerMean = gridMeans[4]
                val edgeMean = (gridMeans[0] + gridMeans[1] + gridMeans[2] +
                    gridMeans[3] + gridMeans[5] + gridMeans[6] + gridMeans[7] + gridMeans[8]) / 8f
                val topMean = (gridMeans[0] + gridMeans[1] + gridMeans[2]) / 3f
                val leftMean = (gridMeans[0] + gridMeans[3] + gridMeans[6]) / 3f
                val rightMean = (gridMeans[2] + gridMeans[5] + gridMeans[8]) / 3f

                val highRatio = highlights.toFloat() / total
                val lowRatio = shadows.toFloat() / total

                val lightingSummary = when {
                    edgeMean - centerMean > 38f && centerMean < 105f -> "逆光主体偏暗"
                    topMean - centerMean > 50f && highRatio > 0.10f -> "顶部高光偏亮"
                    abs(leftMean - rightMean) > 44f ->
                        if (leftMean > rightMean) "左侧强光右侧偏暗" else "右侧强光左侧偏暗"
                    highRatio > 0.16f -> "整体高光过曝"
                    lowRatio > 0.38f -> "整体画面偏暗"
                    else -> "光比均衡"
                }

                val hint = when {
                    lightingSummary == "逆光主体偏暗" -> "逆光偏暗，建议提亮或侧转借光"
                    highRatio > 0.16f -> "有点亮，建议压暗一点"
                    lowRatio > 0.38f -> "画面偏暗，建议提亮一点"
                    else -> null
                }

                onStats(
                    ExposureStats(
                        highlightRatio = highRatio,
                        shadowRatio = lowRatio,
                        centerMeanLuma = centerMean,
                        edgeMeanLuma = edgeMean,
                        lightingSummary = lightingSummary,
                        plainHint = hint
                    )
                )
            }
        } finally {
            image.close()
        }
    }

    private fun mapToPortraitCoords(nx: Float, ny: Float, rotationDegrees: Int): Pair<Float, Float> {
        return when (rotationDegrees) {
            90 -> (1f - ny) to nx
            180 -> (1f - nx) to (1f - ny)
            270 -> ny to (1f - nx)
            else -> nx to ny
        }
    }
}
