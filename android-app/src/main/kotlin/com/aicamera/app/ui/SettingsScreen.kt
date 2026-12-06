package com.aicamera.app.ui

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aicamera.app.storage.AppSettings
import com.aicamera.app.theme.CameraThemeId
import com.aicamera.app.theme.LocalCameraTheme
import com.aicamera.core.AdvisorEngine
import com.aicamera.core.model.ModelCatalogDescriber
import com.aicamera.core.model.ProviderPreset
import com.aicamera.core.model.VisionModelOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * OriginOS 风格极简相机设置页：
 * - 4 套预置主题一键实时切换
 * - 拍摄辅助全大白话开关（离线可用）
 * - 国内视觉模型直连配置（独立运行，零自建后端）
 */
@Composable
fun SettingsScreen(
    settings: AppSettings,
    onUpdate: (AppSettings) -> Unit,
    onBack: () -> Unit
) {
    val theme = LocalCameraTheme.current
    val scope = rememberCoroutineScope()
    val latestSettings by rememberUpdatedState(settings)
    var showApiKey by remember { mutableStateOf(false) }
    var isLoadingModels by remember { mutableStateOf(false) }
    var discoveredModels by remember { mutableStateOf<List<VisionModelOption>>(emptyList()) }
    var modelDropdownExpanded by remember { mutableStateOf(false) }
    var modelFetchError by remember { mutableStateOf<String?>(null) }

    suspend fun refreshModelsFromApi(openDropdownAfter: Boolean = false) {
        val current = latestSettings
        val cfg = current.toProviderConfig()
        if (cfg.apiKey.isBlank()) {
            modelFetchError = "请先在下方填写 API Key"
            return
        }
        isLoadingModels = true
        modelFetchError = null
        val res = withContext(Dispatchers.IO) {
            AdvisorEngine(cfg).listVisionModelOptions()
        }
        isLoadingModels = false
        res.onSuccess { list ->
            discoveredModels = list
            if (list.isEmpty()) {
                modelFetchError = "该密钥下未返回可用视觉模型"
            } else {
                val ids = list.map { it.id }
                if (latestSettings.customModel.isBlank() || latestSettings.customModel !in ids) {
                    onUpdate(latestSettings.copy(customModel = list.first().id))
                }
                if (openDropdownAfter) {
                    modelDropdownExpanded = true
                }
            }
        }.onFailure { err ->
            modelFetchError = err.message?.take(48) ?: "拉取失败"
        }
    }

    LaunchedEffect(settings.providerPreset, settings.apiKey) {
        val trimmedKey = settings.apiKey.trim()
        if (trimmedKey.length >= 10) {
            delay(500L)
            refreshModelsFromApi()
        } else {
            discoveredModels = emptyList()
            modelFetchError = null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(theme.chromeBg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
    ) {
        // 顶部返回栏
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onBack)
            ) {
                BackArrowIcon(
                    color = theme.textPrimary,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "相机设置",
                color = theme.textPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        // 1. 预置 4 套主题一键秒切
        SectionLabel("界面主题（点击即刻切换）")
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            CameraThemeId.entries.forEach { item ->
                val selected = settings.themeId == item
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = theme.surfaceBg,
                    border = if (selected) BorderStroke(1.5.dp, theme.accent) else BorderStroke(0.8.dp, theme.divider),
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onUpdate(settings.copy(themeId = item)) }
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(vertical = 12.dp, horizontal = 4.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .clip(CircleShape)
                                .background(item.previewBg)
                                .border(2.5.dp, item.previewAccent, CircleShape)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = item.displayName,
                            color = if (selected) theme.accent else theme.textPrimary,
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(22.dp))

        // 2. 拍摄辅助（离线可用）
        SectionLabel("拍摄辅助（断网也能用）")
        Spacer(modifier = Modifier.height(8.dp))
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = theme.surfaceBg
        ) {
            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                ToggleRow(
                    title = "端平提醒",
                    subtitle = "手机拍歪时出现水平参考线",
                    checked = settings.enableLevelGuide,
                    onCheckedChange = { onUpdate(settings.copy(enableLevelGuide = it)) }
                )
                HorizontalDivider(color = theme.divider, thickness = 0.7.dp)
                ToggleRow(
                    title = "光线过亮/过暗提醒",
                    subtitle = "逆光或太暗时轻声提示调亮度",
                    checked = settings.enableExposureHint,
                    onCheckedChange = { onUpdate(settings.copy(enableExposureHint = it)) }
                )
                HorizontalDivider(color = theme.divider, thickness = 0.7.dp)
                ToggleRow(
                    title = "九宫格参考线",
                    subtitle = "帮助日常三分法构图",
                    checked = settings.enableGridLines,
                    onCheckedChange = { onUpdate(settings.copy(enableGridLines = it)) }
                )
            }
        }

        Spacer(modifier = Modifier.height(22.dp))

        // 3. 智能构图服务（直连国内模型，无自建后端）
        SectionLabel("智能构图服务（直连国内模型）")
        Spacer(modifier = Modifier.height(8.dp))
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = theme.surfaceBg
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                // 国内厂商分段切换
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(theme.chromeBg)
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf(
                        ProviderPreset.QWEN_FLASH,
                        ProviderPreset.DOUBAO_VISION,
                        ProviderPreset.ZHIPU_GLM
                    ).forEach { preset ->
                        val active = settings.providerPreset == preset
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(9.dp))
                                .background(if (active) theme.surfaceElevated else theme.chromeBg)
                                .clickable {
                                    discoveredModels = emptyList()
                                    modelDropdownExpanded = false
                                    modelFetchError = null
                                    onUpdate(settings.copy(providerPreset = preset, customModel = ""))
                                }
                                .padding(vertical = 8.dp)
                        ) {
                            Text(
                                text = preset.displayName,
                                color = if (active) theme.accent else theme.textSecondary,
                                fontSize = 12.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "选择模型",
                        color = theme.textSecondary,
                        fontSize = 11.5.sp
                    )
                    Text(
                        text = if (isLoadingModels) "获取中..." else "刷新列表",
                        color = theme.accent,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(enabled = !isLoadingModels) {
                                scope.launch { refreshModelsFromApi(openDropdownAfter = true) }
                            }
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                val selectedOption = remember(settings.customModel, discoveredModels) {
                    discoveredModels.find { it.id == settings.customModel }
                        ?: settings.customModel.takeIf { it.isNotBlank() }?.let(ModelCatalogDescriber::describe)
                }
                val activeModelText = when {
                    selectedOption != null -> selectedOption.id
                    settings.apiKey.isBlank() -> "填入下方密钥后自动拉取"
                    isLoadingModels -> "正在获取可用视觉模型..."
                    else -> "点击打开下拉列表选择模型"
                }
                val isPlaceholderModel = selectedOption == null

                Box(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(theme.chromeBg)
                            .border(1.dp, theme.divider, RoundedCornerShape(12.dp))
                            .clickable(enabled = !isLoadingModels && settings.apiKey.isNotBlank()) {
                                if (discoveredModels.isNotEmpty()) {
                                    modelDropdownExpanded = true
                                } else {
                                    scope.launch { refreshModelsFromApi(openDropdownAfter = true) }
                                }
                            }
                            .padding(horizontal = 12.dp, vertical = 11.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = activeModelText,
                                color = if (isPlaceholderModel) theme.textSecondary.copy(alpha = 0.65f) else theme.textPrimary,
                                fontSize = 13.sp,
                                fontWeight = if (isPlaceholderModel) FontWeight.Normal else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (selectedOption != null) {
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "${selectedOption.priceHint} · ${selectedOption.description}",
                                    color = theme.textSecondary,
                                    fontSize = 10.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (modelDropdownExpanded) "▴" else "▾",
                            color = theme.textSecondary,
                            fontSize = 12.sp
                        )
                    }

                    DropdownMenu(
                        expanded = modelDropdownExpanded,
                        onDismissRequest = { modelDropdownExpanded = false },
                        containerColor = theme.surfaceElevated,
                        modifier = Modifier
                            .widthIn(min = 230.dp, max = 270.dp)
                            .heightIn(max = 260.dp)
                    ) {
                        discoveredModels.forEachIndexed { index, option ->
                            val isSelected = option.id == settings.customModel
                            DropdownMenuItem(
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                                text = {
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Text(
                                                    text = option.id,
                                                    color = if (isSelected) theme.accent else theme.textPrimary,
                                                    fontSize = 12.sp,
                                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Spacer(modifier = Modifier.width(5.dp))
                                                Surface(
                                                    shape = RoundedCornerShape(5.dp),
                                                    color = theme.chromeBg
                                                ) {
                                                    Text(
                                                        text = option.tag,
                                                        color = theme.accent,
                                                        fontSize = 9.sp,
                                                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                                    )
                                                }
                                            }
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = option.priceHint,
                                                color = theme.textSecondary,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Medium
                                            )
                                        }
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = option.description,
                                            color = theme.textSecondary,
                                            fontSize = 10.sp,
                                            lineHeight = 13.sp,
                                            maxLines = 2
                                        )
                                    }
                                },
                                onClick = {
                                    onUpdate(settings.copy(customModel = option.id))
                                    modelDropdownExpanded = false
                                }
                            )
                            if (index < discoveredModels.lastIndex) {
                                HorizontalDivider(color = theme.divider, thickness = 0.5.dp)
                            }
                        }
                    }
                }

                if (modelFetchError != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = modelFetchError.orEmpty(),
                        color = theme.accent,
                        fontSize = 11.sp,
                        maxLines = 2
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "访问密钥（加密存在本机，直接连模型厂商）",
                    color = theme.textSecondary,
                    fontSize = 11.5.sp
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(theme.chromeBg)
                        .border(1.dp, theme.divider, RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        if (settings.apiKey.isEmpty()) {
                            Text(
                                text = "粘贴你的 ${settings.providerPreset.displayName} API Key",
                                color = theme.textSecondary.copy(alpha = 0.6f),
                                fontSize = 13.sp
                            )
                        }
                        BasicTextField(
                            value = settings.apiKey,
                            onValueChange = { onUpdate(settings.copy(apiKey = it)) },
                            singleLine = true,
                            visualTransformation = if (showApiKey) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation()
                            },
                            textStyle = TextStyle(color = theme.textPrimary, fontSize = 13.sp),
                            cursorBrush = SolidColor(theme.accent),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (showApiKey) "隐藏" else "显示",
                        color = theme.accent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { showApiKey = !showApiKey }
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))
                HorizontalDivider(color = theme.divider, thickness = 0.7.dp)

                // 省流模式切换（512px / 768px）
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            val next = if (settings.maxLongEdgePx <= 512) 768 else 512
                            onUpdate(settings.copy(maxLongEdgePx = next))
                        }
                        .padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = "省流模式（推荐）", color = theme.textPrimary, fontSize = 13.5.sp)
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "仅压缩发给AI的预览图，不影响最终成片画质",
                            color = theme.textSecondary,
                            fontSize = 10.5.sp
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (settings.maxLongEdgePx <= 512) "512px · 极省 ›" else "768px · 细节 ›",
                        color = theme.textSecondary,
                        fontSize = 12.sp
                    )
                }

                HorizontalDivider(color = theme.divider, thickness = 0.7.dp)

                // 低调月度花费统计
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "本月已使用 ${settings.monthlyCalls} 次",
                        color = theme.textSecondary,
                        fontSize = 12.sp
                    )
                    Text(
                        text = String.format(Locale.CHINA, "约 ¥%.2f", settings.estimatedMonthlyRmb()),
                        color = theme.textSecondary,
                        fontSize = 12.sp
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(28.dp))
    }
}

@Composable
private fun SectionLabel(text: String) {
    val theme = LocalCameraTheme.current
    Text(
        text = text,
        color = theme.textSecondary,
        fontSize = 12.sp,
        modifier = Modifier.padding(start = 6.dp)
    )
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val theme = LocalCameraTheme.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, color = theme.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Spacer(modifier = Modifier.height(2.dp))
            Text(text = subtitle, color = theme.textSecondary, fontSize = 11.sp)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = theme.onAccent,
                checkedTrackColor = theme.accent,
                uncheckedThumbColor = theme.textSecondary,
                uncheckedTrackColor = theme.chromeBg
            )
        )
    }
}
