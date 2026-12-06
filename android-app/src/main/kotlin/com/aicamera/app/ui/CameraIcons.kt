package com.aicamera.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 原生相机风格闪光灯图标（开启为实心闪电，关闭为空心闪电 + 斜杠）
 */
@Composable
fun FlashIcon(
    flashOn: Boolean,
    color: Color,
    modifier: Modifier = Modifier.size(18.dp)
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val bolt = Path().apply {
            moveTo(w * 0.56f, h * 0.08f)
            lineTo(w * 0.22f, h * 0.54f)
            lineTo(w * 0.48f, h * 0.54f)
            lineTo(w * 0.40f, h * 0.92f)
            lineTo(w * 0.78f, h * 0.44f)
            lineTo(w * 0.52f, h * 0.44f)
            close()
        }
        if (flashOn) {
            drawPath(bolt, color = color, style = Fill)
        } else {
            drawPath(
                bolt,
                color = color,
                style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
            drawLine(
                color = color,
                start = Offset(w * 0.16f, h * 0.18f),
                end = Offset(w * 0.84f, h * 0.82f),
                strokeWidth = 1.6.dp.toPx(),
                cap = StrokeCap.Round
            )
        }
    }
}

/**
 * 原生相机风格定时拍摄图标
 */
@Composable
fun TimerIcon(
    active: Boolean,
    color: Color,
    modifier: Modifier = Modifier.size(15.dp)
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = 1.5.dp.toPx()
        // 顶部按钮
        drawLine(
            color = color,
            start = Offset(w * 0.38f, h * 0.12f),
            end = Offset(w * 0.62f, h * 0.12f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        // 表盘圆环
        val cx = w * 0.5f
        val cy = h * 0.57f
        val r = w * 0.34f
        drawCircle(
            color = color,
            radius = r,
            center = Offset(cx, cy),
            style = Stroke(width = stroke)
        )
        // 指针
        drawLine(
            color = color,
            start = Offset(cx, cy),
            end = Offset(if (active) cx + r * 0.52f else cx, cy - r * 0.58f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

/**
 * 右上角相机设置齿轮图标（替代纯文本 "···"）
 */
@Composable
fun SettingsGearIcon(
    color: Color,
    modifier: Modifier = Modifier.size(20.dp)
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val cx = w * 0.5f
        val cy = h * 0.5f
        val stroke = 1.7.dp.toPx()

        // 外圈 6 齿平滑轮廓
        val outerR = w * 0.43f
        val innerR = w * 0.32f
        val teeth = 6
        val gearPath = Path()
        val steps = teeth * 4
        for (i in 0 until steps) {
            val angle = (i.toDouble() / steps) * 2.0 * PI - PI / 2.0
            val phase = i % 4
            val r = if (phase == 0 || phase == 1) outerR else innerR
            val x = cx + (r * cos(angle)).toFloat()
            val y = cy + (r * sin(angle)).toFloat()
            if (i == 0) gearPath.moveTo(x, y) else gearPath.lineTo(x, y)
        }
        gearPath.close()
        drawPath(
            path = gearPath,
            color = color,
            style = Stroke(width = stroke, join = StrokeJoin.Round)
        )
        drawCircle(
            color = color,
            radius = w * 0.15f,
            center = Offset(cx, cy),
            style = Stroke(width = stroke)
        )
    }
}

/**
 * 相册空状态矢量图标
 */
@Composable
fun AlbumPlaceholderIcon(
    color: Color,
    modifier: Modifier = Modifier.size(22.dp)
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = 1.5.dp.toPx()
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.12f, h * 0.16f),
            size = Size(w * 0.76f, h * 0.68f),
            cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
            style = Stroke(width = stroke)
        )
        drawCircle(
            color = color,
            radius = w * 0.08f,
            center = Offset(w * 0.34f, h * 0.38f)
        )
        val mountain = Path().apply {
            moveTo(w * 0.18f, h * 0.76f)
            lineTo(w * 0.42f, h * 0.52f)
            lineTo(w * 0.58f, h * 0.66f)
            lineTo(w * 0.70f, h * 0.54f)
            lineTo(w * 0.84f, h * 0.76f)
        }
        drawPath(
            path = mountain,
            color = color,
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

/**
 * 纯图标「智能构图」按钮图标（无文字）：
 * - 未构图态：四脚取景框 + 中心十字准星点
 * - 已有建议态：四脚取景框 + 中心轻刷新弧线（表示可换一个）
 */
@Composable
fun SmartFramingIcon(
    hasAdvice: Boolean,
    color: Color,
    modifier: Modifier = Modifier.size(24.dp)
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val pad = w * 0.14f
        val len = w * 0.24f
        val stroke = 1.9.dp.toPx()

        // 四角取景括号
        // 左上
        drawLine(color, Offset(pad, pad + len), Offset(pad, pad), stroke, cap = StrokeCap.Round)
        drawLine(color, Offset(pad, pad), Offset(pad + len, pad), stroke, cap = StrokeCap.Round)
        // 右上
        drawLine(color, Offset(w - pad - len, pad), Offset(w - pad, pad), stroke, cap = StrokeCap.Round)
        drawLine(color, Offset(w - pad, pad), Offset(w - pad, pad + len), stroke, cap = StrokeCap.Round)
        // 左下
        drawLine(color, Offset(pad, h - pad - len), Offset(pad, h - pad), stroke, cap = StrokeCap.Round)
        drawLine(color, Offset(pad, h - pad), Offset(pad + len, h - pad), stroke, cap = StrokeCap.Round)
        // 右下
        drawLine(color, Offset(w - pad - len, h - pad), Offset(w - pad, h - pad), stroke, cap = StrokeCap.Round)
        drawLine(color, Offset(w - pad, h - pad - len), Offset(w - pad, h - pad), stroke, cap = StrokeCap.Round)

        val cx = w * 0.5f
        val cy = h * 0.5f
        if (hasAdvice) {
            // 中心双弧刷新提示
            val r = w * 0.18f
            drawArc(
                color = color,
                startAngle = -35f,
                sweepAngle = 230f,
                useCenter = false,
                topLeft = Offset(cx - r, cy - r),
                size = Size(r * 2f, r * 2f),
                style = Stroke(width = 1.7.dp.toPx(), cap = StrokeCap.Round)
            )
            // 小箭头尖
            drawCircle(color = color, radius = 1.6.dp.toPx(), center = Offset(cx + r * 0.85f, cy - r * 0.45f))
        } else {
            // 黄金构图焦点 + 极简星芒十字
            val cross = w * 0.14f
            drawLine(color, Offset(cx - cross, cy), Offset(cx + cross, cy), 1.5.dp.toPx(), cap = StrokeCap.Round)
            drawLine(color, Offset(cx, cy - cross), Offset(cx, cy + cross), 1.5.dp.toPx(), cap = StrokeCap.Round)
            drawCircle(color = color, radius = 2.0.dp.toPx(), center = Offset(cx, cy))
        }
    }
}

/**
 * 色彩风格（3D LUT）vivo 原生相机风格「魔法棒」矢量图标
 */
@Composable
fun LutStyleIcon(
    active: Boolean,
    color: Color,
    accentColor: Color,
    modifier: Modifier = Modifier.size(22.dp)
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val mainColor = if (active) accentColor else color
        val stroke = 1.8.dp.toPx()

        // 斜向魔法棒身（左下 -> 右上）
        drawLine(
            color = mainColor,
            start = Offset(w * 0.18f, h * 0.82f),
            end = Offset(w * 0.66f, h * 0.34f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        // 棒头分隔细节线，突出魔法棒质感
        drawLine(
            color = mainColor.copy(alpha = 0.72f),
            start = Offset(w * 0.49f, h * 0.41f),
            end = Offset(w * 0.59f, h * 0.51f),
            strokeWidth = 1.4.dp.toPx(),
            cap = StrokeCap.Round
        )

        // 主 4 角星芒（棒尖右上方）
        fun drawSparkle(cx: Float, cy: Float, radius: Float, sparkleColor: Color) {
            val inner = radius * 0.28f
            val path = Path().apply {
                moveTo(cx, cy - radius)
                lineTo(cx + inner, cy - inner)
                lineTo(cx + radius, cy)
                lineTo(cx + inner, cy + inner)
                lineTo(cx, cy + radius)
                lineTo(cx - inner, cy + inner)
                lineTo(cx - radius, cy)
                lineTo(cx - inner, cy - inner)
                close()
            }
            drawPath(path = path, color = sparkleColor, style = Fill)
        }

        drawSparkle(w * 0.74f, h * 0.26f, w * 0.16f, mainColor)
        drawSparkle(w * 0.42f, h * 0.22f, w * 0.085f, mainColor.copy(alpha = 0.88f))
        drawSparkle(w * 0.80f, h * 0.56f, w * 0.075f, mainColor.copy(alpha = 0.82f))
    }
}

/**
 * 几何居中左返回箭头矢量图标（替代文字 "‹"，避免基线偏移不居中）
 */
@Composable
fun BackArrowIcon(
    color: Color,
    modifier: Modifier = Modifier.size(20.dp)
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = 2.0.dp.toPx()
        val path = Path().apply {
            moveTo(w * 0.64f, h * 0.20f)
            lineTo(w * 0.32f, h * 0.50f)
            lineTo(w * 0.64f, h * 0.80f)
        }
        drawPath(
            path = path,
            color = color,
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

/**
 * 几何居中加号矢量图标
 */
@Composable
fun PlusIcon(
    color: Color,
    modifier: Modifier = Modifier.size(16.dp)
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = 1.8.dp.toPx()
        drawLine(
            color = color,
            start = Offset(w * 0.22f, h * 0.50f),
            end = Offset(w * 0.78f, h * 0.50f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = color,
            start = Offset(w * 0.50f, h * 0.22f),
            end = Offset(w * 0.50f, h * 0.78f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}
