package com.aicamera.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aicamera.app.lut.LutBrandCatalog
import com.aicamera.app.lut.LutRepository
import com.aicamera.app.lut.LutSource
import com.aicamera.app.lut.LutStyleItem
import com.aicamera.app.lut.OnlineLutCatalogItem
import com.aicamera.app.theme.LocalCameraTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class LibraryTab {
    MY_STYLES,
    ONLINE_CATALOG
}

private data class PendingSingleImport(
    val uri: Uri,
    val initialBrand: String,
    val initialName: String
)

/**
 * 二级页「色彩风格库」：
 * - 「我的风格」：管理内置 / 在线下载 / 手动导入风格（开关展示、置顶、编辑厂牌名称、删除）
 * - 「联网获取」：按厂牌筛选从 GitHub / jsDelivr 精选 Rec.709 风格库手动点击下载
 * - 顶部提供系统文件选择器（SAF）手动导入 .cube（支持单选确认厂牌与批量导入）
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LutLibraryScreen(
    repository: LutRepository,
    activeStyleId: String?,
    onSelectAndApply: (String) -> Unit,
    onStylesChanged: () -> Unit,
    onBack: () -> Unit
) {
    val theme = LocalCameraTheme.current
    val scope = rememberCoroutineScope()

    var currentTab by remember { mutableStateOf(LibraryTab.MY_STYLES) }
    var localStyles by remember { mutableStateOf(repository.loadAllStyles()) }
    var statusBanner by remember { mutableStateOf<String?>(null) }

    // 联网获取状态
    var onlineItems by remember { mutableStateOf<List<OnlineLutCatalogItem>>(emptyList()) }
    var onlineLoading by remember { mutableStateOf(false) }
    var onlineError by remember { mutableStateOf<String?>(null) }
    var selectedBrandFilter by remember { mutableStateOf("全部") }
    var downloadingIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var onlineFetchTick by remember { mutableIntStateOf(0) }

    // 单文件导入厂牌/名称编辑框
    var pendingSingleImport by remember { mutableStateOf<PendingSingleImport?>(null) }
    var editingStyle by remember { mutableStateOf<LutStyleItem?>(null) }

    fun reloadLocal() {
        localStyles = repository.loadAllStyles()
        onStylesChanged()
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        if (uris.size == 1) {
            val uri = uris.first()
            val fileName = repository.resolveFileName(uri) ?: "custom.cube"
            pendingSingleImport = PendingSingleImport(
                uri = uri,
                initialBrand = LutBrandCatalog.guessBrandFromFilename(fileName),
                initialName = LutBrandCatalog.cleanNameFromFilename(fileName)
            )
        } else {
            scope.launch {
                var ok = 0
                var fail = 0
                var lastErr: String? = null
                withContext(Dispatchers.IO) {
                    for (u in uris) {
                        val res = repository.importCubeUri(u)
                        if (res.isSuccess) ok++ else {
                            fail++
                            lastErr = res.exceptionOrNull()?.message
                        }
                    }
                }
                reloadLocal()
                statusBanner = if (fail == 0) {
                    "已成功导入 $ok 个风格"
                } else {
                    "成功 $ok 个，失败 $fail 个：${lastErr.orEmpty()}"
                }
            }
        }
    }

    LaunchedEffect(currentTab, onlineFetchTick) {
        if (currentTab == LibraryTab.ONLINE_CATALOG && (onlineItems.isEmpty() || onlineFetchTick > 0)) {
            onlineLoading = true
            onlineError = null
            val res = repository.fetchOnlineCatalog()
            onlineLoading = false
            res.onSuccess { list ->
                onlineItems = list
            }.onFailure { err ->
                onlineError = err.message ?: "在线风格库拉取失败"
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(theme.chromeBg)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // 顶部栏
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onBack)
                    .padding(horizontal = 6.dp, vertical = 6.dp)
            ) {
                Text(
                    text = "‹",
                    color = theme.textPrimary,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Normal
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "色彩风格库",
                    color = theme.textPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            Surface(
                shape = RoundedCornerShape(16.dp),
                color = theme.surfaceBg,
                border = BorderStroke(1.dp, theme.accent.copy(alpha = 0.65f)),
                modifier = Modifier.clickable {
                    importLauncher.launch(arrayOf("*/*"))
                }
            ) {
                Text(
                    text = "+ 导入 .cube",
                    color = theme.accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                )
            }
        }

        // 双段切换胶囊：我的风格 | 联网获取
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(theme.surfaceBg)
                .padding(4.dp)
        ) {
            TabSegmentButton(
                title = "我的风格 (${localStyles.size})",
                selected = currentTab == LibraryTab.MY_STYLES,
                modifier = Modifier.weight(1f),
                onClick = { currentTab = LibraryTab.MY_STYLES }
            )
            TabSegmentButton(
                title = "联网获取",
                selected = currentTab == LibraryTab.ONLINE_CATALOG,
                modifier = Modifier.weight(1f),
                onClick = { currentTab = LibraryTab.ONLINE_CATALOG }
            )
        }

        if (statusBanner != null) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = theme.surfaceElevated,
                border = BorderStroke(0.8.dp, theme.accent.copy(alpha = 0.5f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .clickable { statusBanner = null }
            ) {
                Text(
                    text = statusBanner.orEmpty(),
                    color = theme.accent,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        }

        when (currentTab) {
            LibraryTab.MY_STYLES -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(localStyles, key = { it.id }) { style ->
                        val isActive = style.id == activeStyleId
                        val thumb = remember(style.id, style.assetOrFilePath) {
                            repository.getStyleThumbnail(style)?.asImageBitmap()
                        }
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = theme.surfaceBg,
                            border = BorderStroke(
                                width = if (isActive) 1.4.dp else 0.8.dp,
                                color = if (isActive) theme.accent else theme.divider
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onSelectAndApply(style.id)
                                    onBack()
                                }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(56.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(theme.surfaceElevated)
                                ) {
                                    if (thumb != null) {
                                        Image(
                                            bitmap = thumb,
                                            contentDescription = style.name,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = theme.accent.copy(alpha = 0.16f)
                                        ) {
                                            Text(
                                                text = style.brand,
                                                color = theme.accent,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                        Text(
                                            text = style.source.label,
                                            color = theme.textSecondary,
                                            fontSize = 10.sp
                                        )
                                        if (isActive) {
                                            Text(
                                                text = "· 使用中",
                                                color = theme.accent,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = style.name,
                                        color = theme.textPrimary,
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (style.description.isNotBlank()) {
                                        Text(
                                            text = style.description,
                                            color = theme.textSecondary,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Text(
                                            text = "编辑厂牌",
                                            color = theme.textSecondary,
                                            fontSize = 11.sp,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .clickable { editingStyle = style }
                                                .padding(vertical = 2.dp, horizontal = 4.dp)
                                        )
                                        if (style.sortOrder > 0) {
                                            Text(
                                                text = "置顶",
                                                color = theme.textSecondary,
                                                fontSize = 11.sp,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .clickable {
                                                        repository.moveStyleToTop(style.id)
                                                        reloadLocal()
                                                    }
                                                    .padding(vertical = 2.dp, horizontal = 4.dp)
                                            )
                                        }
                                        if (style.source != LutSource.BUILTIN) {
                                            Text(
                                                text = "删除",
                                                color = theme.accent,
                                                fontSize = 11.sp,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .clickable {
                                                        repository.deleteStyle(style.id)
                                                        reloadLocal()
                                                        statusBanner = "已删除「${style.brand} · ${style.name}」"
                                                    }
                                                    .padding(vertical = 2.dp, horizontal = 4.dp)
                                            )
                                        }
                                    }
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Switch(
                                        checked = style.enabledInDrawer,
                                        onCheckedChange = { checked ->
                                            repository.updateStyleMeta(
                                                styleId = style.id,
                                                brand = style.brand,
                                                name = style.name,
                                                enabledInDrawer = checked
                                            )
                                            reloadLocal()
                                        },
                                        colors = SwitchDefaults.colors(
                                            checkedThumbColor = theme.onAccent,
                                            checkedTrackColor = theme.accent
                                        )
                                    )
                                    Text(
                                        text = if (style.enabledInDrawer) "弹窗显示" else "已隐藏",
                                        color = theme.textSecondary,
                                        fontSize = 9.5.sp
                                    )
                                }
                            }
                        }
                    }

                    item(key = "__import_tips__") {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = theme.surfaceBg,
                            border = BorderStroke(0.8.dp, theme.divider),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Text(
                                    text = "手动导入与色彩空间说明",
                                    color = theme.textPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "• 支持标准 3D LUT (.cube)，兼容 17³ / 33³ / 64³ / 65³ 网格。",
                                    color = theme.textSecondary,
                                    fontSize = 11.5.sp
                                )
                                Text(
                                    text = "• 手机直出画面为 Rec.709 / sRGB，建议优先选择 Rec.709 直出创意 LUT；F-Log / I-Log 还原 LUT 直接套用可能偏暗或偏灰。",
                                    color = theme.accent,
                                    fontSize = 11.5.sp
                                )
                            }
                        }
                    }
                }
            }

            LibraryTab.ONLINE_CATALOG -> {
                val installedIds = remember(localStyles) { localStyles.map { it.id }.toSet() }
                val brands = remember(onlineItems) {
                    listOf("全部") + onlineItems.map { it.brand }.distinct()
                }
                val filteredItems = remember(onlineItems, selectedBrandFilter) {
                    if (selectedBrandFilter == "全部") onlineItems
                    else onlineItems.filter { it.brand == selectedBrandFilter }
                }

                Column(modifier = Modifier.fillMaxSize()) {
                    // 厂牌筛选条
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(brands) { brand ->
                            val selected = selectedBrandFilter == brand
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = if (selected) theme.accent else theme.surfaceBg,
                                modifier = Modifier.clickable { selectedBrandFilter = brand }
                            ) {
                                Text(
                                    text = brand,
                                    color = if (selected) theme.onAccent else theme.textPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }

                    when {
                        onlineLoading -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    CircularProgressIndicator(color = theme.accent, modifier = Modifier.size(28.dp))
                                    Spacer(modifier = Modifier.height(10.dp))
                                    Text(
                                        text = "正在同步精选风格库…",
                                        color = theme.textSecondary,
                                        fontSize = 12.5.sp
                                    )
                                }
                            }
                        }
                        onlineError != null -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .padding(24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        text = onlineError.orEmpty(),
                                        color = theme.textSecondary,
                                        fontSize = 13.sp
                                    )
                                    Spacer(modifier = Modifier.height(12.dp))
                                    Surface(
                                        shape = RoundedCornerShape(16.dp),
                                        color = theme.accent,
                                        modifier = Modifier.clickable { onlineFetchTick++ }
                                    ) {
                                        Text(
                                            text = "重新加载",
                                            color = theme.onAccent,
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp)
                                        )
                                    }
                                }
                            }
                        }
                        else -> {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                items(filteredItems, key = { it.id }) { item ->
                                    val isInstalled = item.id in installedIds
                                    val isDownloading = item.id in downloadingIds
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = theme.surfaceBg,
                                        border = BorderStroke(0.8.dp, theme.divider),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(14.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    Text(
                                                        text = "${item.brand} · ${item.colorSpace} 直出",
                                                        color = theme.accent,
                                                        fontSize = 10.5.sp,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                    if (item.sizeBytes > 0) {
                                                        Text(
                                                            text = "${(item.sizeBytes / 1024).coerceAtLeast(1)}KB",
                                                            color = theme.textSecondary,
                                                            fontSize = 10.sp
                                                        )
                                                    }
                                                }
                                                Spacer(modifier = Modifier.height(3.dp))
                                                Text(
                                                    text = item.name,
                                                    color = theme.textPrimary,
                                                    fontSize = 15.sp,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                                if (item.description.isNotBlank()) {
                                                    Spacer(modifier = Modifier.height(2.dp))
                                                    Text(
                                                        text = item.description,
                                                        color = theme.textSecondary,
                                                        fontSize = 11.5.sp
                                                    )
                                                }
                                            }
                                            Spacer(modifier = Modifier.width(10.dp))
                                            when {
                                                isDownloading -> {
                                                    CircularProgressIndicator(
                                                        color = theme.accent,
                                                        strokeWidth = 2.dp,
                                                        modifier = Modifier.size(22.dp)
                                                    )
                                                }
                                                isInstalled -> {
                                                    Surface(
                                                        shape = RoundedCornerShape(14.dp),
                                                        color = theme.surfaceElevated,
                                                        modifier = Modifier.clickable {
                                                            onSelectAndApply(item.id)
                                                            onBack()
                                                        }
                                                    ) {
                                                        Text(
                                                            text = "去使用",
                                                            color = theme.accent,
                                                            fontSize = 12.sp,
                                                            fontWeight = FontWeight.SemiBold,
                                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                                        )
                                                    }
                                                }
                                                else -> {
                                                    Surface(
                                                        shape = RoundedCornerShape(14.dp),
                                                        color = theme.accent,
                                                        modifier = Modifier.clickable {
                                                            scope.launch {
                                                                downloadingIds = downloadingIds + item.id
                                                                val res = repository.downloadOnlineStyle(item)
                                                                downloadingIds = downloadingIds - item.id
                                                                res.onSuccess { imported ->
                                                                    reloadLocal()
                                                                    statusBanner = "已下载「${imported.brand} · ${imported.name}」，可直接拍照使用"
                                                                }.onFailure { err ->
                                                                    statusBanner = err.message ?: "下载失败，请重试"
                                                                }
                                                            }
                                                        }
                                                    ) {
                                                        Text(
                                                            text = "下载",
                                                            color = theme.onAccent,
                                                            fontSize = 12.sp,
                                                            fontWeight = FontWeight.Bold,
                                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }

                                item(key = "__online_footer__") {
                                    Text(
                                        text = "在线源：GitHub 精选库（优先 jsDelivr 国内加速）",
                                        color = theme.textSecondary,
                                        fontSize = 11.sp,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 10.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // 单文件导入厂牌/名称确认弹窗
    pendingSingleImport?.let { pending ->
        StyleMetaDialog(
            title = "导入 .cube 风格",
            initialBrand = pending.initialBrand,
            initialName = pending.initialName,
            confirmText = "确认导入",
            onDismiss = { pendingSingleImport = null },
            onConfirm = { brand, name ->
                pendingSingleImport = null
                scope.launch {
                    val res = withContext(Dispatchers.IO) {
                        repository.importCubeUri(pending.uri, brandOverride = brand, nameOverride = name)
                    }
                    res.onSuccess { item ->
                        reloadLocal()
                        onSelectAndApply(item.id)
                        statusBanner = "已导入并应用「${item.brand} · ${item.name}」"
                    }.onFailure { err ->
                        statusBanner = err.message ?: "导入失败，请确认文件格式为标准 3D .cube"
                    }
                }
            }
        )
    }

    // 编辑已有风格厂牌/名称弹窗
    editingStyle?.let { target ->
        StyleMetaDialog(
            title = "编辑风格信息",
            initialBrand = target.brand,
            initialName = target.name,
            confirmText = "保存",
            onDismiss = { editingStyle = null },
            onConfirm = { brand, name ->
                editingStyle = null
                repository.updateStyleMeta(
                    styleId = target.id,
                    brand = brand,
                    name = name,
                    enabledInDrawer = target.enabledInDrawer
                )
                reloadLocal()
                statusBanner = "已更新「$brand · $name」"
            }
        )
    }
}

@Composable
private fun TabSegmentButton(
    title: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val theme = LocalCameraTheme.current
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .height(34.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(if (selected) theme.surfaceElevated else theme.surfaceBg)
            .clickable(onClick = onClick)
    ) {
        Text(
            text = title,
            color = if (selected) theme.accent else theme.textSecondary,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StyleMetaDialog(
    title: String,
    initialBrand: String,
    initialName: String,
    confirmText: String,
    onDismiss: () -> Unit,
    onConfirm: (brand: String, name: String) -> Unit
) {
    val theme = LocalCameraTheme.current
    var brand by remember(initialBrand) { mutableStateOf(initialBrand) }
    var name by remember(initialName) { mutableStateOf(initialName) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = theme.surfaceBg,
        titleContentColor = theme.textPrimary,
        textContentColor = theme.textPrimary,
        title = { Text(text = title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(text = "选择或输入厂牌", color = theme.textSecondary, fontSize = 12.sp)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    LutBrandCatalog.presets.forEach { preset ->
                        val active = brand == preset
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (active) theme.accent else theme.surfaceElevated,
                            modifier = Modifier.clickable { brand = preset }
                        ) {
                            Text(
                                text = preset,
                                color = if (active) theme.onAccent else theme.textPrimary,
                                fontSize = 11.5.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                }
                DialogInputBox(
                    label = "厂牌名称",
                    value = brand,
                    onValueChange = { brand = it.take(12) }
                )
                DialogInputBox(
                    label = "风格名称",
                    value = name,
                    onValueChange = { name = it.take(24) }
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onConfirm(
                    brand.trim().ifBlank { "自定义" },
                    name.trim().ifBlank { "自定义风格" }
                )
            }) {
                Text(text = confirmText, color = theme.accent, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = "取消", color = theme.textSecondary)
            }
        }
    )
}

@Composable
private fun DialogInputBox(
    label: String,
    value: String,
    onValueChange: (String) -> Unit
) {
    val theme = LocalCameraTheme.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(text = label, color = theme.textSecondary, fontSize = 11.5.sp)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(theme.surfaceElevated)
                .border(0.8.dp, theme.divider, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 9.dp)
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(color = theme.textPrimary, fontSize = 13.5.sp),
                cursorBrush = SolidColor(theme.accent),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
