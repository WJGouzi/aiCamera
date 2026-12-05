package com.aicamera.app.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

enum class CameraThemeId(
    val displayName: String,
    val subtitle: String,
    val previewBg: Color,
    val previewAccent: Color
) {
    ZEISS_DARK(
        displayName = "蔡司暗黑",
        subtitle = "纯黑息屏 · 暖琥珀金",
        previewBg = Color(0xFF000000),
        previewAccent = Color(0xFFF5B942)
    ),
    LEICA_RED(
        displayName = "徕卡赤红",
        subtitle = "炭黑机身 · 德系红点",
        previewBg = Color(0xFF0B0B0C),
        previewAccent = Color(0xFFE2231A)
    ),
    FUJI_GREEN(
        displayName = "富士森绿",
        subtitle = "胶片墨绿 · 奶油米白",
        previewBg = Color(0xFF121614),
        previewAccent = Color(0xFF6BBF86)
    ),
    DAYLIGHT_WHITE(
        displayName = "日光极简白",
        subtitle = "雾白机身 · 强光清晰",
        previewBg = Color(0xFFF7F7F5),
        previewAccent = Color(0xFFE86A33)
    )
}

@Immutable
data class CameraThemeTokens(
    val id: CameraThemeId,
    val isLight: Boolean,
    val chromeBg: Color,
    val surfaceBg: Color,
    val surfaceElevated: Color,
    val divider: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val accent: Color,
    val onAccent: Color,
    val bracketColor: Color,
    val shutterRing: Color,
    val shutterFill: Color,
    val shutterInnerDot: Color?,
    val adviceBarBg: Color,
    val adviceBarBorder: Color
)

object CameraThemes {
    val ZeissDark = CameraThemeTokens(
        id = CameraThemeId.ZEISS_DARK,
        isLight = false,
        chromeBg = Color(0xFF000000),
        surfaceBg = Color(0xFF1C1C1E),
        surfaceElevated = Color(0xFF2C2C2E),
        divider = Color(0xFF2C2C2E),
        textPrimary = Color(0xFFFFFFFF),
        textSecondary = Color(0xFF8E8E93),
        accent = Color(0xFFF5B942),
        onAccent = Color(0xFF111111),
        bracketColor = Color(0xFFF5B942),
        shutterRing = Color(0xFFFFFFFF),
        shutterFill = Color(0xFFFFFFFF),
        shutterInnerDot = null,
        adviceBarBg = Color(0xE0141414),
        adviceBarBorder = Color(0x24FFFFFF)
    )

    val LeicaRed = CameraThemeTokens(
        id = CameraThemeId.LEICA_RED,
        isLight = false,
        chromeBg = Color(0xFF0B0B0C),
        surfaceBg = Color(0xFF18181B),
        surfaceElevated = Color(0xFF27272A),
        divider = Color(0xFF27272A),
        textPrimary = Color(0xFFF5F5F2),
        textSecondary = Color(0xFF8A8A90),
        accent = Color(0xFFE2231A),
        onAccent = Color(0xFFFFFFFF),
        bracketColor = Color(0xFFE2231A),
        shutterRing = Color(0xFFF5F5F2),
        shutterFill = Color(0xFFF5F5F2),
        shutterInnerDot = Color(0xFFE2231A),
        adviceBarBg = Color(0xE6161618),
        adviceBarBorder = Color(0x24FFFFFF)
    )

    val FujiGreen = CameraThemeTokens(
        id = CameraThemeId.FUJI_GREEN,
        isLight = false,
        chromeBg = Color(0xFF121614),
        surfaceBg = Color(0xFF1C231F),
        surfaceElevated = Color(0xFF28332D),
        divider = Color(0xFF2B3630),
        textPrimary = Color(0xFFEFECE4),
        textSecondary = Color(0xFF8E9B93),
        accent = Color(0xFF6BBF86),
        onAccent = Color(0xFF0F1712),
        bracketColor = Color(0xFF6BBF86),
        shutterRing = Color(0xFFEFECE4),
        shutterFill = Color(0xFFEFECE4),
        shutterInnerDot = null,
        adviceBarBg = Color(0xEA1A211D),
        adviceBarBorder = Color(0x386BBF86)
    )

    val DaylightWhite = CameraThemeTokens(
        id = CameraThemeId.DAYLIGHT_WHITE,
        isLight = true,
        chromeBg = Color(0xFFF7F7F5),
        surfaceBg = Color(0xFFEAEAE6),
        surfaceElevated = Color(0xFFFFFFFF),
        divider = Color(0xFFDCDCD6),
        textPrimary = Color(0xFF1A1A1A),
        textSecondary = Color(0xFF6E6E73),
        accent = Color(0xFFE86A33),
        onAccent = Color(0xFFFFFFFF),
        bracketColor = Color(0xFFFFFFFF),
        shutterRing = Color(0xFF1A1A1A),
        shutterFill = Color(0xFF1A1A1A),
        shutterInnerDot = null,
        adviceBarBg = Color(0xEBFFFFFF),
        adviceBarBorder = Color(0x1F000000)
    )

    fun of(id: CameraThemeId): CameraThemeTokens = when (id) {
        CameraThemeId.ZEISS_DARK -> ZeissDark
        CameraThemeId.LEICA_RED -> LeicaRed
        CameraThemeId.FUJI_GREEN -> FujiGreen
        CameraThemeId.DAYLIGHT_WHITE -> DaylightWhite
    }
}

val LocalCameraTheme = staticCompositionLocalOf { CameraThemes.ZeissDark }

@Composable
fun AiCameraTheme(
    themeId: CameraThemeId,
    content: @Composable () -> Unit
) {
    val tokens = CameraThemes.of(themeId)
    CompositionLocalProvider(LocalCameraTheme provides tokens) {
        content()
    }
}
