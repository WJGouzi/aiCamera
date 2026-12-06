package com.aicamera.app.lut

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/**
 * 3D LUT 本地与在线风格仓库（零自建后端）：
 * - APK assets/luts/ 内置 6 套精选 Rec.709 核心风格（断网可用）
 * - 支持系统 SAF 手动导入外部 .cube 并自定义厂牌与名称
 * - 在线风格库直连 GitHub 仓库（jsDelivr 国内 CDN 主源 + raw.githubusercontent.com 兜底）
 */
class LutRepository(private val context: Context) {

    private val lutDir = File(context.filesDir, "luts").apply { mkdirs() }
    private val downloadedFilesDir = File(lutDir, "files").apply { mkdirs() }
    private val metaFile = File(lutDir, "styles_meta.json")
    private val onlineCatalogCacheFile = File(lutDir, "online_catalog_cache.json")
    private val prefs = context.getSharedPreferences("aicamera_lut_prefs", Context.MODE_PRIVATE)

    private val lutCache = object : LruCache<String, CubeLut>(16) {}
    private val previewBytesCache = object : LruCache<String, ByteArray>(24) {}
    private val thumbCache = object : LruCache<String, Bitmap>(48) {}
    private val sampleArt: Bitmap by lazy { CubeLutProcessor.createSampleArtBitmap(128) }
    private val richPreviewArt: Bitmap by lazy { CubeLutProcessor.createRichPreviewArtBitmap(360, 216) }

    private val lock = Any()

    init {
        ensureSeededLocked()
    }

    fun getActiveStyleId(): String? = prefs.getString(KEY_ACTIVE_STYLE_ID, null)?.takeIf { it.isNotBlank() }

    fun setActiveStyleId(styleId: String?) {
        prefs.edit().putString(KEY_ACTIVE_STYLE_ID, styleId.orEmpty()).apply()
    }

    fun loadAllStyles(): List<LutStyleItem> = synchronized(lock) {
        readStylesLocked().sortedBy { it.sortOrder }
    }

    fun loadDrawerStyles(): List<LutStyleItem> = loadAllStyles()

    fun getOriginalThumbnail(): Bitmap {
        val key = "__original__"
        return thumbCache.get(key) ?: CubeLutProcessor.renderThumbnail(sampleArt, null).also {
            thumbCache.put(key, it)
        }
    }

    fun getStyleThumbnail(style: LutStyleItem): Bitmap? {
        thumbCache.get(style.id)?.let { return it }
        val lut = loadCubeLut(style) ?: return null
        val thumb = CubeLutProcessor.renderThumbnail(sampleArt, lut)
        thumbCache.put(style.id, thumb)
        return thumb
    }

    fun getCachedThumbnailById(id: String): Bitmap? = thumbCache.get(id)

    fun getRichOriginalPreview(): Bitmap = richPreviewArt

    /**
     * 生成「原图 ｜ 效果」分屏对比图与全幅效果图（在线未安装风格支持按需拉取约 18KB .cube 内存预览并复用下载字节）
     */
    suspend fun loadPreviewBitmaps(
        styleId: String,
        localStyle: LutStyleItem? = null,
        onlineItem: OnlineLutCatalogItem? = null
    ): Result<Pair<Bitmap, Bitmap>> = withContext(Dispatchers.IO) {
        runCatching {
            val lut = when {
                localStyle != null -> loadCubeLut(localStyle)
                    ?: throw IOException("无法解析本地 LUT 文件")
                lutCache.get(styleId) != null -> lutCache.get(styleId)
                onlineItem != null -> {
                    val bytes = previewBytesCache.get(styleId) ?: downloadBytesWithFallback(onlineItem.file).also {
                        previewBytesCache.put(styleId, it)
                    }
                    CubeLutParser.parse(bytes.inputStream(), onlineItem.name).also { parsed ->
                        lutCache.put(styleId, parsed)
                        if (thumbCache.get(styleId) == null) {
                            thumbCache.put(styleId, CubeLutProcessor.renderThumbnail(sampleArt, parsed))
                        }
                    }
                }
                else -> throw IOException("未找到风格数据源")
            }
            val split = CubeLutProcessor.renderSplitComparison(richPreviewArt, lut)
            val full = CubeLutProcessor.applyToBitmap(richPreviewArt, lut, 1.0f)
            split to full
        }
    }

    fun loadCubeLut(style: LutStyleItem): CubeLut? {
        lutCache.get(style.id)?.let { return it }
        val parsed = runCatching {
            when (style.source) {
                LutSource.BUILTIN -> context.assets.open(style.assetOrFilePath).use {
                    CubeLutParser.parse(it, style.name)
                }
                LutSource.ONLINE, LutSource.IMPORTED -> FileInputStream(File(style.assetOrFilePath)).use {
                    CubeLutParser.parse(it, style.name)
                }
            }
        }.getOrNull() ?: return null
        lutCache.put(style.id, parsed)
        return parsed
    }

    fun updateStyleIntensity(styleId: String, intensity: Float) {
        synchronized(lock) {
            val clamped = intensity.coerceIn(0f, 1f)
            val updated = readStylesLocked().map { item ->
                if (item.id == styleId) item.copy(lastIntensity = clamped) else item
            }
            writeStylesLocked(updated)
        }
    }

    fun updateStyleMeta(
        styleId: String,
        brand: String,
        name: String,
        enabledInDrawer: Boolean
    ) {
        synchronized(lock) {
            val updated = readStylesLocked().map { item ->
                if (item.id == styleId) {
                    item.copy(
                        brand = brand.trim().ifBlank { item.brand },
                        name = name.trim().ifBlank { item.name },
                        enabledInDrawer = enabledInDrawer
                    )
                } else {
                    item
                }
            }
            writeStylesLocked(updated)
        }
    }

    fun moveStyleToTop(styleId: String) {
        synchronized(lock) {
            val current = readStylesLocked().sortedBy { it.sortOrder }.toMutableList()
            val idx = current.indexOfFirst { it.id == styleId }
            if (idx > 0) {
                val target = current.removeAt(idx)
                current.add(0, target)
                val reindexed = current.mapIndexed { index, item -> item.copy(sortOrder = index) }
                writeStylesLocked(reindexed)
            }
        }
    }

    fun deleteStyle(styleId: String): Boolean {
        synchronized(lock) {
            val current = readStylesLocked()
            val target = current.find { it.id == styleId } ?: return false
            if (target.source == LutSource.BUILTIN) return false
            runCatching { File(target.assetOrFilePath).delete() }
            lutCache.remove(styleId)
            thumbCache.remove(styleId)
            val remaining = current.filterNot { it.id == styleId }
                .sortedBy { it.sortOrder }
                .mapIndexed { index, item -> item.copy(sortOrder = index) }
            writeStylesLocked(remaining)
            if (getActiveStyleId() == styleId) {
                setActiveStyleId(null)
            }
            return true
        }
    }

    fun importCubeUri(
        uri: Uri,
        brandOverride: String? = null,
        nameOverride: String? = null
    ): Result<LutStyleItem> = runCatching {
        val displayName = resolveFileName(uri) ?: "custom.cube"
        val rawBytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IOException("无法读取所选文件")
        val parsed = CubeLutParser.parse(rawBytes.inputStream(), displayName)

        val id = "imp_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}"
        val destFile = File(downloadedFilesDir, "$id.cube")
        destFile.writeBytes(rawBytes)

        val guessedBrand = LutBrandCatalog.guessBrandFromFilename(displayName)
        val cleanName = LutBrandCatalog.cleanNameFromFilename(displayName)
        val finalBrand = brandOverride?.trim()?.takeIf { it.isNotBlank() } ?: guessedBrand
        val finalName = nameOverride?.trim()?.takeIf { it.isNotBlank() } ?: cleanName

        synchronized(lock) {
            val existing = readStylesLocked()
            val nextOrder = (existing.maxOfOrNull { it.sortOrder } ?: -1) + 1
            val item = LutStyleItem(
                id = id,
                brand = finalBrand,
                name = finalName,
                description = "手动导入 · ${parsed.size}³ 3D LUT",
                source = LutSource.IMPORTED,
                assetOrFilePath = destFile.absolutePath,
                enabledInDrawer = true,
                sortOrder = nextOrder,
                lastIntensity = 1.0f
            )
            lutCache.put(id, parsed)
            writeStylesLocked(existing + item)
            item
        }
    }

    data class CachedOnlineCatalog(
        val items: List<OnlineLutCatalogItem>,
        val fetchedAtMs: Long
    )

    fun loadCachedOnlineCatalog(): CachedOnlineCatalog? {
        if (!onlineCatalogCacheFile.exists()) return null
        return runCatching {
            val root = JSONObject(onlineCatalogCacheFile.readText(Charsets.UTF_8))
            val fetchedAtMs = root.optLong("fetchedAtMs", 0L)
            val items = parseCatalogItems(root.getJSONArray("items"))
            CachedOnlineCatalog(items = items, fetchedAtMs = fetchedAtMs)
        }.getOrNull()
    }

    suspend fun fetchOnlineCatalog(): Result<CachedOnlineCatalog> = withContext(Dispatchers.IO) {
        runCatching {
            val bestRoot = fetchNewestManifest()
            val arr = bestRoot.getJSONArray("items")
            val items = parseCatalogItems(arr)
            val now = System.currentTimeMillis()
            val cacheObj = JSONObject().apply {
                put("fetchedAtMs", now)
                put("version", bestRoot.optInt("version", 1))
                put("items", arr)
            }
            onlineCatalogCacheFile.writeText(cacheObj.toString(), Charsets.UTF_8)
            CachedOnlineCatalog(items = items, fetchedAtMs = now)
        }
    }

    private fun parseCatalogItems(arr: JSONArray): List<OnlineLutCatalogItem> {
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                add(
                    OnlineLutCatalogItem(
                        id = obj.getString("id"),
                        brand = obj.getString("brand"),
                        name = obj.getString("name"),
                        description = obj.optString("description", ""),
                        colorSpace = obj.optString("colorSpace", "Rec.709"),
                        file = obj.getString("file"),
                        sizeBytes = obj.optLong("sizeBytes", 0L)
                    )
                )
            }
        }
    }

    private fun fetchNewestManifest(): JSONObject {
        var bestRoot: JSONObject? = null
        var bestVersion = -1
        var lastError: Throwable? = null
        for (base in CATALOG_BASE_URLS) {
            try {
                val text = downloadUrlBytes(base + "manifest.json").toString(Charsets.UTF_8)
                val obj = JSONObject(text)
                val ver = obj.optInt("version", 1)
                if (bestRoot == null || ver > bestVersion) {
                    bestRoot = obj
                    bestVersion = ver
                }
                // raw / gcore 拿到最新清单即刻返回，避免多余等待
                if ("raw.githubusercontent.com" in base || ver >= MIN_EXPECTED_CATALOG_VERSION) {
                    return obj
                }
            } catch (t: Throwable) {
                lastError = t
            }
        }
        return bestRoot ?: throw IOException("在线风格库连接失败：${lastError?.message ?: "请检查网络"}", lastError)
    }

    suspend fun downloadOnlineStyle(catalogItem: OnlineLutCatalogItem): Result<LutStyleItem> =
        withContext(Dispatchers.IO) {
            runCatching {
                val rawBytes = previewBytesCache.get(catalogItem.id)
                    ?: downloadBytesWithFallback(catalogItem.file).also {
                        previewBytesCache.put(catalogItem.id, it)
                    }
                val parsed = lutCache.get(catalogItem.id)
                    ?: CubeLutParser.parse(rawBytes.inputStream(), catalogItem.name)

                val destFile = File(downloadedFilesDir, "${catalogItem.id}.cube")
                destFile.writeBytes(rawBytes)

                synchronized(lock) {
                    val existing = readStylesLocked().toMutableList()
                    val existingIdx = existing.indexOfFirst { it.id == catalogItem.id }
                    val item = if (existingIdx >= 0) {
                        existing[existingIdx].copy(
                            brand = catalogItem.brand,
                            name = catalogItem.name,
                            description = catalogItem.description,
                            source = LutSource.ONLINE,
                            assetOrFilePath = destFile.absolutePath,
                            enabledInDrawer = true
                        )
                    } else {
                        val nextOrder = (existing.maxOfOrNull { it.sortOrder } ?: -1) + 1
                        LutStyleItem(
                            id = catalogItem.id,
                            brand = catalogItem.brand,
                            name = catalogItem.name,
                            description = catalogItem.description,
                            source = LutSource.ONLINE,
                            assetOrFilePath = destFile.absolutePath,
                            enabledInDrawer = true,
                            sortOrder = nextOrder,
                            lastIntensity = 1.0f
                        )
                    }
                    if (existingIdx >= 0) {
                        existing[existingIdx] = item
                    } else {
                        existing.add(item)
                    }
                    lutCache.put(item.id, parsed)
                    thumbCache.remove(item.id)
                    writeStylesLocked(existing)
                    item
                }
            }
        }

    fun resolveFileName(uri: Uri): String? {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) return cursor.getString(idx)
                    }
                }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun downloadBytesWithFallback(relativePath: String): ByteArray {
        var lastError: Throwable? = null
        for (base in CATALOG_BASE_URLS) {
            try {
                return downloadUrlBytes(base + relativePath)
            } catch (t: Throwable) {
                lastError = t
            }
        }
        throw IOException("在线风格库连接失败：${lastError?.message ?: "请检查网络"}", lastError)
    }

    private fun downloadUrlBytes(fullUrl: String): ByteArray {
        val conn = (URL(fullUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 5000
            readTimeout = 8000
            useCaches = false
            requestMethod = "GET"
            setRequestProperty("Accept", "*/*")
            setRequestProperty("Cache-Control", "no-cache")
        }
        try {
            val code = conn.responseCode
            if (code in 200..299) {
                return conn.inputStream.use { it.readBytes() }
            }
            throw IOException("HTTP $code")
        } finally {
            conn.disconnect()
        }
    }

    private fun ensureSeededLocked() {
        synchronized(lock) {
            if (!metaFile.exists()) {
                writeStylesLocked(defaultBuiltinStyles())
            }
        }
    }

    private fun readStylesLocked(): List<LutStyleItem> {
        if (!metaFile.exists()) return defaultBuiltinStyles()
        return runCatching {
            val arr = JSONArray(metaFile.readText(Charsets.UTF_8))
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val source = LutSource.entries.find { it.name == obj.optString("source") }
                        ?: LutSource.BUILTIN
                    add(
                        LutStyleItem(
                            id = obj.getString("id"),
                            brand = obj.getString("brand"),
                            name = obj.getString("name"),
                            description = obj.optString("description", ""),
                            source = source,
                            assetOrFilePath = obj.getString("assetOrFilePath"),
                            enabledInDrawer = obj.optBoolean("enabledInDrawer", true),
                            sortOrder = obj.optInt("sortOrder", i),
                            lastIntensity = obj.optDouble("lastIntensity", 1.0).toFloat().coerceIn(0f, 1f)
                        )
                    )
                }
            }
        }.getOrElse { defaultBuiltinStyles() }
    }

    private fun writeStylesLocked(items: List<LutStyleItem>) {
        val arr = JSONArray()
        for (item in items) {
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("brand", item.brand)
                    put("name", item.name)
                    put("description", item.description)
                    put("source", item.source.name)
                    put("assetOrFilePath", item.assetOrFilePath)
                    put("enabledInDrawer", item.enabledInDrawer)
                    put("sortOrder", item.sortOrder)
                    put("lastIntensity", item.lastIntensity.toDouble())
                }
            )
        }
        metaFile.writeText(arr.toString(2), Charsets.UTF_8)
    }

    private fun defaultBuiltinStyles(): List<LutStyleItem> = listOf(
        LutStyleItem(
            id = "fuji_classic_neg",
            brand = "富士",
            name = "经典负片",
            description = "青绿阴影与暖调肤色，日常扫街质感",
            source = LutSource.BUILTIN,
            assetOrFilePath = "luts/fuji_classic_neg.cube",
            enabledInDrawer = true,
            sortOrder = 0
        ),
        LutStyleItem(
            id = "fuji_classic_chrome",
            brand = "富士",
            name = "经典正片",
            description = "克制低饱和与微青天空，纪实人文",
            source = LutSource.BUILTIN,
            assetOrFilePath = "luts/fuji_classic_chrome.cube",
            enabledInDrawer = true,
            sortOrder = 1
        ),
        LutStyleItem(
            id = "kodak_portra_400",
            brand = "柯达",
            name = "Portra 400",
            description = "通透暖润肤色，柔和日光人像胶片",
            source = LutSource.BUILTIN,
            assetOrFilePath = "luts/kodak_portra_400.cube",
            enabledInDrawer = true,
            sortOrder = 2
        ),
        LutStyleItem(
            id = "insta360_vivid_day",
            brand = "Insta360",
            name = "鲜明旅拍",
            description = "通透蓝天与明快反差，户外风景",
            source = LutSource.BUILTIN,
            assetOrFilePath = "luts/insta360_vivid_day.cube",
            enabledInDrawer = true,
            sortOrder = 3
        ),
        LutStyleItem(
            id = "leica_mono_hc",
            brand = "徕卡",
            name = "高反差黑白",
            description = "硬朗德系黑白影调，建筑与光影",
            source = LutSource.BUILTIN,
            assetOrFilePath = "luts/leica_mono_hc.cube",
            enabledInDrawer = true,
            sortOrder = 4
        ),
        LutStyleItem(
            id = "cinema_teal_orange",
            brand = "电影",
            name = "青橙质感",
            description = "暗部青蓝与高光暖橘分离色调",
            source = LutSource.BUILTIN,
            assetOrFilePath = "luts/cinema_teal_orange.cube",
            enabledInDrawer = true,
            sortOrder = 5
        )
    )

    companion object {
        private const val KEY_ACTIVE_STYLE_ID = "active_style_id"
        private const val MIN_EXPECTED_CATALOG_VERSION = 2
        private val CATALOG_BASE_URLS = listOf(
            "https://gcore.jsdelivr.net/gh/WJGouzi/aiCamera@main/lut-catalog/",
            "https://raw.githubusercontent.com/WJGouzi/aiCamera/main/lut-catalog/",
            "https://cdn.jsdelivr.net/gh/WJGouzi/aiCamera@main/lut-catalog/",
            "https://fastly.jsdelivr.net/gh/WJGouzi/aiCamera@main/lut-catalog/"
        )
    }
}
