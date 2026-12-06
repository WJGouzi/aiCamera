package com.aicamera.app.lut

enum class LutSource(val label: String) {
    BUILTIN("内置"),
    ONLINE("在线库"),
    IMPORTED("导入")
}

class CubeLut(
    val title: String,
    val size: Int,
    val domainMin: FloatArray,
    val domainMax: FloatArray,
    val rgbaBytes: ByteArray
)

data class LutStyleItem(
    val id: String,
    val brand: String,
    val name: String,
    val description: String,
    val source: LutSource,
    val assetOrFilePath: String,
    val enabledInDrawer: Boolean = true,
    val sortOrder: Int = 0,
    val lastIntensity: Float = 1.0f
)

data class OnlineLutCatalogItem(
    val id: String,
    val brand: String,
    val name: String,
    val description: String,
    val colorSpace: String,
    val file: String,
    val sizeBytes: Long
)

object LutBrandCatalog {
    val presets: List<String> = listOf(
        "富士", "徕卡", "蔡司", "哈苏", "柯达", "Insta360", "大疆", "索尼", "理光", "佳能", "电影", "日系", "自定义"
    )

    fun guessBrandFromFilename(fileName: String): String {
        val lower = fileName.lowercase()
        return when {
            "fuji" in lower || "fujifilm" in lower || "classic" in lower || "eterna" in lower ||
                "velvia" in lower || "provia" in lower || "astia" in lower || "acros" in lower ||
                "nostalgic" in lower || "富士" in fileName -> "富士"
            "leica" in lower || "徕卡" in fileName -> "徕卡"
            "zeiss" in lower || "蔡司" in fileName -> "蔡司"
            "hasselblad" in lower || "hncs" in lower || "xpan" in lower || "哈苏" in fileName -> "哈苏"
            "kodak" in lower || "portra" in lower || "gold" in lower || "ektar" in lower ||
                "2383" in lower || "柯达" in fileName -> "柯达"
            "insta360" in lower || "insta" in lower || "ace" in lower -> "Insta360"
            "dji" in lower || "d-log" in lower || "dlog" in lower || "大疆" in fileName -> "大疆"
            "sony" in lower || "slog" in lower || "s-log" in lower || "索尼" in fileName -> "索尼"
            "ricoh" in lower || "gr" in lower || "理光" in fileName -> "理光"
            "canon" in lower || "佳能" in fileName -> "佳能"
            "cine" in lower || "film" in lower || "teal" in lower || "电影" in fileName -> "电影"
            "jp" in lower || "japan" in lower || "日系" in fileName -> "日系"
            else -> "自定义"
        }
    }

    fun cleanNameFromFilename(fileName: String): String {
        return fileName
            .substringBeforeLast('.')
            .replace('_', ' ')
            .replace('-', ' ')
            .trim()
            .ifBlank { "自定义风格" }
            .take(24)
    }
}
