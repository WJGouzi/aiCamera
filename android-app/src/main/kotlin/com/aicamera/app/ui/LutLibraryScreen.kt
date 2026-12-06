package com.aicamera.app.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class LibraryTab {
    MY_STYLES,
    ONLINE_CATALOG
}

private data class PendingSingleImport(
    val uri: Uri,
    val initialBrand: String,
    val initialName: String
)

private data class PreviewTarget(
    val id: String,
    val brand: String,
    val name: String,
    val subtitle: String,
    val colorSpaceTag: String,
    val localStyle: LutStyleItem?,
    val onlineItem: OnlineLutCatalogItem?
)

private const val ONLINE_CACHE_TTL_MS = 24L * 60L * 60L * 1000L

/**
 * 二级页「色彩风格库」：
 * - 「我的风格」：管理内置 / 在线下载 / 手动导入风格（点击可弹出主题适配对比预览卡）
 * - 「联网获取」：支持本地持久化缓存秒开 + 原生下拉刷新（Pull-to-Refresh）+ 点击弹出实时分屏对比预览浮层
 * - 顶部提供系统文件选择器（SAF）手动导入 .cube（支持单选确认厂牌与批量导入）
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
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
    var toastMessage by remember { mutableStateOf<String?>(null) }
    var toastTick by remember { mutableIntStateOf(0) }

    fun showToast(message: String) {
        toastMessage = message
        toastTick++
    }

    LaunchedEffect(toastMessage, toastTick) {
        if (toastMessage != null) {
            delay(1000L)
            toastMessage = null
        }
    }

    // 在线风格库：优先读取本地缓存秒开，再按需或下拉刷新拉取
    val initialCache = remember(repository) { repository.loadCachedOnlineCatalog() }
    var onlineItems by remember { mutableStateOf(initialCache?.items.orEmpty()) }
    var onlineFetchedAtMs by remember { mutableLongStateOf(initialCache?.fetchedAtMs ?: 0L) }
    var onlineLoading by remember { mutableStateOf(false) }
    var isRefreshing by remember { mutableStateOf(false) }
    var onlineError by remember { mutableStateOf<String?>(null) }
    var selectedBrandFilter by remember { mutableStateOf("全部") }
    var downloadingIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var previewThumbRevision by remember { mutableIntStateOf(0) }

    // 预览浮层状态
    var previewTarget by remember { mutableStateOf<PreviewTarget?>(null) }
    var previewSplitBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var previewFullBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var previewLoading by remember { mutableStateOf(false) }
    var previewError by remember { mutableStateOf<String?>(null) }

    // 单文件导入 / 编辑信息弹窗
    var pendingSingleImport by remember { mutableStateOf<PendingSingleImport?>(null) }
    var editingStyle by remember { mutableStateOf<LutStyleItem?>(null) }

    fun reloadLocal() {
        localStyles = repository.loadAllStyles()
        onStylesChanged()
    }

    suspend fun refreshOnlineCatalog(isUserPull: Boolean) {
        if (isUserPull) {
            isRefreshing = true
        } else if (onlineItems.isEmpty()) {
            onlineLoading = true
        }
        onlineError = null
        val res = repository.fetchOnlineCatalog()
        onlineLoading = false
        isRefreshing = false
        res.onSuccess { cached ->
            onlineItems = cached.items
            onlineFetchedAtMs = cached.fetchedAtMs
            if (isUserPull) {
                showToast("已同步最新风格库（共 ${cached.items.size} 款）")
            }
        }.onFailure { err ->
            val msg = err.message ?: "在线风格库拉取失败"
            if (onlineItems.isEmpty()) {
                onlineError = msg
            } else if (isUserPull) {
                showToast("刷新失败（已保留本地缓存）：$msg")
            }
        }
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
                showToast(
                    if (fail == 0) {
                        "已成功导入 $ok 个风格"
                    } else {
                        "成功 $ok 个，失败 $fail 个：${lastErr.orEmpty()}"
                    }
                )
            }
        }
    }

    // 进入「联网获取」时：仅无缓存或缓存过期时自动请求远端；否则秒开缓存
    LaunchedEffect(currentTab) {
        if (currentTab == LibraryTab.ONLINE_CATALOG) {
            val expired = onlineFetchedAtMs <= 0L ||
                (System.currentTimeMillis() - onlineFetchedAtMs > ONLINE_CACHE_TTL_MS)
            if (onlineItems.isEmpty() || expired) {
                refreshOnlineCatalog(isUserPull = false)
            }
        }
    }

    // 异步生成或拉取预览对比图
    LaunchedEffect(previewTarget?.id) {
        val target = previewTarget ?: return@LaunchedEffect
        previewSplitBitmap = null
        previewFullBitmap = null
        previewError = null
        previewLoading = true
        val res = repository.loadPreviewBitmaps(
            styleId = target.id,
            localStyle = target.localStyle,
            onlineItem = target.onlineItem
        )
        previewLoading = false
        res.onSuccess { (split, full) ->
            previewSplitBitmap = split
            previewFullBitmap = full
            previewThumbRevision++
        }.onFailure { err ->
            previewError = err.message ?: "预览加载失败"
        }
    }

    BackHandler(enabled = previewTarget != null) {
        previewTarget = null
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(theme.chromeBg)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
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
                        .padding(horizontal = 4.dp, vertical = 6.dp)
                ) {
                    BackArrowIcon(
                        color = theme.textPrimary,
                        modifier = Modifier.size(20.dp)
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
                                        previewTarget = PreviewTarget(
                                            id = style.id,
                                            brand = style.brand,
                                            name = style.name,
                                            subtitle = style.description.ifBlank { "点击「立即使用」应用该色彩风格" },
                                            colorSpaceTag = style.source.label,
                                            localStyle = style,
                                            onlineItem = null
                                        )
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
                                                text = "直接应用",
                                                color = theme.accent,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .clickable {
                                                        onSelectAndApply(style.id)
                                                        onBack()
                                                    }
                                                    .padding(vertical = 2.dp, horizontal = 4.dp)
                                            )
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
                                                    color = theme.textSecondary,
                                                    fontSize = 11.sp,
                                                    modifier = Modifier
                                                        .clip(RoundedCornerShape(6.dp))
                                                        .clickable {
                                                            repository.deleteStyle(style.id)
                                                            reloadLocal()
                                                            showToast("已删除「${style.brand} · ${style.name}」")
                                                        }
                                                        .padding(vertical = 2.dp, horizontal = 4.dp)
                                                )
                                            }
                                        }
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
                                        text = "• 点击任意风格卡片可弹出原图/效果对比预览；支持标准 3D LUT (.cube) 17³~65³。",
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
                    val installedMap = remember(localStyles) { localStyles.associateBy { it.id } }
                    val brands = remember(onlineItems) {
                        listOf("全部") + onlineItems.map { it.brand }.distinct()
                    }
                    val filteredItems = remember(onlineItems, selectedBrandFilter) {
                        if (selectedBrandFilter == "全部") onlineItems
                        else onlineItems.filter { it.brand == selectedBrandFilter }
                    }
                    val pullState = rememberPullToRefreshState()

                    Column(modifier = Modifier.fillMaxSize()) {
                        // 厂牌筛选条
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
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

                        // 缓存状态与下拉刷新提示栏
                        if (onlineItems.isNotEmpty()) {
                            val timeText = remember(onlineFetchedAtMs) {
                                if (onlineFetchedAtMs > 0L) {
                                    SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(onlineFetchedAtMs))
                                } else {
                                    "--:--"
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 18.dp, vertical = 2.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "共 ${filteredItems.size} 款 · 点击任意条目可预览对比",
                                    color = theme.textSecondary,
                                    fontSize = 11.sp
                                )
                                Text(
                                    text = "已缓存 $timeText · 下拉刷新",
                                    color = theme.textSecondary.copy(alpha = 0.8f),
                                    fontSize = 10.5.sp
                                )
                            }
                        }

                        when {
                            onlineLoading && onlineItems.isEmpty() -> {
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
                            onlineError != null && onlineItems.isEmpty() -> {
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
                                            modifier = Modifier.clickable {
                                                scope.launch { refreshOnlineCatalog(isUserPull = true) }
                                            }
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
                                PullToRefreshBox(
                                    isRefreshing = isRefreshing,
                                    state = pullState,
                                    onRefresh = {
                                        scope.launch { refreshOnlineCatalog(isUserPull = true) }
                                    },
                                    indicator = {
                                        PullToRefreshDefaults.Indicator(
                                            state = pullState,
                                            isRefreshing = isRefreshing,
                                            containerColor = theme.surfaceElevated,
                                            color = theme.accent,
                                            modifier = Modifier.align(Alignment.TopCenter)
                                        )
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f)
                                ) {
                                    LazyColumn(
                                        modifier = Modifier.fillMaxSize(),
                                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        items(filteredItems, key = { it.id }) { item ->
                                            val installedLocal = installedMap[item.id]
                                            val isInstalled = installedLocal != null
                                            val isDownloading = item.id in downloadingIds
                                            val cachedThumb = remember(item.id, isInstalled, previewThumbRevision) {
                                                (installedLocal?.let { repository.getStyleThumbnail(it) }
                                                    ?: repository.getCachedThumbnailById(item.id))
                                                    ?.asImageBitmap()
                                            }
                                            Surface(
                                                shape = RoundedCornerShape(14.dp),
                                                color = theme.surfaceBg,
                                                border = BorderStroke(0.8.dp, theme.divider),
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable {
                                                        previewTarget = PreviewTarget(
                                                            id = item.id,
                                                            brand = item.brand,
                                                            name = item.name,
                                                            subtitle = item.description.ifBlank { "适配 Rec.709 手机直出色彩" },
                                                            colorSpaceTag = "${item.colorSpace} 直出",
                                                            localStyle = installedLocal,
                                                            onlineItem = item
                                                        )
                                                    }
                                            ) {
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(12.dp),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    // 左侧缩略图 / 极简色卡预览槽
                                                    Box(
                                                        contentAlignment = Alignment.Center,
                                                        modifier = Modifier
                                                            .size(50.dp)
                                                            .clip(RoundedCornerShape(10.dp))
                                                            .background(theme.surfaceElevated)
                                                            .border(0.6.dp, theme.divider, RoundedCornerShape(10.dp))
                                                    ) {
                                                        if (cachedThumb != null) {
                                                            Image(
                                                                bitmap = cachedThumb,
                                                                contentDescription = item.name,
                                                                contentScale = ContentScale.Crop,
                                                                modifier = Modifier.fillMaxSize()
                                                            )
                                                        } else {
                                                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                                Text(
                                                                    text = item.brand.take(2),
                                                                    color = theme.accent,
                                                                    fontSize = 11.sp,
                                                                    fontWeight = FontWeight.Bold
                                                                )
                                                                Text(
                                                                    text = "点看",
                                                                    color = theme.textSecondary,
                                                                    fontSize = 8.5.sp
                                                                )
                                                            }
                                                        }
                                                    }
                                                    Spacer(modifier = Modifier.width(12.dp))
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
                                                            fontSize = 14.5.sp,
                                                            fontWeight = FontWeight.SemiBold,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                        if (item.description.isNotBlank()) {
                                                            Spacer(modifier = Modifier.height(2.dp))
                                                            Text(
                                                                text = item.description,
                                                                color = theme.textSecondary,
                                                                fontSize = 11.sp,
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis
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
                                                                            showToast("已下载「${imported.brand} · ${imported.name}」")
                                                                        }.onFailure { err ->
                                                                            showToast(err.message ?: "下载失败，请重试")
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
                                                text = "在线源：GitHub 精选库（优先国内 CDN 加速 · 本地已缓存）",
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
        }

        // 主题适配的高美感「风格对比预览浮层」（点击任意风格条目弹出）
        AnimatedVisibility(
            visible = previewTarget != null,
            enter = fadeIn(tween(180)) + scaleIn(initialScale = 0.94f, animationSpec = tween(200)),
            exit = fadeOut(tween(150)) + scaleOut(targetScale = 0.95f, animationSpec = tween(150))
        ) {
            previewTarget?.let { target ->
                val isInstalled = localStyles.any { it.id == target.id }
                val isDownloading = target.id in downloadingIds
                LutPreviewOverlayCard(
                    target = target,
                    isInstalled = isInstalled,
                    isDownloading = isDownloading,
                    isLoadingPreview = previewLoading,
                    previewError = previewError,
                    originalBitmap = repository.getRichOriginalPreview(),
                    splitBitmap = previewSplitBitmap,
                    fullGradedBitmap = previewFullBitmap,
                    onDismiss = { previewTarget = null },
                    onActionClick = {
                        if (isInstalled) {
                            previewTarget = null
                            onSelectAndApply(target.id)
                            onBack()
                        } else {
                            val onlineItem = target.onlineItem ?: return@LutPreviewOverlayCard
                            scope.launch {
                                downloadingIds = downloadingIds + onlineItem.id
                                val res = repository.downloadOnlineStyle(onlineItem)
                                downloadingIds = downloadingIds - onlineItem.id
                                res.onSuccess { imported ->
                                    reloadLocal()
                                    previewTarget = null
                                    onSelectAndApply(imported.id)
                                    onBack()
                                }.onFailure { err ->
                                    showToast(err.message ?: "下载失败，请重试")
                                }
                            }
                        }
                    }
                )
            }
        }

        // 底部精致悬浮胶囊 Toast（不挤压页面布局，1 秒后自动平滑消失）
        AnimatedVisibility(
            visible = toastMessage != null,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(220)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 26.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = theme.adviceBarBg,
                border = BorderStroke(0.9.dp, theme.accent.copy(alpha = 0.55f)),
                shadowElevation = 10.dp
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(theme.accent)
                    )
                    Text(
                        text = toastMessage.orEmpty(),
                        color = theme.textPrimary,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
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
                        showToast("已导入并应用「${item.brand} · ${item.name}」")
                    }.onFailure { err ->
                        showToast(err.message ?: "导入失败，请确认文件格式为标准 3D .cube")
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
                showToast("已更新「$brand · $name」")
            }
        )
    }
}

@Composable
private fun LutPreviewOverlayCard(
    target: PreviewTarget,
    isInstalled: Boolean,
    isDownloading: Boolean,
    isLoadingPreview: Boolean,
    previewError: String?,
    originalBitmap: Bitmap,
    splitBitmap: Bitmap?,
    fullGradedBitmap: Bitmap?,
    onDismiss: () -> Unit,
    onActionClick: () -> Unit
) {
    val theme = LocalCameraTheme.current
    var holdingFullView by remember(target.id) { mutableStateOf(false) }
    val displayBitmap = remember(holdingFullView, splitBitmap, fullGradedBitmap, originalBitmap) {
        when {
            holdingFullView && fullGradedBitmap != null -> fullGradedBitmap.asImageBitmap()
            splitBitmap != null -> splitBitmap.asImageBitmap()
            else -> originalBitmap.asImageBitmap()
        }
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.68f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss
            )
            .padding(horizontal = 22.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = theme.adviceBarBg,
            border = BorderStroke(1.dp, theme.adviceBarBorder),
            shadowElevation = 16.dp,
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                )
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                // 1. 顶部样图对比预览窗（默认左右分屏对比，按住切换全幅效果图）
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(360f / 216f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(theme.surfaceElevated)
                        .border(0.8.dp, theme.divider, RoundedCornerShape(14.dp))
                        .pointerInput(fullGradedBitmap) {
                            detectTapGestures(
                                onPress = {
                                    if (fullGradedBitmap != null) {
                                        holdingFullView = true
                                        tryAwaitRelease()
                                        holdingFullView = false
                                    }
                                }
                            )
                        }
                ) {
                    Image(
                        bitmap = displayBitmap,
                        contentDescription = "${target.brand} ${target.name} 预览",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )

                    if (!isLoadingPreview && previewError == null && splitBitmap != null) {
                        if (!holdingFullView) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = Color.Black.copy(alpha = 0.56f),
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(8.dp)
                            ) {
                                Text(
                                    text = "原图",
                                    color = Color.White,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = theme.accent,
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(8.dp)
                            ) {
                                Text(
                                    text = "${target.brand} 效果",
                                    color = theme.onAccent,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = Color.Black.copy(alpha = 0.52f),
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = 8.dp)
                            ) {
                                Text(
                                    text = "按住画面查看全幅效果",
                                    color = Color.White.copy(alpha = 0.88f),
                                    fontSize = 9.5.sp,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
                                )
                            }
                        } else {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = theme.accent,
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(8.dp)
                            ) {
                                Text(
                                    text = "全幅效果",
                                    color = theme.onAccent,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }

                    if (isLoadingPreview) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = 0.35f))
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                CircularProgressIndicator(
                                    color = theme.accent,
                                    strokeWidth = 2.5.dp,
                                    modifier = Modifier.size(26.dp)
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "正在渲染实时对比…",
                                    color = Color.White,
                                    fontSize = 11.sp
                                )
                            }
                        }
                    } else if (previewError != null) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = 0.55f))
                                .padding(12.dp)
                        ) {
                            Text(
                                text = previewError,
                                color = Color.White,
                                fontSize = 11.5.sp
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // 2. 厂牌徽章 + 标题 + 场景说明
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(7.dp),
                        color = theme.accent.copy(alpha = 0.16f)
                    ) {
                        Text(
                            text = target.brand,
                            color = theme.accent,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                    Text(
                        text = target.colorSpaceTag,
                        color = theme.textSecondary,
                        fontSize = 11.sp
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = target.name,
                    color = theme.textPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold
                )

                Spacer(modifier = Modifier.height(4.dp))

                Text(
                    text = target.subtitle,
                    color = theme.textSecondary,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp
                )

                Spacer(modifier = Modifier.height(16.dp))

                // 3. 底部主题适配操作按钮
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = theme.surfaceElevated,
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                            .clickable(onClick = onDismiss)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = "关闭",
                                color = theme.textPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = theme.accent,
                        modifier = Modifier
                            .weight(1.4f)
                            .height(42.dp)
                            .clickable(enabled = !isDownloading, onClick = onActionClick)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            if (isDownloading) {
                                CircularProgressIndicator(
                                    color = theme.onAccent,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(18.dp)
                                )
                            } else {
                                Text(
                                    text = if (isInstalled) "立即使用" else "下载并使用",
                                    color = theme.onAccent,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        }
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
