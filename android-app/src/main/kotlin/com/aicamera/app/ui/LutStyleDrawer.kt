package com.aicamera.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aicamera.app.lut.LutRepository
import com.aicamera.app.lut.LutStyleItem
import com.aicamera.app.theme.LocalCameraTheme

/**
 * 首页快门上方「色彩风格」通透悬浮抽屉（严格复刻参考截图）：
 * - 无实心黑底圆角大外框与边框，通透悬浮于取景画面上方
 * - 上方居中：极简细轨道 + 半透明圆环强度滑块（选中原图时隐藏）
 * - 卡片区右上角：独立圆形悬浮「+」按钮（进入二级风格库）
 * - 中部：1:1 方形图卡全幅实时缩略图（底部渐变叠印居中风格名，左上角轻标厂牌，选中态亮色圆角边框）
 * - 底部居中：纯净「色彩风格」文字（无箭头图标）
 */
@Composable
fun LutStyleDrawer(
    styles: List<LutStyleItem>,
    activeStyleId: String?,
    activeIntensity: Float,
    repository: LutRepository,
    onSelectStyle: (LutStyleItem?) -> Unit,
    onIntensityChanged: (Float) -> Unit,
    onOpenLibrary: () -> Unit,
    onCollapse: () -> Unit,
    modifier: Modifier = Modifier
) {
    val theme = LocalCameraTheme.current
    val originalThumb = remember(repository) { repository.getOriginalThumbnail() }
    val showSlider = activeStyleId != null

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // 1. 强度圆形滑块 + 右侧独立圆形「+」按钮（参照截图布局）
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(38.dp)
                .padding(horizontal = 16.dp)
        ) {
            if (showSlider) {
                MinimalCircleIntensitySlider(
                    value = activeIntensity.coerceIn(0f, 1f),
                    accentColor = theme.accent,
                    onValueChange = onIntensityChanged,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .width(188.dp)
                        .height(30.dp)
                )
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.44f))
                    .clickable(onClick = onOpenLibrary)
            ) {
                PlusIcon(
                    color = Color.White.copy(alpha = 0.94f),
                    modifier = Modifier.size(16.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        // 2. 全宽单列表横向平铺方形图卡
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            item(key = "__original__") {
                LutSquareImageCard(
                    brand = null,
                    name = "原图",
                    thumbnail = originalThumb,
                    selected = activeStyleId == null,
                    accent = theme.accent,
                    onClick = { onSelectStyle(null) }
                )
            }

            items(styles, key = { it.id }) { style ->
                val thumb = remember(style.id, style.assetOrFilePath) {
                    repository.getStyleThumbnail(style)
                }
                LutSquareImageCard(
                    brand = style.brand,
                    name = style.name,
                    thumbnail = thumb,
                    selected = activeStyleId == style.id,
                    accent = theme.accent,
                    onClick = { onSelectStyle(style) }
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // 3. 底部居中「色彩风格」纯文字（无箭头图标，点击亦可收起）
        Text(
            text = "色彩风格",
            style = TextStyle(
                color = Color.White.copy(alpha = 0.94f),
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                shadow = Shadow(
                    color = Color.Black.copy(alpha = 0.65f),
                    offset = Offset(0f, 1.5f),
                    blurRadius = 4f
                )
            ),
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onCollapse)
                .padding(horizontal = 14.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun MinimalCircleIntensitySlider(
    value: Float,
    accentColor: Color,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val clamped = value.coerceIn(0f, 1f)
    Canvas(
        modifier = modifier
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    onValueChange((offset.x / w).coerceIn(0f, 1f))
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    onValueChange((change.position.x / w).coerceIn(0f, 1f))
                }
            }
    ) {
        val pad = 12.dp.toPx()
        val trackStart = pad
        val trackEnd = (size.width - pad).coerceAtLeast(trackStart + 1f)
        val cy = size.height * 0.5f
        val thumbX = trackStart + (trackEnd - trackStart) * clamped

        // 背景细轨道
        drawLine(
            color = Color.White.copy(alpha = 0.36f),
            start = Offset(trackStart, cy),
            end = Offset(trackEnd, cy),
            strokeWidth = 1.6.dp.toPx(),
            cap = StrokeCap.Round
        )
        // 已拉起高亮段
        drawLine(
            color = accentColor.copy(alpha = 0.85f),
            start = Offset(trackStart, cy),
            end = Offset(thumbX, cy),
            strokeWidth = 1.8.dp.toPx(),
            cap = StrokeCap.Round
        )
        // 经典半透明填充圆形拖点
        val thumbRadius = 11.dp.toPx()
        drawCircle(
            color = accentColor.copy(alpha = 0.34f),
            radius = thumbRadius,
            center = Offset(thumbX, cy)
        )
        drawCircle(
            color = accentColor,
            radius = thumbRadius,
            center = Offset(thumbX, cy),
            style = Stroke(width = 1.5.dp.toPx())
        )
    }
}

@Composable
private fun LutSquareImageCard(
    brand: String?,
    name: String,
    thumbnail: Bitmap?,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    val imageBitmap = remember(thumbnail) { thumbnail?.asImageBitmap() }
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = Modifier
            .size(68.dp)
            .clip(shape)
            .background(Color(0xFF202024))
            .then(
                if (selected) {
                    Modifier.border(width = 2.dp, color = accent, shape = shape)
                } else {
                    Modifier.border(width = 0.6.dp, color = Color.White.copy(alpha = 0.18f), shape = shape)
                }
            )
            .clickable(onClick = onClick)
    ) {
        if (imageBitmap != null) {
            Image(
                bitmap = imageBitmap,
                contentDescription = if (brand != null) "$brand $name" else name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }

        // 左上角极轻厂牌角标（原图不标）
        if (!brand.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(4.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.Black.copy(alpha = 0.52f))
                    .padding(horizontal = 4.dp, vertical = 1.dp)
            ) {
                Text(
                    text = brand,
                    color = if (selected) accent else Color.White.copy(alpha = 0.90f),
                    fontSize = 8.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
        }

        // 底部柔和暗色渐变遮罩 + 居中风格名
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(26.dp)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f))
                    )
                ),
            contentAlignment = Alignment.BottomCenter
        ) {
            Text(
                text = name,
                color = if (selected) accent else Color.White,
                fontSize = 10.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp)
            )
        }
    }
}
