package com.aicamera.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aicamera.app.lut.LutRepository
import com.aicamera.app.lut.LutStyleItem
import com.aicamera.app.theme.LocalCameraTheme
import kotlin.math.roundToInt

/**
 * 首页快门上方「色彩风格」抽屉（严格对齐 PRD v1.0.1 第 2.2 节）：
 * - 顶部 0%~100% 强度滑块（选中原图时隐藏）
 * - 单列表横向平铺卡片（原图 + 已启用风格），清晰展示厂牌 + 风格名
 * - 最右侧固定「+ 更多」按钮跳转二级风格库
 * - 底部居中「色彩风格」标题与收起入口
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
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0xE6101012))
            .border(0.8.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(18.dp))
            .padding(top = if (showSlider) 6.dp else 12.dp, bottom = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (showSlider) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Slider(
                    value = activeIntensity.coerceIn(0f, 1f),
                    onValueChange = onIntensityChanged,
                    valueRange = 0f..1f,
                    colors = SliderDefaults.colors(
                        thumbColor = theme.accent,
                        activeTrackColor = theme.accent,
                        inactiveTrackColor = Color.White.copy(alpha = 0.24f)
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(28.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "${(activeIntensity * 100f).roundToInt()}%",
                    color = theme.accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.width(36.dp)
                )
            }
        }

        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 原图卡片
            item(key = "__original__") {
                LutStyleCard(
                    brand = "原图",
                    name = "直出",
                    thumbnail = originalThumb,
                    selected = activeStyleId == null,
                    accent = theme.accent,
                    onClick = { onSelectStyle(null) }
                )
            }

            // 已启用风格卡片
            items(styles, key = { it.id }) { style ->
                val thumb = remember(style.id, style.assetOrFilePath) {
                    repository.getStyleThumbnail(style)
                }
                LutStyleCard(
                    brand = style.brand,
                    name = style.name,
                    thumbnail = thumb,
                    selected = activeStyleId == style.id,
                    accent = theme.accent,
                    onClick = { onSelectStyle(style) }
                )
            }

            // 最右侧固定「+ 更多」按钮
            item(key = "__more__") {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xFF222226),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
                    modifier = Modifier
                        .width(56.dp)
                        .height(86.dp)
                        .clickable(onClick = onOpenLibrary)
                ) {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = "+",
                            color = Color.White,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "更多",
                            color = Color(0xFFA1A1AA),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // 底部居中标题「色彩风格」+ 收起入口
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onCollapse)
                .padding(horizontal = 16.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "色彩风格",
                color = Color.White.copy(alpha = 0.92f),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "⌄",
                color = Color.White.copy(alpha = 0.55f),
                fontSize = 13.sp
            )
        }
    }
}

@Composable
private fun LutStyleCard(
    brand: String,
    name: String,
    thumbnail: Bitmap?,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    val imageBitmap = remember(thumbnail) { thumbnail?.asImageBitmap() }
    Column(
        modifier = Modifier
            .width(66.dp)
            .height(86.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Color(0xFF25252A) else Color(0xFF19191C))
            .border(
                width = if (selected) 1.8.dp else 0.8.dp,
                color = if (selected) accent else Color.White.copy(alpha = 0.14f),
                shape = RoundedCornerShape(10.dp)
            )
            .clickable(onClick = onClick)
            .padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Color(0xFF2C2C30)),
            contentAlignment = Alignment.Center
        ) {
            if (imageBitmap != null) {
                Image(
                    bitmap = imageBitmap,
                    contentDescription = "$brand $name",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = brand,
            color = if (selected) accent else Color(0xFFA1A1AA),
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = name,
            color = if (selected) Color.White else Color(0xFFE4E4E7),
            fontSize = 10.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
