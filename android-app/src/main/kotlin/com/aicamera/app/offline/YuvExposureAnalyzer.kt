package com.aicamera.app.offline

import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy

data class ExposureStats(
    val highlightRatio: Float = 0f,
    val shadowRatio: Float = 0f,
    val plainHint: String? = null
)

/**
 * B 引擎（纯离线 0 Token）：
 * 每 500ms 抽样一次预览帧的 Y（亮度）平面，零内存分配判断过曝/欠曝，并输出大白话提醒。
 */
class YuvExposureAnalyzer(
    private val onStats: (ExposureStats) -> Unit
) : ImageAnalysis.Analyzer {

    private var lastAnalyzedMs = 0L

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

            var total = 0
            var highlights = 0
            var shadows = 0

            val step = 8
            var y = 0
            while (y < height) {
                val rowOffset = y * rowStride
                var x = 0
                while (x < width) {
                    val index = rowOffset + x
                    if (index < buffer.limit()) {
                        val luma = buffer.get(index).toInt() and 0xFF
                        if (luma > 240) highlights++
                        if (luma < 30) shadows++
                        total++
                    }
                    x += step
                }
                y += step
            }

            if (total > 0) {
                val highRatio = highlights.toFloat() / total
                val lowRatio = shadows.toFloat() / total
                val hint = when {
                    highRatio > 0.16f -> "有点亮，建议压暗一点"
                    lowRatio > 0.38f -> "画面偏暗，建议提亮一点"
                    else -> null
                }
                onStats(
                    ExposureStats(
                        highlightRatio = highRatio,
                        shadowRatio = lowRatio,
                        plainHint = hint
                    )
                )
            }
        } finally {
            image.close()
        }
    }
}
