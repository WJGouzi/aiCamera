package com.aicamera.app.ui

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aicamera.app.theme.LocalCameraTheme
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

private val ALL_MAJOR_STOPS = listOf(0.6f, 1f, 2f, 3f, 5f, 10f, 20f, 30f, 60f, 100f)

/**
 * 仿 vivo 原生相机半圆弧形滚轮变焦控件（支持 0.6x ~ maxZoom，如 100x）：
 * - 收起态：紧凑焦段胶囊（支持横向滑动直接展开滚轮）
 * - 展开态：半圆弧形刻度滚轮 + 等效焦距标注 + 顶部实时倍率指示
 */
@Composable
fun VivoZoomControl(
    currentZoom: Float,
    minZoom: Float,
    maxZoom: Float,
    expanded: Boolean,
    uiRotationDegrees: Float = 0f,
    onExpandedChange: (Boolean) -> Unit,
    onZoomChanged: (Float) -> Unit,
    onAnimateZoomTo: (Float) -> Unit,
    onInteractionTick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val theme = LocalCameraTheme.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current

    val latestZoom by rememberUpdatedState(currentZoom)
    val latestMinZoom by rememberUpdatedState(minZoom)
    val latestMaxZoom by rememberUpdatedState(maxZoom)
    var dragAccumulatorZoom by remember { mutableFloatStateOf(currentZoom) }

    val quickStops = remember(minZoom, maxZoom) {
        buildList {
            listOf(0.6f, 1f, 2f, 3f).forEach { if (it in minZoom..maxZoom) add(it) }
            if (maxZoom >= 9.5f) add(10f)
            if (isEmpty()) add(1f.coerceIn(minZoom, maxZoom))
        }
    }

    val arcStops = remember(minZoom, maxZoom) {
        buildList {
            ALL_MAJOR_STOPS.forEach { stop ->
                if (stop >= minZoom - 0.05f && stop <= maxZoom + 0.05f) {
                    add(stop.coerceIn(minZoom, maxZoom))
                }
            }
            if (none { abs(it - maxZoom) < maxZoom * 0.08f }) {
                add((maxZoom * 10f).roundToInt() / 10f)
            }
        }.distinct()
    }

    AnimatedContent(
        targetState = expanded,
        transitionSpec = {
            (fadeIn() + scaleIn(initialScale = 0.94f)) togetherWith (fadeOut() + scaleOut(targetScale = 0.94f))
        },
        label = "vivoZoomMode",
        modifier = modifier
    ) { isExpanded ->
        if (!isExpanded) {
            val matchedStop = quickStops.minByOrNull { abs(it - currentZoom) }
                ?.takeIf { abs(it - currentZoom) < maxOf(0.16f, it * 0.12f) }

            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Color.Black.copy(alpha = 0.42f),
                modifier = Modifier.pointerInput(minZoom, maxZoom) {
                    detectHorizontalDragGestures(
                        onDragStart = {
                            dragAccumulatorZoom = latestZoom.coerceIn(latestMinZoom, latestMaxZoom)
                            onExpandedChange(true)
                            onInteractionTick()
                        },
                        onHorizontalDrag = { _, dragAmount ->
                            onInteractionTick()
                            val pxPerDecade = with(density) { 170.dp.toPx() }
                            val newLog = log10(dragAccumulatorZoom.coerceAtLeast(0.1f)) - (dragAmount / pxPerDecade)
                            val nextZoom = 10f.pow(newLog).coerceIn(latestMinZoom, latestMaxZoom)
                            val crossedMajor = arcStops.any { stop ->
                                (dragAccumulatorZoom < stop && nextZoom >= stop) ||
                                    (dragAccumulatorZoom > stop && nextZoom <= stop)
                            }
                            if (crossedMajor) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            dragAccumulatorZoom = nextZoom
                            onZoomChanged(nextZoom)
                        }
                    )
                }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 3.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    quickStops.forEach { step ->
                        val selected = matchedStop == step
                        val label = formatStopLabel(step, includeX = selected)
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(27.dp)
                                .clip(CircleShape)
                                .background(if (selected) Color.Black.copy(alpha = 0.55f) else Color.Transparent)
                                .then(
                                    if (selected) Modifier.border(1.1.dp, theme.accent, CircleShape)
                                    else Modifier
                                )
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    if (selected) {
                                        onExpandedChange(true)
                                        onInteractionTick()
                                    } else {
                                        onAnimateZoomTo(step)
                                    }
                                }
                        ) {
                            Text(
                                text = label,
                                color = if (selected) theme.accent else Color.White.copy(alpha = 0.85f),
                                fontSize = 10.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                modifier = Modifier.rotate(uiRotationDegrees)
                            )
                        }
                    }

                    if (matchedStop == null) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color.Black.copy(alpha = 0.62f))
                                .border(1.1.dp, theme.accent, RoundedCornerShape(14.dp))
                                .clickable {
                                    onExpandedChange(true)
                                    onInteractionTick()
                                }
                                .padding(horizontal = 7.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = formatLiveZoomLabel(currentZoom),
                                color = theme.accent,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.rotate(uiRotationDegrees)
                            )
                        }
                    }
                }
            }
        } else {
            val accentArgb = theme.accent.toArgb()
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(106.dp)
                    .pointerInput(minZoom, maxZoom) {
                        detectHorizontalDragGestures(
                            onDragStart = {
                                dragAccumulatorZoom = latestZoom.coerceIn(latestMinZoom, latestMaxZoom)
                                onInteractionTick()
                            },
                            onHorizontalDrag = { _, dragAmount ->
                                onInteractionTick()
                                val pxPerDecade = with(density) { 185.dp.toPx() }
                                val newLog = log10(dragAccumulatorZoom.coerceAtLeast(0.1f)) - (dragAmount / pxPerDecade)
                                val nextZoom = 10f.pow(newLog).coerceIn(latestMinZoom, latestMaxZoom)
                                val crossedMajor = arcStops.any { stop ->
                                    (dragAccumulatorZoom < stop && nextZoom >= stop) ||
                                        (dragAccumulatorZoom > stop && nextZoom <= stop)
                                }
                                if (crossedMajor) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                dragAccumulatorZoom = nextZoom
                                onZoomChanged(nextZoom)
                            }
                        )
                    }
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val w = size.width
                    val h = size.height
                    val radius = (w * 0.62f).coerceAtLeast(190.dp.toPx())
                    val centerX = w * 0.5f
                    val topEdgeY = 26.dp.toPx()
                    val centerY = topEdgeY + radius

                    // 半透明弧形底座与外环
                    drawCircle(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                Color(0xBD15171B),
                                Color(0x9A111317)
                            ),
                            startY = topEdgeY,
                            endY = h
                        ),
                        radius = radius,
                        center = Offset(centerX, centerY)
                    )
                    drawCircle(
                        color = Color.White.copy(alpha = 0.24f),
                        radius = radius,
                        center = Offset(centerX, centerY),
                        style = Stroke(width = 1.dp.toPx())
                    )

                    val degreesPerDecade = 78f
                    val currentLog = log10(currentZoom.coerceIn(minZoom, maxZoom).coerceAtLeast(0.1f))

                    // 密集细分刻度（以对数步进绘制）
                    val minLog = log10(minZoom.coerceAtLeast(0.1f))
                    val maxLog = log10(maxZoom.coerceAtLeast(1f))
                    val stepLog = 0.032f
                    var tickLog = (kotlin.math.ceil(minLog / stepLog) * stepLog)
                    while (tickLog <= maxLog + 0.001f) {
                        val deltaDeg = (tickLog - currentLog) * degreesPerDecade
                        if (abs(deltaDeg) <= 52f) {
                            val angleRad = (deltaDeg - 90.0) * PI / 180.0
                            val cosA = cos(angleRad).toFloat()
                            val sinA = sin(angleRad).toFloat()
                            val outerR = radius - 3.dp.toPx()
                            val innerR = radius - 11.dp.toPx()
                            drawLine(
                                color = Color.White.copy(alpha = 0.36f),
                                start = Offset(centerX + outerR * cosA, centerY + outerR * sinA),
                                end = Offset(centerX + innerR * cosA, centerY + innerR * sinA),
                                strokeWidth = 1.dp.toPx()
                            )
                        }
                        tickLog += stepLog
                    }

                    // 主要整数/常用焦段主刻度与数字 + 等效焦距 mm 标注
                    val numberPaint = Paint().apply {
                        color = android.graphics.Color.WHITE
                        textSize = 11.5.dp.toPx()
                        isAntiAlias = true
                        textAlign = Paint.Align.CENTER
                        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    }
                    val mmPaint = Paint().apply {
                        color = android.graphics.Color.argb(185, 225, 225, 225)
                        textSize = 8.5.dp.toPx()
                        isAntiAlias = true
                        textAlign = Paint.Align.CENTER
                    }

                    arcStops.forEach { stop ->
                        val deltaDeg = (log10(stop.coerceAtLeast(0.1f)) - currentLog) * degreesPerDecade
                        if (abs(deltaDeg) <= 50f) {
                            val angleRad = (deltaDeg - 90.0) * PI / 180.0
                            val cosA = cos(angleRad).toFloat()
                            val sinA = sin(angleRad).toFloat()

                            val outerR = radius - 2.dp.toPx()
                            val innerR = radius - 16.dp.toPx()
                            val isNearest = abs(deltaDeg) < 2.5f
                            drawLine(
                                color = if (isNearest) theme.accent else Color.White.copy(alpha = 0.85f),
                                start = Offset(centerX + outerR * cosA, centerY + outerR * sinA),
                                end = Offset(centerX + innerR * cosA, centerY + innerR * sinA),
                                strokeWidth = 1.8.dp.toPx()
                            )

                            val labelR = radius - 26.dp.toPx()
                            val lx = centerX + labelR * cosA
                            val ly = centerY + labelR * sinA
                            val canvas = drawContext.canvas.nativeCanvas
                            canvas.save()
                            canvas.rotate(deltaDeg, lx, ly)
                            numberPaint.color = if (isNearest) accentArgb else android.graphics.Color.WHITE
                            canvas.drawText(formatStopLabel(stop, includeX = false), lx, ly + 3.5.dp.toPx(), numberPaint)

                            equivalentMmLabel(stop)?.let { mm ->
                                canvas.drawText(mm, lx, ly + 14.dp.toPx(), mmPaint)
                            }
                            canvas.restore()
                        }
                    }

                    // 12 点钟顶部金色指示针与实时倍率数字（如 15.3x）
                    drawLine(
                        color = theme.accent,
                        start = Offset(centerX, topEdgeY - 4.dp.toPx()),
                        end = Offset(centerX, topEdgeY + 14.dp.toPx()),
                        strokeWidth = 2.4.dp.toPx()
                    )

                    val livePaint = Paint().apply {
                        color = accentArgb
                        textSize = 15.dp.toPx()
                        isAntiAlias = true
                        textAlign = Paint.Align.CENTER
                        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                        setShadowLayer(6f, 0f, 2f, android.graphics.Color.BLACK)
                    }
                    drawContext.canvas.nativeCanvas.drawText(
                        formatLiveZoomLabel(currentZoom),
                        centerX,
                        topEdgeY - 9.dp.toPx(),
                        livePaint
                    )
                }
            }
        }
    }
}

private fun formatStopLabel(value: Float, includeX: Boolean): String {
    val roundedInt = value.roundToInt()
    val base = if (abs(value - roundedInt.toFloat()) < 0.05f) {
        roundedInt.toString()
    } else {
        "%.1f".format(value)
    }
    return if (includeX) "${base}x" else base
}

private fun formatLiveZoomLabel(value: Float): String {
    return if (value >= 100f) {
        "${value.roundToInt()}x"
    } else if (abs(value - value.roundToInt()) < 0.05f && value >= 10f) {
        "${value.roundToInt()}x"
    } else {
        "${"%.1f".format(value)}x"
    }
}

private fun equivalentMmLabel(stop: Float): String? {
    return when {
        abs(stop - 0.6f) < 0.05f -> "15 mm"
        abs(stop - 1f) < 0.05f -> "23 mm"
        abs(stop - 3f) < 0.05f -> "70 mm"
        abs(stop - 10f) < 0.1f -> "233 mm"
        else -> null
    }
}
