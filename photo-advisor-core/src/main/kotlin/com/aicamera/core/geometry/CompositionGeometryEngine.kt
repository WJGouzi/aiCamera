package com.aicamera.core.geometry

import com.aicamera.core.model.CompositionPlan
import com.aicamera.core.model.DistractorHint
import com.aicamera.core.model.FrameMeta
import com.aicamera.core.model.NormalizedBox
import com.aicamera.core.model.NormalizedPoint
import com.aicamera.core.parser.AdviceParser
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * 端侧确定性摄影几何引擎（v1.0.1）：
 * 视觉大模型只负责语义识别（主体框、朝向、干扰物、构图法则与曝光倾向），
 * 本引擎结合 Camera2 硬件人脸框与画幅锁定数学精确算出：
 * 1) 防切头/防截断的 crop_box（保留充足 headroom 与朝向留白）
 * 2) 避开边缘干扰物且与文字指令方向自洽的安全焦段与框位
 * 3) 落在主体眉眼或重心上 1/3 的对焦测光点
 */
object CompositionGeometryEngine {

    fun buildPlan(
        title: String,
        rule: String,
        subjectBox: NormalizedBox,
        subjectFacing: String,
        distractor: DistractorHint?,
        requestedZoom: Float,
        requestedEv: Float,
        rawMoveHint: String,
        aspectRatio: String,
        meta: FrameMeta,
        displayAspectLabel: String,
        requestedTargetBox: NormalizedBox? = null,
        actionType: String = "pan"
    ): CompositionPlan {
        val normalizedRule = normalizeRule(rule)
        val mergedSubject = mergeSubjectWithFaces(subjectBox, meta.detectedFaces)
        val subjW = (mergedSubject.x2 - mergedSubject.x1).coerceIn(0.08f, 0.96f)
        val subjH = (mergedSubject.y2 - mergedSubject.y1).coerceIn(0.08f, 0.96f)
        val safeZoom = computeSafeZoom(
            requestedZoom = requestedZoom,
            mergedSubject = mergedSubject,
            rule = normalizedRule,
            meta = meta,
            requestedTargetBox = requestedTargetBox
        )

        val isTelephotoClose = normalizedRule == "telephoto_close" || safeZoom > meta.currentZoom + 0.15f
        val safeViewfinderAspect = meta.viewfinderAspect.coerceIn(0.35f, 2.5f)
        val zoomFactor = (safeZoom / meta.currentZoom.coerceAtLeast(0.5f)).coerceAtLeast(1f)
        val baseMinSpan = when {
            isTelephotoClose && safeZoom > meta.currentZoom + 0.15f ->
                (0.88f / zoomFactor).coerceIn(0.42f, 0.74f)
            isTelephotoClose -> 0.54f
            requestedTargetBox != null -> 0.42f
            else -> 0.65f
        }

        // 1. 判定交互动作类型，并算取不被切头/不盲目偏离的真实二维平移目标向量
        val rawAction = actionType.trim().lowercase().let {
            when (it) {
                "reposition", "zoom_only", "ready", "pan" -> it
                else -> "pan"
            }
        }
        val has2dPanKeyword = listOf(
            "左移", "往左", "向左", "右移", "往右", "向右",
            "上移", "往上", "向上", "下移", "往下", "向下", "抬高", "压低"
        ).any { it in rawMoveHint }
        val hasPure3dRepositionKeyword = listOf(
            "蹲", "退", "走近", "靠近", "换角度", "绕到", "站远"
        ).any { it in rawMoveHint }
        val requestedBoxOffset = requestedTargetBox?.let {
            hypot(
                (((it.x1 + it.x2) * 0.5f) - 0.50f).toDouble(),
                (((it.y1 + it.y2) * 0.5f) - 0.50f).toDouble()
            ).toFloat()
        } ?: 0f
        val isPure3dReposition = (rawAction == "reposition") && !has2dPanKeyword &&
            (hasPure3dRepositionKeyword || requestedBoxOffset < 0.055f)
        val effectiveAction = if (rawAction == "reposition" && !isPure3dReposition) "pan" else rawAction

        val algoPan = computeTargetPanVector(
            mergedSubject = mergedSubject,
            subjectFacing = subjectFacing,
            normalizedRule = normalizedRule,
            distractor = distractor,
            faces = meta.detectedFaces,
            rawMoveHint = rawMoveHint
        )
        var (targetPanX, targetPanY) = when {
            effectiveAction in setOf("reposition", "zoom_only", "ready") -> 0f to 0f
            requestedTargetBox != null -> {
                val boxPanX = ((requestedTargetBox.x1 + requestedTargetBox.x2) * 0.5f) - 0.50f
                val boxPanY = ((requestedTargetBox.y1 + requestedTargetBox.y2) * 0.5f) - 0.50f
                if (hypot(boxPanX.toDouble(), boxPanY.toDouble()) >= 0.055) {
                    boxPanX.coerceIn(-0.26f, 0.26f) to boxPanY.coerceIn(-0.24f, 0.24f)
                } else {
                    algoPan
                }
            }
            else -> algoPan
        }

        // 垂直安全铁律：若主体高度本就占满视野(如横屏 16:9)，严禁向下偏置切掉顶部；若主体头部紧贴上沿，强制上抬
        if (subjH >= 0.58f && abs(targetPanY) > 0.06f && normalizedRule != "telephoto_close") {
            targetPanY = if (mergedSubject.y1 < 0.10f) -0.06f else 0f
        } else if (mergedSubject.y1 < 0.09f && targetPanY > 0f && normalizedRule != "telephoto_close") {
            targetPanY = -0.06f
        }

        val hasSpatialPan = hypot(targetPanX.toDouble(), targetPanY.toDouble()) >= 0.055
        val finalActionType = when {
            isPure3dReposition -> "reposition"
            hasSpatialPan -> "pan"
            abs(safeZoom - meta.currentZoom) >= 0.15f || abs(requestedEv) >= 0.15f -> "zoom_only"
            else -> "ready"
        }

        val maxSpanForOffset = if (hasSpatialPan) {
            min(0.84f, (0.96f - 2f * max(abs(targetPanX), abs(targetPanY))).coerceAtLeast(0.50f))
        } else if (requestedTargetBox != null) {
            max(
                requestedTargetBox.x2 - requestedTargetBox.x1,
                requestedTargetBox.y2 - requestedTargetBox.y1
            ).coerceIn(0.45f, 0.92f)
        } else {
            0.96f
        }
        val effectiveMinSpan = min(baseMinSpan, maxSpanForOffset)

        // 2. 先按视觉 target_box（优先）或主体+呼吸空间构建起始框
        val hasFaces = meta.detectedFaces.isNotEmpty()
        var workLeft: Float
        var workRight: Float
        var workTop: Float
        var workBottom: Float

        if (requestedTargetBox != null) {
            workLeft = requestedTargetBox.x1.coerceIn(0.02f, 0.80f)
            workRight = requestedTargetBox.x2.coerceIn(workLeft + 0.16f, 0.98f)
            workTop = requestedTargetBox.y1.coerceIn(0.02f, 0.80f)
            workBottom = requestedTargetBox.y2.coerceIn(workTop + 0.16f, 0.98f)
        } else {
            val topBreath = if (hasFaces) 0.10f else 0.07f
            val sideBreath = 0.07f
            val bottomBreath = 0.06f

            workLeft = (mergedSubject.x1 - sideBreath).coerceAtLeast(0.02f)
            workRight = (mergedSubject.x2 + sideBreath).coerceAtMost(0.98f)
            workTop = (mergedSubject.y1 - topBreath).coerceAtLeast(0.02f)
            workBottom = (mergedSubject.y2 + bottomBreath).coerceAtMost(0.98f)

            if (isTelephotoClose) {
                val expanded = expandAroundCenterPreservingOffset(
                    box = NormalizedBox(workLeft, workTop, workRight, workBottom),
                    minSpan = effectiveMinSpan
                )
                workLeft = expanded.x1
                workTop = min(workTop, expanded.y1)
                workRight = expanded.x2
                workBottom = max(workBottom, expanded.y2)
            } else {
                val minSpanPref = if (normalizedRule == "minimal_space") 0.72f else 0.64f
                val wantedW = max(workRight - workLeft, (subjW + 0.24f).coerceIn(minSpanPref, 0.92f))
                val wantedH = max(workBottom - workTop, (subjH + 0.20f).coerceIn(minSpanPref, 0.92f))
                val extraW = (wantedW - (workRight - workLeft)).coerceAtLeast(0f)

                when {
                    subjectFacing == "right" || normalizedRule == "rule_of_thirds_left" -> {
                        workLeft = (workLeft - extraW * 0.22f).coerceAtLeast(0.02f)
                        workRight = (workLeft + wantedW).coerceAtMost(0.98f)
                    }
                    subjectFacing == "left" || normalizedRule == "rule_of_thirds_right" -> {
                        workRight = (workRight + extraW * 0.22f).coerceAtMost(0.98f)
                        workLeft = (workRight - wantedW).coerceAtLeast(0.02f)
                    }
                    else -> {
                        val cx = (workLeft + workRight) * 0.5f
                        workLeft = (cx - wantedW * 0.5f).coerceIn(0.02f, 0.98f - wantedW)
                        workRight = (workLeft + wantedW).coerceAtMost(0.98f)
                    }
                }
                val cy = (workTop + workBottom) * 0.5f
                workTop = (cy - wantedH * 0.5f).coerceIn(0.02f, 0.98f - wantedH)
                workBottom = (workTop + wantedH).coerceAtMost(0.98f)
                if (hasFaces) {
                    val minFaceTop = (meta.detectedFaces.minOf { it.y1 } - 0.08f).coerceAtLeast(0.02f)
                    if (workTop > minFaceTop) {
                        val shift = workTop - minFaceTop
                        workTop = minFaceTop
                        workBottom = max(workBottom, (workBottom - shift * 0.3f).coerceAtLeast(mergedSubject.y2 + 0.04f))
                    }
                }
            }
        }

        // 主体完整性铁律：非局部特写方案严禁截断核心主体头部或边缘
        if (normalizedRule != "telephoto_close" && !isTelephotoClose) {
            workLeft = min(workLeft, (mergedSubject.x1 - 0.04f).coerceAtLeast(0.02f))
            workRight = max(workRight, (mergedSubject.x2 + 0.04f).coerceAtMost(0.98f))
            workTop = min(workTop, (mergedSubject.y1 - 0.06f).coerceAtLeast(0.02f))
            workBottom = max(workBottom, (mergedSubject.y2 + 0.04f).coerceAtMost(0.98f))
        }

        // 2. 尝试避开不与主体重叠的边缘干扰物
        if (distractor != null && !boxesOverlap(mergedSubject, distractor.box)) {
            val d = distractor.box
            val dCx = (d.x1 + d.x2) * 0.5f
            val dCy = (d.y1 + d.y2) * 0.5f
            val sCx = (mergedSubject.x1 + mergedSubject.x2) * 0.5f
            val sCy = (mergedSubject.y1 + mergedSubject.y2) * 0.5f

            if (dCx < sCx && d.x2 < mergedSubject.x1 && d.x2 < 0.42f) {
                workLeft = max(workLeft, (d.x2 + 0.02f).coerceAtMost(mergedSubject.x1 - 0.03f))
            } else if (dCx > sCx && d.x1 > mergedSubject.x2 && d.x1 > 0.58f) {
                workRight = min(workRight, (d.x1 - 0.02f).coerceAtLeast(mergedSubject.x2 + 0.03f))
            }
            if (dCy < sCy && d.y2 < mergedSubject.y1 && d.y2 < 0.38f) {
                workTop = max(workTop, (d.y2 + 0.02f).coerceAtMost(mergedSubject.y1 - 0.03f))
            } else if (dCy > sCy && d.y1 > mergedSubject.y2 && d.y1 > 0.62f) {
                workBottom = min(workBottom, (d.y1 - 0.02f).coerceAtLeast(mergedSubject.y2 + 0.03f))
            }
        }

        // 确保框宽高不坍缩
        if (workRight - workLeft < 0.28f) {
            val cx = (workLeft + workRight) * 0.5f
            workLeft = (cx - 0.16f).coerceIn(0.02f, 0.66f)
            workRight = (workLeft + 0.32f).coerceAtMost(0.98f)
        }
        if (workBottom - workTop < 0.28f) {
            val cy = (workTop + workBottom) * 0.5f
            workTop = (cy - 0.16f).coerceIn(0.02f, 0.66f)
            workBottom = (workTop + 0.32f).coerceAtMost(0.98f)
        }

        // 将工作框中心对齐至 (0.5 + targetPanX, 0.5 + targetPanY)，并在非特写模式下保证不切核心主体
        val candidateBox = if (hasSpatialPan) {
            val rawW = workRight - workLeft
            val rawH = workBottom - workTop
            val protectMinW = if (normalizedRule != "telephoto_close" && !isTelephotoClose) max(rawW, subjW + 0.08f) else rawW
            val protectMinH = if (normalizedRule != "telephoto_close" && !isTelephotoClose) max(rawH, subjH + 0.10f) else rawH
            val bw = protectMinW.coerceIn(0.32f, max(maxSpanForOffset, protectMinW).coerceAtMost(0.96f))
            val bh = protectMinH.coerceIn(0.32f, max(maxSpanForOffset, protectMinH).coerceAtMost(0.96f))
            val targetCx = (0.50f + targetPanX).coerceIn(bw * 0.5f + 0.02f, 0.98f - bw * 0.5f)
            val targetCy = (0.50f + targetPanY).coerceIn(bh * 0.5f + 0.02f, 0.98f - bh * 0.5f)
            NormalizedBox(
                x1 = (targetCx - bw * 0.5f).coerceAtLeast(0.02f),
                y1 = (targetCy - bh * 0.5f).coerceAtLeast(0.02f),
                x2 = (targetCx + bw * 0.5f).coerceAtMost(0.98f),
                y2 = (targetCy + bh * 0.5f).coerceAtMost(0.98f)
            )
        } else {
            NormalizedBox(workLeft, workTop, workRight, workBottom)
        }

        // 3. 严格锁定画幅比规整并保障不切主体与人脸
        val effectiveMaxSpanCap = if (normalizedRule != "telephoto_close" && !isTelephotoClose) {
            max(maxSpanForOffset, max(candidateBox.x2 - candidateBox.x1, candidateBox.y2 - candidateBox.y1)).coerceIn(0.50f, 0.96f)
        } else {
            maxSpanForOffset
        }
        val aspectBox = AdviceParser.enforceAspectRatioOnBox(
            box = candidateBox,
            aspectRatio = aspectRatio,
            viewfinderAspect = safeViewfinderAspect,
            minSpanFloor = effectiveMinSpan,
            maxSpanCap = effectiveMaxSpanCap
        )
        val finalBox = ensureFacesProtected(aspectBox, meta.detectedFaces)

        // 4. 计算最稳的对焦点与方向自洽提示文案
        val focusPoint = computeOptimalFocusPoint(mergedSubject, meta.detectedFaces, finalBox)
        val evDelta = AdviceParser.sanitizeEv(requestedEv)
        val moveHint = if (finalActionType == "pan") {
            reconcileMoveHintWithPan(
                rawMoveHint = AdviceParser.sanitizeMoveHint(rawMoveHint),
                panX = targetPanX,
                panY = targetPanY
            )
        } else {
            AdviceParser.sanitizeMoveHint(rawMoveHint)
        }
        val plainSummary = AdviceParser.buildPlainParamSummary(
            currentZoom = meta.currentZoom,
            targetZoom = safeZoom,
            evDelta = evDelta,
            aspectRatio = displayAspectLabel
        )

        return CompositionPlan(
            title = title,
            rule = normalizedRule,
            cropBox = finalBox,
            aspectRatio = aspectRatio,
            zoomRatio = safeZoom,
            evDelta = evDelta,
            focusPoint = focusPoint,
            moveHint = moveHint,
            plainParamSummary = plainSummary,
            targetPanX = targetPanX,
            targetPanY = targetPanY,
            actionType = finalActionType
        )
    }

    /**
     * 校验推荐框中心偏移与文字引导方向是否一致（供单测与 A/B 评测使用）
     */
    fun isDirectionConsistent(cropBox: NormalizedBox, moveHint: String): Boolean {
        val dx = ((cropBox.x1 + cropBox.x2) * 0.5f) - 0.5f
        val dy = ((cropBox.y1 + cropBox.y2) * 0.5f) - 0.5f
        if ("左移" in moveHint || "往左" in moveHint || "向左" in moveHint) {
            if (dx > 0.12f) return false
        }
        if ("右移" in moveHint || "往右" in moveHint || "向右" in moveHint) {
            if (dx < -0.12f) return false
        }
        if ("上移" in moveHint || "往上" in moveHint || "向上" in moveHint || "抬高" in moveHint) {
            if (dy > 0.12f) return false
        }
        if ("下移" in moveHint || "往下" in moveHint || "向下" in moveHint || "压低" in moveHint) {
            if (dy < -0.12f) return false
        }
        return true
    }

    private fun mergeSubjectWithFaces(
        subjectBox: NormalizedBox,
        faces: List<NormalizedBox>
    ): NormalizedBox {
        if (faces.isEmpty()) return subjectBox
        // 取所有有效人脸与模型主体的并集（防止主脸超出模型粗框顶部）
        val nearFaces = faces.filter { f ->
            boxesOverlap(subjectBox, expandSlightly(f, 0.12f)) ||
                (subjectBox.x2 - subjectBox.x1 > 0.65f)
        }.ifEmpty { listOf(faces.maxBy { (it.x2 - it.x1) * (it.y2 - it.y1) }) }

        var x1 = subjectBox.x1
        var y1 = subjectBox.y1
        var x2 = subjectBox.x2
        var y2 = subjectBox.y2
        for (face in nearFaces) {
            x1 = min(x1, face.x1)
            y1 = min(y1, face.y1)
            x2 = max(x2, face.x2)
            y2 = max(y2, face.y2)
        }
        return NormalizedBox(
            x1 = x1.coerceIn(0.02f, 0.90f),
            y1 = y1.coerceIn(0.02f, 0.90f),
            x2 = x2.coerceIn(0.10f, 0.98f),
            y2 = y2.coerceIn(0.10f, 0.98f)
        )
    }

    /**
     * 计算端侧物理平移目标向量（正值代表取景窗口在原图坐标系中的目标偏移，即镜头需往右/下微移）
     */
    private fun computeTargetPanVector(
        mergedSubject: NormalizedBox,
        subjectFacing: String,
        normalizedRule: String,
        distractor: DistractorHint?,
        faces: List<NormalizedBox>,
        rawMoveHint: String
    ): Pair<Float, Float> {
        val hasFaces = faces.isNotEmpty()
        val curSubjX = (mergedSubject.x1 + mergedSubject.x2) * 0.5f
        val curSubjY = (mergedSubject.y1 + mergedSubject.y2) * 0.5f
        val anchorY = if (hasFaces) {
            val primaryFace = faces.maxBy { (it.x2 - it.x1) * (it.y2 - it.y1) }
            (primaryFace.y1 + primaryFace.y2) * 0.5f
        } else {
            curSubjY
        }

        val idealYBase = when (normalizedRule) {
            "rule_of_thirds_left", "rule_of_thirds_right" -> if (hasFaces) 0.34f else 0.46f
            "minimal_space" -> if (hasFaces) 0.46f else 0.60f
            "telephoto_close", "center" -> if (hasFaces) 0.36f else 0.48f
            else -> if (hasFaces) 0.34f else 0.46f
        }
        // 当主体自身高度占比较大（例如 16:9 横屏）时，垂直对齐锁定 0.50 以免切头或切底
        val idealY = if ((mergedSubject.y2 - mergedSubject.y1) >= 0.58f && normalizedRule != "telephoto_close") {
            0.50f
        } else {
            idealYBase
        }

        val idealX = when (normalizedRule) {
            "rule_of_thirds_left" -> 0.36f
            "rule_of_thirds_right" -> 0.64f
            "minimal_space" -> when {
                subjectFacing == "right" -> 0.36f
                subjectFacing == "left" -> 0.64f
                curSubjX >= 0.50f -> 0.36f
                else -> 0.64f
            }
            "telephoto_close" -> when (subjectFacing) {
                "right" -> 0.44f
                "left" -> 0.56f
                else -> 0.50f
            }
            "center" -> 0.50f
            else -> when {
                subjectFacing == "right" -> 0.36f
                subjectFacing == "left" -> 0.64f
                curSubjX <= 0.50f -> 0.36f
                else -> 0.64f
            }
        }

        // pan = cur - ideal（例：主体在 0.50，目标偏左三分线 0.36 -> 镜头需向右移 +0.14 使主体落入左三分线）
        var panX = curSubjX - idealX
        var panY = anchorY - idealY

        if (distractor != null && !boxesOverlap(mergedSubject, distractor.box)) {
            val d = distractor.box
            if (d.x1 > 0.60f && d.x1 > mergedSubject.x2) {
                val push = min(0.12f, 1.0f - d.x1).coerceAtLeast(0.09f)
                panX = min(panX, -push)
            } else if (d.x2 < 0.40f && d.x2 < mergedSubject.x1) {
                val push = min(0.12f, d.x2).coerceAtLeast(0.09f)
                panX = max(panX, push)
            }
            if (d.y1 > 0.66f && d.y1 > mergedSubject.y2) {
                val push = min(0.10f, 1.0f - d.y1).coerceAtLeast(0.08f)
                panY = min(panY, -push)
            } else if (d.y2 < 0.34f && d.y2 < mergedSubject.y1) {
                val push = min(0.10f, d.y2).coerceAtLeast(0.08f)
                panY = max(panY, push)
            }
        }

        val hintDx = parseHintAxisOffset(rawMoveHint, negativeKeys = listOf("左移", "往左", "向左", "偏左"), positiveKeys = listOf("右移", "往右", "向右", "偏右"))
        val hintDy = parseHintAxisOffset(rawMoveHint, negativeKeys = listOf("上移", "往上", "向上", "抬高", "略仰"), positiveKeys = listOf("下移", "往下", "向下", "压低", "略俯"))
        if (hypot(panX.toDouble(), panY.toDouble()) < 0.05 && (hintDx != 0f || hintDy != 0f)) {
            panX = hintDx
            panY = hintDy
        }

        val clampedX = panX.coerceIn(-0.26f, 0.26f).let { if (abs(it) < 0.045f) 0f else it }
        val clampedY = panY.coerceIn(-0.24f, 0.24f).let { if (abs(it) < 0.045f) 0f else it }
        return clampedX to clampedY
    }

    private fun parseHintAxisOffset(
        hint: String,
        negativeKeys: List<String>,
        positiveKeys: List<String>
    ): Float {
        return when {
            negativeKeys.any { it in hint } -> -0.10f
            positiveKeys.any { it in hint } -> 0.10f
            else -> 0f
        }
    }

    private fun reconcileMoveHintWithPan(rawMoveHint: String, panX: Float, panY: Float): String {
        val mentionsLeft = listOf("左移", "往左", "向左").any { it in rawMoveHint }
        val mentionsRight = listOf("右移", "往右", "向右").any { it in rawMoveHint }
        val mentionsUp = listOf("上移", "往上", "向上", "抬高").any { it in rawMoveHint }
        val mentionsDown = listOf("下移", "往下", "向下", "压低").any { it in rawMoveHint }

        val horizontalConflict = (panX > 0.08f && mentionsLeft) || (panX < -0.08f && mentionsRight)
        val verticalConflict = (panY > 0.08f && mentionsUp) || (panY < -0.08f && mentionsDown)
        if (!horizontalConflict && !verticalConflict) return rawMoveHint

        val hPart = when {
            panX > 0.06f -> "镜头右移"
            panX < -0.06f -> "镜头左移"
            else -> ""
        }
        val vPart = when {
            panY > 0.06f -> "略压低机位"
            panY < -0.06f -> "略抬高机位"
            else -> ""
        }
        val dirPrefix = listOf(hPart, vPart).filter { it.isNotBlank() }.joinToString("并")
        if (dirPrefix.isBlank()) return rawMoveHint
        return "$dirPrefix，对准目标圆环"
    }

    private fun expandAroundCenterPreservingOffset(box: NormalizedBox, minSpan: Float): NormalizedBox {
        val curW = box.x2 - box.x1
        val curH = box.y2 - box.y1
        val targetW = max(curW, minSpan).coerceAtMost(0.96f)
        val targetH = max(curH, minSpan).coerceAtMost(0.96f)
        val cx = ((box.x1 + box.x2) * 0.5f).coerceIn(targetW * 0.5f + 0.02f, 0.98f - targetW * 0.5f)
        val cy = ((box.y1 + box.y2) * 0.5f).coerceIn(targetH * 0.5f + 0.02f, 0.98f - targetH * 0.5f)
        return NormalizedBox(
            x1 = (cx - targetW * 0.5f).coerceIn(0.02f, 0.96f),
            y1 = (cy - targetH * 0.5f).coerceIn(0.02f, 0.96f),
            x2 = (cx + targetW * 0.5f).coerceIn(0.04f, 0.98f),
            y2 = (cy + targetH * 0.5f).coerceIn(0.04f, 0.98f)
        )
    }

    private fun computeSafeZoom(
        requestedZoom: Float,
        mergedSubject: NormalizedBox,
        rule: String,
        meta: FrameMeta,
        requestedTargetBox: NormalizedBox? = null
    ): Float {
        val subjW = (mergedSubject.x2 - mergedSubject.x1).coerceAtLeast(0.08f)
        val subjH = (mergedSubject.y2 - mergedSubject.y1).coerceAtLeast(0.08f)
        val maxOcc = max(subjW, subjH)

        val targetSpan = requestedTargetBox?.let {
            max(it.x2 - it.x1, it.y2 - it.y1).coerceIn(0.28f, 0.98f)
        }
        val hardSafeZoom = min(
            meta.currentZoom * (0.84f / subjH),
            meta.currentZoom * (0.84f / subjW)
        ).coerceAtLeast(meta.currentZoom)

        // 根据主体实际画面占比、16:9 防切头硬阈值、视觉框与人脸边界动态计算安全焦段上限
        val maxAllowedRatio = when {
            rule == "minimal_space" -> {
                min(meta.currentZoom * 1.15f, hardSafeZoom).coerceAtMost(meta.maxZoom)
            }
            rule == "telephoto_close" -> {
                if (meta.detectedFaces.isEmpty() && subjH >= 0.68f && meta.viewfinderAspect > 1.25f && (targetSpan == null || targetSpan >= 0.55f)) {
                    max(meta.currentZoom, min(1.5f, meta.maxZoom))
                } else {
                    val physicalMax = if (meta.detectedFaces.isNotEmpty()) {
                        val primaryFace = meta.detectedFaces.maxBy { (it.x2 - it.x1) * (it.y2 - it.y1) }
                        val faceW = (primaryFace.x2 - primaryFace.x1).coerceAtLeast(0.06f)
                        val faceH = (primaryFace.y2 - primaryFace.y1).coerceAtLeast(0.06f)
                        val faceAnchor = max(faceW * 2.1f, faceH * 2.3f).coerceIn(0.24f, 0.85f)
                        meta.currentZoom * (0.86f / faceAnchor)
                    } else {
                        val anchor = if (targetSpan != null) min(maxOcc, targetSpan * 0.92f).coerceIn(0.26f, 0.95f) else maxOcc.coerceIn(0.24f, 0.95f)
                        meta.currentZoom * (0.88f / anchor)
                    }
                    val upperCap = min(meta.maxZoom, max(meta.currentZoom * 2.5f, 3.0f))
                    physicalMax.coerceIn(meta.currentZoom, upperCap)
                }
            }
            subjH >= 0.62f || subjW >= 0.62f -> meta.currentZoom * 1.10f
            maxOcc >= 0.48f -> min(
                if (targetSpan != null && targetSpan < 0.60f) meta.currentZoom * 1.65f else meta.currentZoom * 1.40f,
                hardSafeZoom
            )
            else -> min(meta.maxZoom, min(max(meta.currentZoom * 2.2f, 2.2f), hardSafeZoom))
        }
        val safeRequested = min(requestedZoom, maxAllowedRatio)
        return AdviceParser.sanitizeZoom(safeRequested, meta)
    }

    private fun ensureFacesProtected(
        box: NormalizedBox,
        faces: List<NormalizedBox>
    ): NormalizedBox {
        if (faces.isEmpty()) return box
        val primaryFace = faces.maxBy { (it.x2 - it.x1) * (it.y2 - it.y1) }
        val neededTop = (primaryFace.y1 - 0.05f).coerceAtLeast(0.02f)
        if (box.y1 <= neededTop) return box
        val shiftUp = (box.y1 - neededTop).coerceAtMost(box.y1 - 0.02f)
        return NormalizedBox(
            x1 = box.x1,
            y1 = (box.y1 - shiftUp).coerceAtLeast(0.02f),
            x2 = box.x2,
            y2 = (box.y2 - shiftUp).coerceAtLeast(primaryFace.y2 + 0.05f).coerceAtMost(0.98f)
        )
    }

    private fun computeOptimalFocusPoint(
        subjectBox: NormalizedBox,
        faces: List<NormalizedBox>,
        cropBox: NormalizedBox
    ): NormalizedPoint {
        val target = if (faces.isNotEmpty()) {
            val primaryFace = faces.maxBy { (it.x2 - it.x1) * (it.y2 - it.y1) }
            NormalizedPoint(
                x = (primaryFace.x1 + primaryFace.x2) * 0.5f,
                y = primaryFace.y1 + (primaryFace.y2 - primaryFace.y1) * 0.38f
            )
        } else {
            NormalizedPoint(
                x = (subjectBox.x1 + subjectBox.x2) * 0.5f,
                y = subjectBox.y1 + (subjectBox.y2 - subjectBox.y1) * 0.36f
            )
        }
        return NormalizedPoint(
            x = target.x.coerceIn(cropBox.x1 + 0.04f, cropBox.x2 - 0.04f).coerceIn(0.05f, 0.95f),
            y = target.y.coerceIn(cropBox.y1 + 0.04f, cropBox.y2 - 0.04f).coerceIn(0.05f, 0.95f)
        )
    }

    private fun normalizeRule(raw: String?): String {
        val cleaned = raw?.trim()?.lowercase().orEmpty()
        return when {
            "left" in cleaned -> "rule_of_thirds_left"
            "right" in cleaned -> "rule_of_thirds_right"
            "tele" in cleaned || "close" in cleaned || "tight" in cleaned -> "telephoto_close"
            "min" in cleaned || "space" in cleaned || "wide" in cleaned -> "minimal_space"
            "center" in cleaned || "sym" in cleaned -> "center"
            else -> "rule_of_thirds"
        }
    }

    private fun expandSlightly(box: NormalizedBox, pad: Float): NormalizedBox = NormalizedBox(
        x1 = (box.x1 - pad).coerceAtLeast(0f),
        y1 = (box.y1 - pad).coerceAtLeast(0f),
        x2 = (box.x2 + pad).coerceAtMost(1f),
        y2 = (box.y2 + pad).coerceAtMost(1f)
    )

    private fun boxesOverlap(a: NormalizedBox, b: NormalizedBox): Boolean {
        return a.x1 < b.x2 && a.x2 > b.x1 && a.y1 < b.y2 && a.y2 > b.y1
    }
}
