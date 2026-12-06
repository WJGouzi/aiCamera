package com.aicamera.app.lut

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 3D LUT CPU 三线性插值处理器：
 * 1. 对 ImageCapture 全像素成片逐行套用 3D LUT（低峰值内存，避免 OOM）
 * 2. 绘制极简色彩样例图并实时渲染风格卡片缩略图
 */
object CubeLutProcessor {

    fun applyToBitmap(
        source: Bitmap,
        lut: CubeLut,
        intensity: Float = 1.0f
    ): Bitmap {
        val blend = intensity.coerceIn(0f, 1f)
        val w = source.width
        val h = source.height
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)

        val size = lut.size
        val maxIdx = size - 1
        val sizeF = maxIdx.toFloat()
        val data = lut.rgbaBytes
        val minR = lut.domainMin[0]
        val minG = lut.domainMin[1]
        val minB = lut.domainMin[2]
        val spanR = (lut.domainMax[0] - minR).takeIf { it > 1e-4f } ?: 1f
        val spanG = (lut.domainMax[1] - minG).takeIf { it > 1e-4f } ?: 1f
        val spanB = (lut.domainMax[2] - minB).takeIf { it > 1e-4f } ?: 1f

        val row = IntArray(w)
        val strideG = size
        val strideB = size * size

        for (y in 0 until h) {
            source.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                val pixel = row[x]
                val a = pixel ushr 24
                val origR = ((pixel ushr 16) and 0xFF) / 255f
                val origG = ((pixel ushr 8) and 0xFF) / 255f
                val origB = (pixel and 0xFF) / 255f

                val nr = ((origR - minR) / spanR).coerceIn(0f, 1f) * sizeF
                val ng = ((origG - minG) / spanG).coerceIn(0f, 1f) * sizeF
                val nb = ((origB - minB) / spanB).coerceIn(0f, 1f) * sizeF

                val r0 = floor(nr).toInt().coerceIn(0, maxIdx)
                val g0 = floor(ng).toInt().coerceIn(0, maxIdx)
                val b0 = floor(nb).toInt().coerceIn(0, maxIdx)
                val r1 = min(r0 + 1, maxIdx)
                val g1 = min(g0 + 1, maxIdx)
                val b1 = min(b0 + 1, maxIdx)

                val fr = nr - r0
                val fg = ng - g0
                val fb = nb - b0

                val i000 = (b0 * strideB + g0 * strideG + r0) * 4
                val i100 = (b0 * strideB + g0 * strideG + r1) * 4
                val i010 = (b0 * strideB + g1 * strideG + r0) * 4
                val i110 = (b0 * strideB + g1 * strideG + r1) * 4
                val i001 = (b1 * strideB + g0 * strideG + r0) * 4
                val i101 = (b1 * strideB + g0 * strideG + r1) * 4
                val i011 = (b1 * strideB + g1 * strideG + r0) * 4
                val i111 = (b1 * strideB + g1 * strideG + r1) * 4

                val lutR = trilinearChannel(data, 0, i000, i100, i010, i110, i001, i101, i011, i111, fr, fg, fb)
                val lutG = trilinearChannel(data, 1, i000, i100, i010, i110, i001, i101, i011, i111, fr, fg, fb)
                val lutB = trilinearChannel(data, 2, i000, i100, i010, i110, i001, i101, i011, i111, fr, fg, fb)

                val finalR = ((origR + (lutR - origR) * blend).coerceIn(0f, 1f) * 255f).roundToInt()
                val finalG = ((origG + (lutG - origG) * blend).coerceIn(0f, 1f) * 255f).roundToInt()
                val finalB = ((origB + (lutB - origB) * blend).coerceIn(0f, 1f) * 255f).roundToInt()

                row[x] = (a shl 24) or (finalR shl 16) or (finalG shl 8) or finalB
            }
            out.setPixels(row, 0, w, 0, y, w, 1)
        }
        return out
    }

    private fun trilinearChannel(
        data: ByteArray,
        offset: Int,
        i000: Int,
        i100: Int,
        i010: Int,
        i110: Int,
        i001: Int,
        i101: Int,
        i011: Int,
        i111: Int,
        fr: Float,
        fg: Float,
        fb: Float
    ): Float {
        val c000 = (data[i000 + offset].toInt() and 0xFF) / 255f
        val c100 = (data[i100 + offset].toInt() and 0xFF) / 255f
        val c010 = (data[i010 + offset].toInt() and 0xFF) / 255f
        val c110 = (data[i110 + offset].toInt() and 0xFF) / 255f
        val c001 = (data[i001 + offset].toInt() and 0xFF) / 255f
        val c101 = (data[i101 + offset].toInt() and 0xFF) / 255f
        val c011 = (data[i011 + offset].toInt() and 0xFF) / 255f
        val c111 = (data[i111 + offset].toInt() and 0xFF) / 255f

        val c00 = c000 + (c100 - c000) * fr
        val c10 = c010 + (c110 - c010) * fr
        val c01 = c001 + (c101 - c001) * fr
        val c11 = c011 + (c111 - c011) * fr

        val c0 = c00 + (c10 - c00) * fg
        val c1 = c01 + (c11 - c01) * fg

        return c0 + (c1 - c0) * fb
    }

    /**
     * 生成与参考图风格一致的建筑蓝天暖阳色彩样图（涵盖蓝天、暖墙高光、阴影暗部、绿植与暖肤色块）
     */
    fun createSampleArtBitmap(sizePx: Int = 128): Bitmap {
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val w = sizePx.toFloat()
        val h = sizePx.toFloat()

        // 蓝天渐变
        val skyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, h * 0.72f,
                intArrayOf(0xFF3E6F9E.toInt(), 0xFF8FB8D9.toInt()),
                null,
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, w, h, skyPaint)

        // 远山/绿植带（验证绿色与青调渲染）
        val greenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF4F7A5A.toInt() }
        canvas.drawRect(0f, h * 0.70f, w, h, greenPaint)

        // 阳光照亮建筑暖墙面
        val sunlitWall = Path().apply {
            moveTo(w * 0.14f, h)
            lineTo(w * 0.14f, h * 0.44f)
            lineTo(w * 0.56f, h * 0.25f)
            lineTo(w * 0.56f, h)
            close()
        }
        val wallLightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE9BA8A.toInt() }
        canvas.drawPath(sunlitWall, wallLightPaint)

        // 建筑背阴面（验证暗部色调分离）
        val shadowWall = Path().apply {
            moveTo(w * 0.56f, h * 0.25f)
            lineTo(w * 0.88f, h * 0.36f)
            lineTo(w * 0.88f, h)
            lineTo(w * 0.56f, h)
            close()
        }
        val wallShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF383E46.toInt() }
        canvas.drawPath(shadowWall, wallShadowPaint)

        // 暖色屋檐高光与深色窗口
        val roofPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF7E4CC.toInt() }
        canvas.drawRect(w * 0.14f, h * 0.44f, w * 0.56f, h * 0.48f, roofPaint)
        val winPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1F2329.toInt() }
        canvas.drawRect(w * 0.64f, h * 0.46f, w * 0.76f, h * 0.64f, winPaint)

        return bmp
    }

    fun renderThumbnail(sample: Bitmap, lut: CubeLut?): Bitmap {
        return if (lut == null) {
            sample.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            applyToBitmap(sample, lut, 1.0f)
        }
    }
}
