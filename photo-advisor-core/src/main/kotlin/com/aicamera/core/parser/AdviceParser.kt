package com.aicamera.core.parser

import com.aicamera.core.geometry.CompositionGeometryEngine
import com.aicamera.core.model.CompositionPlan
import com.aicamera.core.model.DistractorHint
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
internal data class RawDistractorDto(
    @SerialName("box") val box: List<Float>? = null,
    @SerialName("label") val label: String? = null
)

@Serializable
internal data class RawPlanDto(
    @SerialName("rule") val rule: String? = null,
    @SerialName("strategy") val strategy: String? = null,
    @SerialName("crop_box") val cropBox: List<Float>? = null,
    @SerialName("target_box") val targetBox: List<Float>? = null,
    @SerialName("zoom_ratio") val zoomRatio: Float? = null,
    @SerialName("ev_delta") val evDelta: Float? = null,
    @SerialName("action_type") val actionType: String? = null,
    @SerialName("move_hint") val moveHint: String? = null
)

@Serializable
internal data class RawPlansBlockDto(
    @SerialName("primary") val primary: RawPlanDto? = null,
    @SerialName("alt") val alt: RawPlanDto? = null
)

@Serializable
internal data class RawAdviceDto(
    // v1 字段（兼容旧版模型返回与 A/B 对照）
    @SerialName("crop_box") val cropBox: List<Float>? = null,
    @SerialName("aspect_ratio") val aspectRatio: String? = null,
    @SerialName("zoom_ratio") val zoomRatio: Float? = null,
    @SerialName("ev_delta") val evDelta: Float? = null,
    @SerialName("focus_point") val focusPoint: List<Float>? = null,
    @SerialName("move_hint") val moveHint: String? = null,
    // v2 语义诊断与双方案字段
    @SerialName("scene_type") val sceneType: String? = null,
    @SerialName("subject_name") val subjectName: String? = null,
    @SerialName("subject_box") val subjectBox: List<Float>? = null,
    @SerialName("subject_facing") val subjectFacing: String? = null,
    @SerialName("distractor") val distractor: RawDistractorDto? = null,
    @SerialName("diagnosis") val diagnosis: String? = null,
    @SerialName("lighting_tip") val lightingTip: String? = null,
    @SerialName("recommended_lut") val recommendedLut: String? = null,
    @SerialName("plans") val plans: RawPlansBlockDto? = null
)

object AdviceParser {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /**
     * 解析模型返回的原始文本，自动适配 v2 语义几何算框与 v1 直出坐标格式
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
        val displayAspectLabel = when {
            aspectRatio == "9:16" -> "16:9"
            meta.lockedAspectLabel == "4:3" -> "4:3"
            else -> aspectRatio
        }

        // 若模型返回了 v2 结构（plans 或 subject_box），走端侧确定性摄影几何引擎算框
        if (dto.plans?.primary != null || dto.subjectBox != null) {
            return parseV2(
                dto = dto,
                rawCleanedJson = cleaned,
                aspectRatio = aspectRatio,
                displayAspectLabel = displayAspectLabel,
                meta = meta,
                usageTokens = usageTokens,
                latencyMs = latencyMs,
                modelUsed = modelUsed
            )
        }

        return parseV1(
            dto = dto,
            rawCleanedJson = cleaned,
            aspectRatio = aspectRatio,
            displayAspectLabel = displayAspectLabel,
            meta = meta,
            usageTokens = usageTokens,
            latencyMs = latencyMs,
            modelUsed = modelUsed
        )
    }

    private fun parseV2(
        dto: RawAdviceDto,
        rawCleanedJson: String,
        aspectRatio: String,
        displayAspectLabel: String,
        meta: FrameMeta,
        usageTokens: Int,
        latencyMs: Long,
        modelUsed: String
    ): PhotoAdvice {
        val subjectBox = sanitizeCropBox(dto.subjectBox ?: dto.cropBox)
        val facing = dto.subjectFacing?.trim()?.lowercase().orEmpty().ifBlank { "center" }
        val distractor = sanitizeDistractor(dto.distractor)
        val lightingTip = dto.lightingTip?.trim()?.replace("\n", " ")?.take(12).orEmpty()

        val primaryRaw = dto.plans?.primary
        val primaryMove = mergeMoveAndLightingHint(
            moveHint = primaryRaw?.moveHint ?: dto.moveHint,
            lightingTip = lightingTip
        )
        val primaryPlan = CompositionGeometryEngine.buildPlan(
            title = "经典",
            rule = primaryRaw?.strategy ?: primaryRaw?.rule ?: "rule_of_thirds",
            subjectBox = subjectBox,
            subjectFacing = facing,
            distractor = distractor,
            requestedZoom = primaryRaw?.zoomRatio ?: dto.zoomRatio ?: meta.currentZoom,
            requestedEv = primaryRaw?.evDelta ?: dto.evDelta ?: 0.0f,
            rawMoveHint = primaryMove,
            aspectRatio = aspectRatio,
            meta = meta,
            displayAspectLabel = displayAspectLabel,
            requestedTargetBox = (primaryRaw?.cropBox ?: primaryRaw?.targetBox)?.let { sanitizeCropBox(it) },
            actionType = primaryRaw?.actionType ?: "pan"
        )

        val altRaw = dto.plans?.alt
        val altPlan = if (altRaw != null) {
            val altRuleRaw = altRaw.strategy ?: altRaw.rule ?: "minimal_space"
            val altLower = altRuleRaw.lowercase()
            val isAltTelephoto = "tele" in altLower || "close" in altLower || "tight" in altLower
            val defaultAltZoom = if (isAltTelephoto) {
                maxOf(meta.currentZoom, primaryPlan.zoomRatio + 1.0f)
            } else {
                meta.currentZoom
            }
            val builtAlt = CompositionGeometryEngine.buildPlan(
                title = "进阶",
                rule = altRuleRaw,
                subjectBox = subjectBox,
                subjectFacing = facing,
                distractor = distractor,
                requestedZoom = altRaw.zoomRatio ?: defaultAltZoom,
                requestedEv = altRaw.evDelta ?: primaryPlan.evDelta,
                rawMoveHint = altRaw.moveHint ?: if (isAltTelephoto) "拉近焦段，精简背景层次" else "调整机位留白，突出氛围",
                aspectRatio = aspectRatio,
                meta = meta,
                displayAspectLabel = displayAspectLabel,
                requestedTargetBox = (altRaw.cropBox ?: altRaw.targetBox)?.let { sanitizeCropBox(it) },
                actionType = altRaw.actionType ?: "pan"
            )
            if (isPlanDistinct(primaryPlan, builtAlt)) builtAlt else null
        } else {
            null
        }

        val safeDiagnosis = sanitizeDiagnosis(
            raw = dto.diagnosis,
            distractor = distractor,
            meta = meta
        )
        val validLutId = sanitizeRecommendedLut(dto.recommendedLut, meta.installedLutTags)

        return PhotoAdvice(
            cropBox = primaryPlan.cropBox,
            aspectRatio = primaryPlan.aspectRatio,
            zoomRatio = primaryPlan.zoomRatio,
            evDelta = primaryPlan.evDelta,
            focusPoint = primaryPlan.focusPoint,
            moveHint = primaryPlan.moveHint,
            plainParamSummary = primaryPlan.plainParamSummary,
            usageTokens = usageTokens,
            latencyMs = latencyMs,
            modelUsed = modelUsed,
            sceneType = dto.sceneType?.trim()?.lowercase()?.ifBlank { "general" } ?: "general",
            subjectName = dto.subjectName?.trim()?.take(8).orEmpty(),
            diagnosis = safeDiagnosis,
            lightingTip = lightingTip,
            distractor = distractor,
            recommendedLutId = validLutId,
            primaryPlan = primaryPlan,
            altPlan = altPlan,
            targetPanX = primaryPlan.targetPanX,
            targetPanY = primaryPlan.targetPanY,
            actionType = primaryPlan.actionType,
            debugRawJson = rawCleanedJson.take(1200)
        )
    }

    private fun parseV1(
        dto: RawAdviceDto,
        rawCleanedJson: String,
        aspectRatio: String,
        displayAspectLabel: String,
        meta: FrameMeta,
        usageTokens: Int,
        latencyMs: Long,
        modelUsed: String
    ): PhotoAdvice {
        val safeViewfinderAspect = meta.viewfinderAspect.coerceIn(0.35f, 2.5f)
        val zoomRatio = sanitizeZoom(dto.zoomRatio ?: meta.currentZoom, meta)
        val rawCropBox = sanitizeCropBox(dto.cropBox)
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
            modelUsed = modelUsed,
            debugRawJson = rawCleanedJson.take(1200)
        )
    }

    private fun isPlanDistinct(primary: CompositionPlan, alt: CompositionPlan): Boolean {
        val zoomDiff = abs(primary.zoomRatio - alt.zoomRatio)
        val pCx = (primary.cropBox.x1 + primary.cropBox.x2) * 0.5f
        val aCx = (alt.cropBox.x1 + alt.cropBox.x2) * 0.5f
        val centerDiff = abs(pCx - aCx)
        val panDiff = kotlin.math.hypot(
            (primary.targetPanX - alt.targetPanX).toDouble(),
            (primary.targetPanY - alt.targetPanY).toDouble()
        )
        val spanDiff = abs((primary.cropBox.x2 - primary.cropBox.x1) - (alt.cropBox.x2 - alt.cropBox.x1))
        return zoomDiff >= 0.35f || centerDiff >= 0.08f || panDiff >= 0.08 || spanDiff >= 0.10f || primary.moveHint != alt.moveHint
    }

    private fun mergeMoveAndLightingHint(moveHint: String?, lightingTip: String): String {
        val cleanMove = sanitizeMoveHint(moveHint)
        if (lightingTip.isBlank() || lightingTip in cleanMove) return cleanMove
        val combined = "$cleanMove，$lightingTip"
        return if (combined.length <= 22) combined else cleanMove
    }

    private fun sanitizeDistractor(raw: RawDistractorDto?): DistractorHint? {
        if (raw == null || raw.box == null || raw.box.size < 4) return null
        val box = sanitizeCropBox(raw.box)
        val label = raw.label?.trim()?.replace("\n", "")?.take(8).orEmpty()
            .ifBlank { "边缘杂物" }
        return DistractorHint(box = box, label = label)
    }

    private fun sanitizeDiagnosis(
        raw: String?,
        distractor: DistractorHint?,
        meta: FrameMeta
    ): String {
        val cleaned = raw?.trim()?.replace("\n", " ")?.take(16).orEmpty()
        if (cleaned.isNotBlank()) return cleaned
        return when {
            distractor != null -> "避开${distractor.label}"
            meta.lightingSummary.isNotBlank() && meta.lightingSummary != "光比均衡" -> meta.lightingSummary
            else -> "突出主体层次"
        }
    }

    private fun sanitizeRecommendedLut(rawLut: String?, installedLutTags: List<String>): String? {
        val candidate = rawLut?.trim()?.takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
            ?: return null
        val allowedIds = installedLutTags.mapNotNull { tag ->
            tag.substringBefore(':').trim().takeIf { it.isNotBlank() }
        }.toSet()
        if (allowedIds.isEmpty()) return null
        if (candidate in allowedIds) return candidate
        // 兼容模型偶尔返回 "id:名称" 或风格名称
        val prefixId = candidate.substringBefore(':').trim()
        if (prefixId in allowedIds) return prefixId
        return installedLutTags.firstOrNull { candidate in it }?.substringBefore(':')?.trim()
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

    internal fun enforceAspectRatioOnBox(
        box: NormalizedBox,
        aspectRatio: String,
        viewfinderAspect: Float = 0.75f,
        minSpanFloor: Float = 0.65f,
        maxSpanCap: Float = 0.96f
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

        val normRatio = targetAspect / viewfinderAspect

        var normW = maxOf(rawW, rawH * normRatio)
        var normH = normW / normRatio

        val safeMaxSpan = maxSpanCap.coerceIn(0.45f, 0.96f)
        val maxScale = minOf(safeMaxSpan / normW, safeMaxSpan / normH)
        val minWantedScale = maxOf(minSpanFloor / normW, minSpanFloor / normH)
        if (minWantedScale > 1f) {
            val grow = minOf(minWantedScale, maxScale).coerceAtLeast(1f)
            normW *= grow
            normH *= grow
        }

        val fitScale = minOf(1f, safeMaxSpan / normW, safeMaxSpan / normH)
        val clampedW = (normW * fitScale).coerceIn(0.12f, safeMaxSpan)
        val clampedH = (normH * fitScale).coerceIn(0.12f, safeMaxSpan)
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
        val preferredSteps = listOf(0.6f, 1.0f, 1.5f, 2.0f, 3.0f)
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
        val clean = raw?.trim()?.replace("\n", " ")?.take(22).orEmpty()
        return clean.ifBlank { "微调取景范围，突出主体" }
    }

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
