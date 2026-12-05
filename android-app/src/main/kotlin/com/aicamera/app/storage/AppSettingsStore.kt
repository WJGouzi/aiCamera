package com.aicamera.app.storage

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.aicamera.app.theme.CameraThemeId
import com.aicamera.core.model.ProviderConfig
import com.aicamera.core.model.ProviderPreset
import java.time.YearMonth

data class AppSettings(
    val themeId: CameraThemeId = CameraThemeId.ZEISS_DARK,
    val enableLevelGuide: Boolean = true,
    val enableExposureHint: Boolean = true,
    val enableGridLines: Boolean = true,
    val providerPreset: ProviderPreset = ProviderPreset.QWEN_FLASH,
    val apiKey: String = "",
    val customBaseUrl: String = "",
    val customModel: String = "",
    val maxLongEdgePx: Int = 512,
    val monthlyCalls: Int = 0,
    val monthlyTokens: Int = 0
) {
    fun toProviderConfig(): ProviderConfig {
        val baseUrl = if (providerPreset == ProviderPreset.CUSTOM) {
            customBaseUrl.trim()
        } else {
            providerPreset.baseUrl
        }
        val model = if (providerPreset == ProviderPreset.CUSTOM) {
            customModel.trim()
        } else {
            customModel.trim().ifBlank { providerPreset.defaultModel }
        }
        return ProviderConfig(
            baseUrl = baseUrl,
            apiKey = apiKey.trim(),
            model = model,
            maxLongEdgePx = maxLongEdgePx
        )
    }

    /**
     * 按主流 Flash 视觉模型均价估算本月人民币花费
     */
    fun estimatedMonthlyRmb(): Double = (monthlyTokens / 1_000_000.0) * 1.6
}

class AppSettingsStore(context: Context) {

    private val prefs: SharedPreferences = createSecurePrefs(context)

    fun load(): AppSettings {
        val currentMonth = YearMonth.now().toString()
        val savedMonth = prefs.getString(KEY_MONTH, currentMonth)
        val sameMonth = savedMonth == currentMonth

        val themeName = prefs.getString(KEY_THEME, CameraThemeId.ZEISS_DARK.name)
        val themeId = CameraThemeId.entries.find { it.name == themeName } ?: CameraThemeId.ZEISS_DARK

        val presetName = prefs.getString(KEY_PROVIDER, ProviderPreset.QWEN_FLASH.name)
        val preset = ProviderPreset.entries.find { it.name == presetName } ?: ProviderPreset.QWEN_FLASH

        return AppSettings(
            themeId = themeId,
            enableLevelGuide = prefs.getBoolean(KEY_LEVEL_GUIDE, true),
            enableExposureHint = prefs.getBoolean(KEY_EXPOSURE_HINT, true),
            enableGridLines = prefs.getBoolean(KEY_GRID_LINES, true),
            providerPreset = preset,
            apiKey = prefs.getString(KEY_API_KEY, "").orEmpty(),
            customBaseUrl = prefs.getString(KEY_CUSTOM_URL, "").orEmpty(),
            customModel = prefs.getString(KEY_CUSTOM_MODEL, "").orEmpty(),
            maxLongEdgePx = prefs.getInt(KEY_MAX_EDGE, 512),
            monthlyCalls = if (sameMonth) prefs.getInt(KEY_MONTHLY_CALLS, 0) else 0,
            monthlyTokens = if (sameMonth) prefs.getInt(KEY_MONTHLY_TOKENS, 0) else 0
        )
    }

    fun save(settings: AppSettings) {
        prefs.edit()
            .putString(KEY_THEME, settings.themeId.name)
            .putBoolean(KEY_LEVEL_GUIDE, settings.enableLevelGuide)
            .putBoolean(KEY_EXPOSURE_HINT, settings.enableExposureHint)
            .putBoolean(KEY_GRID_LINES, settings.enableGridLines)
            .putString(KEY_PROVIDER, settings.providerPreset.name)
            .putString(KEY_API_KEY, settings.apiKey)
            .putString(KEY_CUSTOM_URL, settings.customBaseUrl)
            .putString(KEY_CUSTOM_MODEL, settings.customModel)
            .putInt(KEY_MAX_EDGE, settings.maxLongEdgePx)
            .apply()
    }

    fun recordUsage(tokens: Int): AppSettings {
        val currentMonth = YearMonth.now().toString()
        val current = load()
        val nextCalls = current.monthlyCalls + 1
        val nextTokens = current.monthlyTokens + tokens.coerceAtLeast(0)
        prefs.edit()
            .putString(KEY_MONTH, currentMonth)
            .putInt(KEY_MONTHLY_CALLS, nextCalls)
            .putInt(KEY_MONTHLY_TOKENS, nextTokens)
            .apply()
        return current.copy(monthlyCalls = nextCalls, monthlyTokens = nextTokens)
    }

    private fun createSecurePrefs(context: Context): SharedPreferences {
        return runCatching {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context,
                "aicamera_secure_prefs",
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }.getOrElse {
            context.getSharedPreferences("aicamera_fallback_prefs", Context.MODE_PRIVATE)
        }
    }

    private companion object {
        const val KEY_THEME = "theme_id"
        const val KEY_LEVEL_GUIDE = "enable_level_guide"
        const val KEY_EXPOSURE_HINT = "enable_exposure_hint"
        const val KEY_GRID_LINES = "enable_grid_lines"
        const val KEY_PROVIDER = "provider_preset"
        const val KEY_API_KEY = "api_key"
        const val KEY_CUSTOM_URL = "custom_base_url"
        const val KEY_CUSTOM_MODEL = "custom_model"
        const val KEY_MAX_EDGE = "max_long_edge"
        const val KEY_MONTH = "usage_month"
        const val KEY_MONTHLY_CALLS = "monthly_calls"
        const val KEY_MONTHLY_TOKENS = "monthly_tokens"
    }
}
