package com.aicamera.app.offline

import android.graphics.Bitmap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 低分辨率灰度帧（用于纯离线画面位移跟踪）
 */
class LumaFrame(val width: Int, val height: Int, val data: FloatArray) {
    fun downsample2x(): LumaFrame {
        val w = max(1, width / 2)
        val h = max(1, height / 2)
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            val y0 = y * 2
            val y1 = min(y0 + 1, height - 1)
            for (x in 0 until w) {
                val x0 = x * 2
                val x1 = min(x0 + 1, width - 1)
                out[y * w + x] = (data[y0 * width + x0] + data[y0 * width + x1] +
                    data[y1 * width + x0] + data[y1 * width + x1]) * 0.25f
            }
        }
        return LumaFrame(w, h, out)
    }
}

/**
 * @param shiftX / shiftY 参考帧中的画面内容，当前出现在 “原位置 + shift” 处（归一化到画面宽/高）
 * @param score 归一化互相关得分（0~1，越高越可信）
 */
data class TrackResult(
    val shiftX: Float,
    val shiftY: Float,
    val score: Float,
    val reliable: Boolean
)

/**
 * 纯本地视觉跟踪：通过“参考帧 vs 实时帧”的零均值归一化互相关（ZNCC）估计画面整体位移。
 * 不依赖陀螺仪，平移手机、转动手机都能被准确测量。
 */
object FrameTracker {

    const val TRACK_WIDTH = 96

    fun toLuma(bitmap: Bitmap, targetWidth: Int = TRACK_WIDTH, targetHeight: Int? = null): LumaFrame {
        val w = targetWidth
        val h = targetHeight ?: max(8, (bitmap.height.toFloat() / bitmap.width * w).roundToInt())
        val scaled = Bitmap.createScaledBitmap(bitmap, w, h, true)
        val pixels = IntArray(w * h)
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)
        if (scaled !== bitmap) scaled.recycle()
        val data = FloatArray(w * h)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            data[i] = 0.299f * r + 0.587f * g + 0.114f * b
        }
        return LumaFrame(w, h, data)
    }

    /**
     * 先在 1/2 分辨率做大范围粗搜索（含次高伪峰抑制与可信度校验），再在全分辨率做局部精搜索
     */
    fun estimateShift(ref: LumaFrame, cur: LumaFrame, previous: TrackResult?): TrackResult {
        if (ref.width != cur.width || ref.height != cur.height) {
            return TrackResult(0f, 0f, 0f, reliable = false)
        }
        val refC = ref.downsample2x()
        val curC = cur.downsample2x()
        val maxDx = (refC.width * 0.44f).toInt()
        val maxDy = (refC.height * 0.44f).toInt()

        var best: Triple<Int, Int, Float>? = null
        var coarsePeakMarginOk = true
        if (previous != null && previous.reliable) {
            val px = (previous.shiftX * refC.width).roundToInt()
            val py = (previous.shiftY * refC.height).roundToInt()
            val local = searchRange(refC, curC, px - 6, px + 6, py - 6, py + 6, maxDx, maxDy, step = 1)
            if (local.third >= 0.66f) {
                best = local
            }
        }
        if (best == null) {
            val (coarse, margin) = searchCoarseWithMargin(refC, curC, maxDx, maxDy, step = 2)
            coarsePeakMarginOk = margin >= 0.08f || coarse.third >= 0.78f
            best = searchRange(
                refC, curC,
                coarse.first - 2, coarse.first + 2,
                coarse.second - 2, coarse.second + 2,
                maxDx, maxDy, step = 1
            )
        }

        val fx = best.first * 2
        val fy = best.second * 2
        val fine = searchRange(
            ref, cur,
            fx - 2, fx + 2, fy - 2, fy + 2,
            (ref.width * 0.48f).toInt(), (ref.height * 0.48f).toInt(), step = 1
        )
        val score = fine.third
        val isUnique = coarsePeakMarginOk || score >= 0.78f
        return TrackResult(
            shiftX = fine.first.toFloat() / ref.width,
            shiftY = fine.second.toFloat() / ref.height,
            score = score,
            reliable = score >= 0.60f && isUnique
        )
    }

    private fun searchCoarseWithMargin(
        ref: LumaFrame,
        cur: LumaFrame,
        limitX: Int,
        limitY: Int,
        step: Int
    ): Pair<Triple<Int, Int, Float>, Float> {
        var bestDx = 0
        var bestDy = 0
        var bestScore = -2f
        val dxs = ArrayList<Int>(512)
        val dys = ArrayList<Int>(512)
        val scores = ArrayList<Float>(512)

        var dy = -limitY
        while (dy <= limitY) {
            var dx = -limitX
            while (dx <= limitX) {
                val s = zncc(ref, cur, dx, dy)
                dxs.add(dx)
                dys.add(dy)
                scores.add(s)
                if (s > bestScore) {
                    bestScore = s
                    bestDx = dx
                    bestDy = dy
                }
                dx += step
            }
            dy += step
        }

        var secondBest = -2f
        for (i in scores.indices) {
            val sep = max(kotlin.math.abs(dxs[i] - bestDx), kotlin.math.abs(dys[i] - bestDy))
            if (sep >= 5 && scores[i] > secondBest) {
                secondBest = scores[i]
            }
        }
        val margin = if (secondBest > -1.5f) bestScore - secondBest else 1.0f
        return Triple(bestDx, bestDy, bestScore) to margin
    }

    private fun searchRange(
        ref: LumaFrame,
        cur: LumaFrame,
        dxMin: Int,
        dxMax: Int,
        dyMin: Int,
        dyMax: Int,
        limitX: Int,
        limitY: Int,
        step: Int
    ): Triple<Int, Int, Float> {
        var bestDx = 0
        var bestDy = 0
        var bestScore = -2f
        var dy = max(dyMin, -limitY)
        val dyEnd = min(dyMax, limitY)
        val dxStart = max(dxMin, -limitX)
        val dxEnd = min(dxMax, limitX)
        while (dy <= dyEnd) {
            var dx = dxStart
            while (dx <= dxEnd) {
                val s = zncc(ref, cur, dx, dy)
                if (s > bestScore) {
                    bestScore = s
                    bestDx = dx
                    bestDy = dy
                }
                dx += step
            }
            dy += step
        }
        return Triple(bestDx, bestDy, bestScore)
    }

    /**
     * 比较 ref(x, y) 与 cur(x + dx, y + dy) 在重叠区域内的 ZNCC；要求至少 48% 重叠以防边角伪峰
     */
    private fun zncc(ref: LumaFrame, cur: LumaFrame, dx: Int, dy: Int): Float {
        val w = ref.width
        val h = ref.height
        val x0 = max(0, -dx)
        val x1 = min(w, w - dx)
        val y0 = max(0, -dy)
        val y1 = min(h, h - dy)
        val ow = x1 - x0
        val oh = y1 - y0
        if (ow <= 4 || oh <= 4) return -1f
        val overlap = (ow * oh).toFloat() / (w * h)
        if (overlap < 0.48f) return -1f

        var sr = 0.0
        var sc = 0.0
        var srr = 0.0
        var scc = 0.0
        var src = 0.0
        val rd = ref.data
        val cd = cur.data
        for (y in y0 until y1) {
            val rRow = y * w
            val cRow = (y + dy) * w + dx
            for (x in x0 until x1) {
                val r = rd[rRow + x].toDouble()
                val c = cd[cRow + x].toDouble()
                sr += r
                sc += c
                srr += r * r
                scc += c * c
                src += r * c
            }
        }
        val n = (ow * oh).toDouble()
        val cov = src - sr * sc / n
        val vr = srr - sr * sr / n
        val vc = scc - sc * sc / n
        if (vr <= 1e-3 || vc <= 1e-3) return 0f
        val ncc = (cov / sqrt(vr * vc)).toFloat()
        // 轻微偏向大重叠区域，避免边缘小重叠产生的伪匹配
        return ncc * (0.88f + 0.12f * overlap)
    }
}
