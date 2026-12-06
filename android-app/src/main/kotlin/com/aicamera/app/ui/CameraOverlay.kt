package com.aicamera.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp
import com.aicamera.app.theme.LocalCameraTheme
import com.aicamera.core.model.DistractorHint
import com.aicamera.core.model.NormalizedBox
import com.aicamera.core.model.PhotoAdvice
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlinx.coroutines.delay

private val ReadyEmerald = Color(0xFF34D399)

@Composable
fun CameraOverlay(
    showGrid: Boolean,
    showLevel: Boolean,
    rollDegrees: Float,
    relativeRollDegrees: Float = rollDegrees,
    uiRotationDegrees: Float = 0f,
    advice: PhotoAdvice?,
    distractor: DistractorHint? = advice?.distractor,
    distractorTriggerKey: Any? = advice?.modelUsed to advice?.diagnosis,
    displayCropBox: NormalizedBox? = null,
    animatedEv: Float = 0f,
    showEvIndicator: Boolean = false,
    remainingOffset: Offset = Offset.Zero,
    needsMovementGuide: Boolean = false,
    isReadyToShoot: Boolean = false,
    modifier: Modifier = Modifier
) {
    val theme = LocalCameraTheme.current

    val boxMorphProgress = remember { Animatable(0f) }
    var showFocusBox by remember { mutableStateOf(false) }
    var showDistractorBox by remember { mutableStateOf(false) }

    LaunchedEffect(advice) {
        if (advice != null) {
            boxMorphProgress.snapTo(0f)
            boxMorphProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 900, easing = FastOutSlowInEasing)
            )
        } else {
            boxMorphProgress.snapTo(0f)
        }
    }

    LaunchedEffect(advice) {
        if (advice != null) {
            showFocusBox = true
            delay(1500L)
            showFocusBox = false
        } else {
            showFocusBox = false
        }
    }

    LaunchedEffect(distractor, distractorTriggerKey) {
        if (distractor != null) {
            showDistractorBox = true
            delay(1500L)
            showDistractorBox = false
        } else {
            showDistractorBox = false
        }
    }

    val distractorAlpha by animateFloatAsState(
        targetValue = if (showDistractorBox && distractor != null) 1f else 0f,
        animationSpec = tween(durationMillis = 450, easing = FastOutSlowInEasing),
        label = "distractorAlpha"
    )

    val focusAlpha by animateFloatAsState(
        targetValue = if (showFocusBox) 1f else 0f,
        animationSpec = tween(durationMillis = 450, easing = FastOutSlowInEasing),
        label = "focusAlpha"
    )
    val focusScale by animateFloatAsState(
        targetValue = if (advice != null) 1f else 1.25f,
        animationSpec = tween(durationMillis = 360, easing = FastOutSlowInEasing),
        label = "focusScale"
    )

    val smoothRemainingOffset by animateOffsetAsState(
        targetValue = remainingOffset,
        animationSpec = tween(durationMillis = 150, easing = LinearOutSlowInEasing),
        label = "smoothRemainingOffset"
    )

    val activeBox = displayCropBox ?: advice?.cropBox
    val animX1 by animateFloatAsState(
        targetValue = activeBox?.x1 ?: 0.05f,
        animationSpec = tween(durationMillis = 140, easing = LinearOutSlowInEasing),
        label = "boxX1"
    )
    val animY1 by animateFloatAsState(
        targetValue = activeBox?.y1 ?: 0.05f,
        animationSpec = tween(durationMillis = 140, easing = LinearOutSlowInEasing),
        label = "boxY1"
    )
    val animX2 by animateFloatAsState(
        targetValue = activeBox?.x2 ?: 0.95f,
        animationSpec = tween(durationMillis = 140, easing = LinearOutSlowInEasing),
        label = "boxX2"
    )
    val animY2 by animateFloatAsState(
        targetValue = activeBox?.y2 ?: 0.95f,
        animationSpec = tween(durationMillis = 140, easing = LinearOutSlowInEasing),
        label = "boxY2"
    )

    val readyRipple = remember { Animatable(0f) }
    LaunchedEffect(isReadyToShoot) {
        if (isReadyToShoot) {
            readyRipple.snapTo(0f)
            readyRipple.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 1400, easing = FastOutSlowInEasing)
            )
        } else {
            readyRipple.snapTo(0f)
        }
    }

    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height

        if (showGrid) {
            val gridColor = Color.White.copy(alpha = 0.24f)
            val stroke = 1.dp.toPx()
            drawLine(gridColor, Offset(w / 3f, 0f), Offset(w / 3f, h), stroke)
            drawLine(gridColor, Offset(w * 2f / 3f, 0f), Offset(w * 2f / 3f, h), stroke)
            drawLine(gridColor, Offset(0f, h / 3f), Offset(w, h / 3f), stroke)
            drawLine(gridColor, Offset(0f, h * 2f / 3f), Offset(w, h * 2f / 3f), stroke)
        }

        if (showLevel) {
            val cy = h * 0.5f
            val cx = w * 0.5f
            val barHalf = 44.dp.toPx()
            val isLevel = abs(relativeRollDegrees) <= 2.2f
            val levelColor = if (isLevel) ReadyEmerald else Color.White.copy(alpha = 0.50f)

            val baseRad = Math.toRadians((-uiRotationDegrees).toDouble())
            val bx = cos(baseRad).toFloat()
            val by = sin(baseRad).toFloat()
            drawLine(
                color = Color.White.copy(alpha = 0.30f),
                start = Offset(cx - bx * (barHalf + 16.dp.toPx()), cy - by * (barHalf + 16.dp.toPx())),
                end = Offset(cx - bx * (barHalf + 4.dp.toPx()), cy - by * (barHalf + 4.dp.toPx())),
                strokeWidth = 1.5.dp.toPx()
            )
            drawLine(
                color = Color.White.copy(alpha = 0.30f),
                start = Offset(cx + bx * (barHalf + 4.dp.toPx()), cy + by * (barHalf + 4.dp.toPx())),
                end = Offset(cx + bx * (barHalf + 16.dp.toPx()), cy + by * (barHalf + 16.dp.toPx())),
                strokeWidth = 1.5.dp.toPx()
            )

            val rad = Math.toRadians(rollDegrees.toDouble())
            val dx = (cos(rad) * barHalf).toFloat()
            val dy = (sin(rad) * barHalf).toFloat()
            drawLine(
                color = levelColor,
                start = Offset(cx - dx, cy - dy),
                end = Offset(cx + dx, cy + dy),
                strokeWidth = if (isLevel) 2.2.dp.toPx() else 1.5.dp.toPx()
            )
        }

        advice?.let { item ->
            val p = boxMorphProgress.value
            val startLeft = w * 0.05f
            val startTop = h * 0.05f
            val startRight = w * 0.95f
            val startBottom = h * 0.95f

            val targetLeft = animX1 * w
            val targetTop = animY1 * h
            val targetRight = animX2 * w
            val targetBottom = animY2 * h

            val left = startLeft + (targetLeft - startLeft) * p
            val top = startTop + (targetTop - startTop) * p
            val right = startRight + (targetRight - startRight) * p
            val bottom = startBottom + (targetBottom - startBottom) * p

            val scrimColor = Color.Black.copy(alpha = 0.40f * p)
            drawRect(scrimColor, topLeft = Offset(0f, 0f), size = Size(w, top))
            drawRect(scrimColor, topLeft = Offset(0f, bottom), size = Size(w, (h - bottom).coerceAtLeast(0f)))
            drawRect(scrimColor, topLeft = Offset(0f, top), size = Size(left, (bottom - top).coerceAtLeast(0f)))
            drawRect(
                scrimColor,
                topLeft = Offset(right, top),
                size = Size((w - right).coerceAtLeast(0f), (bottom - top).coerceAtLeast(0f))
            )

            val frameColor = if (isReadyToShoot) ReadyEmerald else theme.accent
            drawRect(
                color = frameColor.copy(alpha = if (isReadyToShoot) 0.55f else 0.30f),
                topLeft = Offset(left, top),
                size = Size((right - left).coerceAtLeast(1f), (bottom - top).coerceAtLeast(1f)),
                style = Stroke(width = if (isReadyToShoot) 1.6.dp.toPx() else 1.dp.toPx())
            )

            drawCornerBrackets(
                left = left,
                top = top,
                right = right,
                bottom = bottom,
                color = frameColor,
                cornerLen = 20.dp.toPx(),
                strokeWidth = 2.8.dp.toPx()
            )

            // 干扰物 1.5s 淡橘红虚线避坑标注框（自动淡出，绝不长期遮挡画面）
            if (distractorAlpha > 0.01f && distractor != null) {
                val dx1 = distractor.box.x1 * w
                val dy1 = distractor.box.y1 * h
                val dx2 = distractor.box.x2 * w
                val dy2 = distractor.box.y2 * h
                val dw = (dx2 - dx1).coerceAtLeast(20.dp.toPx())
                val dh = (dy2 - dy1).coerceAtLeast(20.dp.toPx())
                val warnColor = Color(0xFFFF6B57)

                drawRoundRect(
                    color = warnColor.copy(alpha = 0.88f * distractorAlpha),
                    topLeft = Offset(dx1, dy1),
                    size = Size(dw, dh),
                    cornerRadius = CornerRadius(8.dp.toPx(), 8.dp.toPx()),
                    style = Stroke(
                        width = 1.6.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()), 0f)
                    )
                )

                val tagText = distractor.label
                val textPaint = android.graphics.Paint().apply {
                    color = android.graphics.Color.argb((240 * distractorAlpha).toInt().coerceIn(0, 255), 255, 166, 158)
                    textSize = 10.5.dp.toPx()
                    isAntiAlias = true
                    isFakeBoldText = true
                }
                val textW = textPaint.measureText(tagText)
                val padH = 7.dp.toPx()
                val pillW = textW + padH * 2
                val pillH = 18.dp.toPx()
                val pillX = dx1.coerceIn(8.dp.toPx(), (w - pillW - 8.dp.toPx()).coerceAtLeast(8.dp.toPx()))
                val pillY = (dy1 - pillH - 4.dp.toPx()).coerceAtLeast(8.dp.toPx())

                drawRoundRect(
                    color = Color(0xD9451610).copy(alpha = 0.88f * distractorAlpha),
                    topLeft = Offset(pillX, pillY),
                    size = Size(pillW, pillH),
                    cornerRadius = CornerRadius(9.dp.toPx(), 9.dp.toPx())
                )
                drawContext.canvas.nativeCanvas.save()
                if (uiRotationDegrees != 0f) {
                    drawContext.canvas.nativeCanvas.rotate(
                        uiRotationDegrees,
                        pillX + pillW * 0.5f,
                        pillY + pillH * 0.5f
                    )
                }
                drawContext.canvas.nativeCanvas.drawText(
                    tagText,
                    pillX + padH,
                    pillY + pillH * 0.68f,
                    textPaint
                )
                drawContext.canvas.nativeCanvas.restore()
            }

            if (focusAlpha > 0.01f) {
                val fx = item.focusPoint.x * w
                val fy = item.focusPoint.y * h
                val focusHalf = 22.dp.toPx() * focusScale
                drawRoundRect(
                    color = frameColor.copy(alpha = 0.92f * focusAlpha),
                    topLeft = Offset(fx - focusHalf, fy - focusHalf),
                    size = Size(focusHalf * 2, focusHalf * 2),
                    cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                    style = Stroke(width = 1.6.dp.toPx())
                )
            }

            // 华为风格双圆点动态靶向对齐（中心实心圆 ● = 当前镜头朝向，游标空心圆 ○ = 建议落位方向）
            if (needsMovementGuide || isReadyToShoot) {
                drawDualDotTargetAlignment(
                    w = w,
                    h = h,
                    offset = smoothRemainingOffset,
                    isReadyToShoot = isReadyToShoot,
                    readyRippleProgress = readyRipple.value,
                    accentColor = theme.accent
                )
            }
        }

        if (showEvIndicator) {
            drawEvSliderIndicator(
                w = w,
                h = h,
                ev = animatedEv,
                accentColor = theme.accent,
                uiRotationDegrees = uiRotationDegrees
            )
        }
    }
}

private fun DrawScope.drawDualDotTargetAlignment(
    w: Float,
    h: Float,
    offset: Offset,
    isReadyToShoot: Boolean,
    readyRippleProgress: Float,
    accentColor: Color
) {
    val center = Offset(w * 0.5f, h * 0.5f)
    val maxGuideRadius = min(w, h) * 0.25f
    val targetPos = Offset(
        x = center.x + offset.x * maxGuideRadius,
        y = center.y + offset.y * maxGuideRadius
    )

    val dist = kotlin.math.hypot((targetPos.x - center.x).toDouble(), (targetPos.y - center.y).toDouble()).toFloat()
    val guideColor = if (isReadyToShoot) ReadyEmerald else accentColor

    // 1. 若尚未对齐，画虚线轨迹 + 方向微箭头，引导用户将“当前中心点 ●”移入“目标圈 ○”
    if (!isReadyToShoot && dist > 10.dp.toPx()) {
        drawLine(
            color = guideColor.copy(alpha = 0.45f),
            start = center,
            end = targetPos,
            strokeWidth = 1.6.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()), 0f)
        )

        val angle = atan2((targetPos.y - center.y).toDouble(), (targetPos.x - center.x).toDouble()).toFloat()
        val chevronRadius = dist * 0.5f
        val mid = Offset(
            x = center.x + cos(angle) * chevronRadius,
            y = center.y + sin(angle) * chevronRadius
        )
        val wing = 6.dp.toPx()
        val path = Path().apply {
            moveTo(mid.x + cos(angle) * wing, mid.y + sin(angle) * wing)
            lineTo(mid.x + cos(angle + 2.4f) * wing, mid.y + sin(angle + 2.4f) * wing)
            moveTo(mid.x + cos(angle) * wing, mid.y + sin(angle) * wing)
            lineTo(mid.x + cos(angle - 2.4f) * wing, mid.y + sin(angle - 2.4f) * wing)
        }
        drawPath(path, color = guideColor.copy(alpha = 0.85f), style = Stroke(width = 1.8.dp.toPx()))
    }

    // 2. 目标靶环 ○（待对齐的目标落点）
    val targetRingRadius = if (isReadyToShoot) 18.dp.toPx() else 16.dp.toPx()
    drawCircle(
        color = Color.Black.copy(alpha = 0.36f),
        radius = targetRingRadius,
        center = targetPos
    )
    drawCircle(
        color = guideColor.copy(alpha = if (isReadyToShoot) 0.95f else 0.90f),
        radius = targetRingRadius,
        center = targetPos,
        style = Stroke(width = 2.2.dp.toPx())
    )

    // 3. 中心镜头准星 ●
    drawCircle(
        color = Color.Black.copy(alpha = 0.45f),
        radius = 8.5.dp.toPx(),
        center = center
    )
    drawCircle(
        color = if (isReadyToShoot) ReadyEmerald else Color.White,
        radius = 6.dp.toPx(),
        center = center
    )

    // 4. 构图到位后 1400ms 翠绿同心涟漪扩散动效
    if (isReadyToShoot && readyRippleProgress > 0f && readyRippleProgress < 1f) {
        val rippleAlpha = (1f - readyRippleProgress) * 0.72f
        val rippleRadius = targetRingRadius + readyRippleProgress * 44.dp.toPx()
        drawCircle(
            color = ReadyEmerald.copy(alpha = rippleAlpha),
            radius = rippleRadius,
            center = center,
            style = Stroke(width = (2.6f * (1f - readyRippleProgress * 0.5f)).dp.toPx())
        )
        if (readyRippleProgress > 0.25f) {
            val secondP = ((readyRippleProgress - 0.25f) / 0.75f).coerceIn(0f, 1f)
            drawCircle(
                color = ReadyEmerald.copy(alpha = (1f - secondP) * 0.5f),
                radius = targetRingRadius + secondP * 32.dp.toPx(),
                center = center,
                style = Stroke(width = 1.6.dp.toPx())
            )
        }
    }
}

private fun DrawScope.drawEvSliderIndicator(
    w: Float,
    h: Float,
    ev: Float,
    accentColor: Color,
    uiRotationDegrees: Float = 0f
) {
    val barX = w - 24.dp.toPx()
    // 横屏右缘（uiRotation == 90f）顶部提示条位于 CenterEnd (0.5h)，EV 指示条避让到上方区间防止遮挡文字
    val barTop = if (uiRotationDegrees == 90f) h * 0.06f else h * 0.32f
    val barHeight = if (uiRotationDegrees == 90f) h * 0.22f else h * 0.36f
    val barBottom = barTop + barHeight
    val cy = barTop + barHeight * 0.5f

    drawLine(
        color = Color.Black.copy(alpha = 0.35f),
        start = Offset(barX, barTop),
        end = Offset(barX, barBottom),
        strokeWidth = 4.dp.toPx()
    )
    drawLine(
        color = Color.White.copy(alpha = 0.38f),
        start = Offset(barX, barTop),
        end = Offset(barX, barBottom),
        strokeWidth = 1.5.dp.toPx()
    )

    val norm = ((-ev).coerceIn(-2f, 2f) / 2f)
    val thumbY = cy + norm * (barHeight * 0.45f)

    drawLine(
        color = accentColor.copy(alpha = 0.85f),
        start = Offset(barX, cy),
        end = Offset(barX, thumbY),
        strokeWidth = 2.5.dp.toPx()
    )

    drawCircle(color = Color.Black.copy(alpha = 0.45f), radius = 8.dp.toPx(), center = Offset(barX, thumbY))
    drawCircle(color = accentColor, radius = 5.5.dp.toPx(), center = Offset(barX, thumbY))

    val signText = when {
        ev > 0.08f -> "+${"%.1f".format(ev)}"
        ev < -0.08f -> "%.1f".format(ev)
        else -> "0.0"
    }
    drawContext.canvas.nativeCanvas.drawText(
        "☀ $signText",
        barX - 42.dp.toPx(),
        thumbY + 4.dp.toPx(),
        android.graphics.Paint().apply {
            color = android.graphics.Color.WHITE
            textSize = 11.dp.toPx()
            isAntiAlias = true
            setShadowLayer(4f, 0f, 1f, android.graphics.Color.BLACK)
        }
    )
}

private fun DrawScope.drawCornerBrackets(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    color: Color,
    cornerLen: Float,
    strokeWidth: Float
) {
    val cLen = cornerLen.coerceAtMost((right - left) * 0.35f).coerceAtMost((bottom - top) * 0.35f)
    drawLine(color, Offset(left, top), Offset(left + cLen, top), strokeWidth)
    drawLine(color, Offset(left, top), Offset(left, top + cLen), strokeWidth)
    drawLine(color, Offset(right - cLen, top), Offset(right, top), strokeWidth)
    drawLine(color, Offset(right, top), Offset(right, top + cLen), strokeWidth)
    drawLine(color, Offset(left, bottom), Offset(left + cLen, bottom), strokeWidth)
    drawLine(color, Offset(left, bottom - cLen), Offset(left, bottom), strokeWidth)
    drawLine(color, Offset(right - cLen, bottom), Offset(right, bottom), strokeWidth)
    drawLine(color, Offset(right, bottom - cLen), Offset(right, bottom), strokeWidth)
}
