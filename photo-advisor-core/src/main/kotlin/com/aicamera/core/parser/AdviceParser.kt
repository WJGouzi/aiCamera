package com.aicamera.core.parser

import com.aicamera.core.model.FrameMeta
import com.aicamera.core.model.NormalizedBox
import com.aicamera.core.model.NormalizedPoint
import com.aicamera.core.model.PhotoAdvice
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.abs
import kotlin.math.roundToInt

@Serializable
internal data class RawAdviceDto(
    @SerialName("crop_box") val cropBox: List<Float>? = null,
    @SerialName("aspect_ratio") val aspectRatio: String? = null,
    @SerialName("zoom_ratio") val zoomRatio: Float? = null,
    @SerialName("ev_delta") val evDelta: Float? = null,
    @SerialName("focus_point") val focusPoint: List<Float>? = null,
    @SerialName("move_hint") val moveHint: String? = null
)

object AdviceParser {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /**
     * 解析模型返回的原始文本，并做坐标归一化、焦段安全边界钳位与大白话翻译
     */
    fun parse(
        rawContent: String,
        meta: FrameMeta,
        usageTokens: Int,
        latencyMs: Long,
        modelUsed: String
    ): PhotoAdvice {
        val cleaned = extractJsonObject(rawContent)
        val dto = json.decodeFromString<RawAdviceDto>(cleaned)

        val aspectRatio = if (meta.lockedAspectLabel.isNotBlank()) {
            sanitizeAspectRatio(meta.lockedAspectLabel)
        } else {
            sanitizeAspectRatio(dto.aspectRatio)
        }
        val safeViewfinderAspect = meta.viewfinderAspect.coerceIn(0.35f, 1.5f)
        val zoomRatio = sanitizeZoom(dto.zoomRatio ?: meta.currentZoom, meta)
        val rawCropBox = sanitizeCropBox(dto.cropBox)
        // 避免“硬件已经放大 + 裁切框又很小”造成双重裁切、截断主体头部
        val antiDoubleCropBox = if (zoomRatio > meta.currentZoom + 0.15f) {
            expandBoxMinimum(rawCropBox, minSpan = 0.84f)
        } else {
            rawCropBox
        }
        val cropBox = enforceAspectRatioOnBox(
            box = antiDoubleCropBox,
            aspectRatio = aspectRatio,
            viewfinderAspect = safeViewfinderAspect
        )
        val evDelta = sanitizeEv(dto.evDelta ?: 0.0f)
        val focusPoint = sanitizeFocusPoint(dto.focusPoint, cropBox)
        val moveHint = sanitizeMoveHint(dto.moveHint)
        val displayAspectLabel = when {
            aspectRatio == "9:16" -> "16:9"
            meta.lockedAspectLabel == "4:3" -> "4:3"
            else -> aspectRatio
        }
        val plainSummary = buildPlainParamSummary(
            currentZoom = meta.currentZoom,
            targetZoom = zoomRatio,
            evDelta = evDelta,
            aspectRatio = displayAspectLabel
        )

        return PhotoAdvice(
            cropBox = cropBox,
            aspectRatio = aspectRatio,
            zoomRatio = zoomRatio,
            evDelta = evDelta,
            focusPoint = focusPoint,
            moveHint = moveHint,
            plainParamSummary = plainSummary,
            usageTokens = usageTokens,
            latencyMs = latencyMs,
            modelUsed = modelUsed
        )
    }

    internal fun extractJsonObject(raw: String): String {
        val trimmed = raw.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val start = trimmed.indexOf('{')
        val end = trimmed.lastIndexOf('}')
        if (start >= 0 && end > start) {
            return trimmed.substring(start, end + 1)
        }
        return trimmed
    }

    internal fun sanitizeCropBox(raw: List<Float>?): NormalizedBox {
        if (raw == null || raw.size < 4) {
            return NormalizedBox(0.12f, 0.12f, 0.88f, 0.88f)
        }
        // 兼容部分模型输出 0~1000 坐标系的情况，自动归一化回 0~1
        val needsScale1000 = raw.any { it > 1.5f }
        val scale = if (needsScale1000) 1000f else 1f
        val x1 = (raw[0] / scale).coerceIn(0.0f, 0.9f)
        val y1 = (raw[1] / scale).coerceIn(0.0f, 0.9f)
        val x2 = (raw[2] / scale).coerceIn(x1 + 0.1f, 1.0f)
        val y2 = (raw[3] / scale).coerceIn(y1 + 0.1f, 1.0f)
        return NormalizedBox(x1, y1, x2, y2)
    }

    internal fun sanitizeAspectRatio(raw: String?): String {
        val cleaned = raw?.trim().orEmpty()
        return when {
            cleaned == "4:3" -> "4:3"
            cleaned == "16:9" -> "16:9"
            cleaned == "9:16" -> "9:16"
            cleaned == "1:1" -> "1:1"
            cleaned == "原比例" || cleaned.equals("original", ignoreCase = true) || cleaned == "19.5:9" -> "原比例"
            else -> "3:4"
        }
    }

    /**
     * 在 3:4 竖屏取景窗中按目标宽高比（width / height）规整裁切框，保证所见即所得
     */
    internal fun enforceAspectRatioOnBox(
        box: NormalizedBox,
        aspectRatio: String,
        viewfinderAspect: Float = 0.75f
    ): NormalizedBox {
        val targetAspect = when (aspectRatio) {
            "3:4" -> 3f / 4f
            "4:3" -> 4f / 3f
            "16:9" -> 16f / 9f
            "9:16" -> 9f / 16f
            "1:1" -> 1f
            "原比例" -> viewfinderAspect
            else -> return box
        }

        val cx = ((box.x1 + box.x2) / 2f).coerceIn(0.12f, 0.88f)
        val cy = ((box.y1 + box.y2) / 2f).coerceIn(0.12f, 0.88f)
        val rawW = (box.x2 - box.x1).coerceAtLeast(0.2f)
        val rawH = (box.y2 - box.y1).coerceAtLeast(0.2f)

        // 归一化坐标系下：(normW * viewfinderW) / (normH * viewfinderH) == targetAspect
        // => normW / normH == targetAspect / viewfinderAspect
        val normRatio = targetAspect / viewfinderAspect

        // 必须取能完整包住 AI 建议区域的外接框，绝不为了凑比例而缩小高度砍掉主体头部或底部
        var normW = maxOf(rawW, rawH * normRatio)
        var normH = normW / normRatio

        // 若整体框过小（< 0.65），适度等比放大以留出合理构图呼吸空间
        val maxScale = minOf(0.92f / normW, 0.92f / normH)
        val minWantedScale = maxOf(0.65f / normW, 0.65f / normH)
        if (minWantedScale > 1f) {
            val grow = minOf(minWantedScale, maxScale).coerceAtLeast(1f)
            normW *= grow
            normH *= grow
        }

        // 等比钳位在 [0.12, 0.96] 内，严格保持 normW / normH == normRatio 不变形
        val fitScale = minOf(1f, 0.96f / normW, 0.96f / normH)
        val clampedW = (normW * fitScale).coerceIn(0.12f, 0.96f)
        val clampedH = (normH * fitScale).coerceIn(0.12f, 0.96f)
        val safeCx = cx.coerceIn(clampedW / 2f + 0.02f, 0.98f - clampedW / 2f)
        val safeCy = cy.coerceIn(clampedH / 2f + 0.02f, 0.98f - clampedH / 2f)

        return NormalizedBox(
            x1 = (safeCx - clampedW / 2f).coerceIn(0.02f, 0.96f),
            y1 = (safeCy - clampedH / 2f).coerceIn(0.02f, 0.96f),
            x2 = (safeCx + clampedW / 2f).coerceIn(0.04f, 0.98f),
            y2 = (safeCy + clampedH / 2f).coerceIn(0.04f, 0.98f)
        )
    }

    internal fun expandBoxMinimum(box: NormalizedBox, minSpan: Float): NormalizedBox {
        val curW = box.x2 - box.x1
        val curH = box.y2 - box.y1
        val targetW = maxOf(curW, minSpan).coerceAtMost(0.96f)
        val targetH = maxOf(curH, minSpan).coerceAtMost(0.96f)
        val cx = ((box.x1 + box.x2) * 0.5f).coerceIn(targetW * 0.5f + 0.02f, 0.98f - targetW * 0.5f)
        val cy = ((box.y1 + box.y2) * 0.5f).coerceIn(targetH * 0.5f + 0.02f, 0.98f - targetH * 0.5f)
        return NormalizedBox(
            x1 = (cx - targetW * 0.5f).coerceIn(0.02f, 0.96f),
            y1 = (cy - targetH * 0.5f).coerceIn(0.02f, 0.96f),
            x2 = (cx + targetW * 0.5f).coerceIn(0.04f, 0.98f),
            y2 = (cy + targetH * 0.5f).coerceIn(0.04f, 0.98f)
        )
    }

    internal fun sanitizeZoom(rawZoom: Float, meta: FrameMeta): Float {
        val clamped = rawZoom.coerceIn(meta.minZoom, meta.maxZoom)
        // 贴近 vivo X200 Pro mini 常用焦段时轻微吸附，交互更顺手
        val preferredSteps = listOf(0.6f, 1.0f, 2.0f, 3.0f)
        for (step in preferredSteps) {
            if (step in meta.minZoom..meta.maxZoom && abs(clamped - step) <= 0.15f) {
                return step
            }
        }
        return (clamped * 10f).roundToInt() / 10f
    }

    internal fun sanitizeEv(rawEv: Float): Float {
        val clamped = rawEv.coerceIn(-2.0f, 2.0f)
        return (clamped * 10f).roundToInt() / 10f
    }

    internal fun sanitizeFocusPoint(raw: List<Float>?, fallbackBox: NormalizedBox): NormalizedPoint {
        if (raw == null || raw.size < 2) {
            return NormalizedPoint(
                x = (fallbackBox.x1 + fallbackBox.x2) / 2f,
                y = (fallbackBox.y1 + fallbackBox.y2) / 2f
            )
        }
        val scale = if (raw.any { it > 1.5f }) 1000f else 1f
        return NormalizedPoint(
            x = (raw[0] / scale).coerceIn(0.05f, 0.95f),
            y = (raw[1] / scale).coerceIn(0.05f, 0.95f)
        )
    }

    internal fun sanitizeMoveHint(raw: String?): String {
        val clean = raw?.trim()?.replace("\n", " ")?.take(20).orEmpty()
        return clean.ifBlank { "微调取景范围，突出主体" }
    }

    /**
     * 零学习成本大白话翻译：界面不展示 EV 数值，只展示直觉描述
     */
    internal fun buildPlainParamSummary(
        currentZoom: Float,
        targetZoom: Float,
        evDelta: Float,
        aspectRatio: String = "3:4"
    ): String {
        val parts = mutableListOf<String>()
        parts.add("${aspectRatio}构图")
        if (abs(targetZoom - currentZoom) >= 0.2f) {
            val zoomLabel = if (targetZoom % 1.0f == 0.0f) {
                "${targetZoom.toInt()}x"
            } else {
                "${targetZoom}x"
            }
            parts.add("切$zoomLabel")
        }
        when {
            evDelta <= -0.8f -> parts.add("明显压暗")
            evDelta <= -0.25f -> parts.add("稍微压暗")
            evDelta >= 0.8f -> parts.add("明显提亮")
            evDelta >= 0.25f -> parts.add("稍微提亮")
        }
        return parts.joinToString(" · ")
    }
}
