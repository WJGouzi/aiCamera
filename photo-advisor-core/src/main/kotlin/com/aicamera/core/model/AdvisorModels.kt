package com.aicamera.core.model

import kotlinx.serialization.Serializable

/**
 * 国内主流视觉大模型服务商预设（均原生兼容 OpenAI Chat Completions 协议）
 */
enum class ProviderPreset(
    val displayName: String,
    val baseUrl: String,
    val defaultModel: String
) {
    QWEN_FLASH(
        displayName = "通义千问",
        baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
        defaultModel = "qwen3-vl-plus"
    ),
    DOUBAO_VISION(
        displayName = "豆包视觉",
        baseUrl = "https://ark.cn-beijing.volces.com/api/v3",
        defaultModel = "doubao-1-5-vision-lite-250315"
    ),
    ZHIPU_GLM(
        displayName = "智谱",
        baseUrl = "https://open.bigmodel.cn/api/paas/v4",
        defaultModel = "glm-4v-flash"
    ),
    CUSTOM(
        displayName = "自定义",
        baseUrl = "",
        defaultModel = ""
    )
}

data class ProviderConfig(
    val baseUrl: String = ProviderPreset.QWEN_FLASH.baseUrl,
    val apiKey: String,
    val model: String = ProviderPreset.QWEN_FLASH.defaultModel,
    val maxLongEdgePx: Int = 512,
    val jpegQuality: Int = 65,
    val timeoutSeconds: Long = 16L
) {
    companion object {
        fun fromPreset(preset: ProviderPreset, apiKey: String, modelOverride: String? = null): ProviderConfig {
            return ProviderConfig(
                baseUrl = preset.baseUrl,
                apiKey = apiKey,
                model = modelOverride?.takeIf { it.isNotBlank() } ?: preset.defaultModel
            )
        }
    }
}

/**
 * B 引擎（纯端侧 0 Token）采样得到的当前画面元数据
 */
@Serializable
data class FrameMeta(
    val currentZoom: Float = 1.0f,
    val minZoom: Float = 0.6f,
    val maxZoom: Float = 10.0f,
    val currentEv: Float = 0.0f,
    val highlightRatio: Float = 0.0f,
    val shadowRatio: Float = 0.0f,
    val rollDegrees: Float = 0.0f,
    val viewfinderAspect: Float = 0.75f,
    val lockedAspectLabel: String = ""
)

@Serializable
data class NormalizedBox(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float
)

@Serializable
data class NormalizedPoint(
    val x: Float,
    val y: Float
)

/**
 * 经过安全校验和“大白话翻译”后的最终拍摄建议
 */
data class PhotoAdvice(
    val cropBox: NormalizedBox,
    val aspectRatio: String = "3:4",
    val zoomRatio: Float,
    val evDelta: Float,
    val focusPoint: NormalizedPoint,
    val moveHint: String,
    val plainParamSummary: String,
    val usageTokens: Int,
    val latencyMs: Long,
    val modelUsed: String
)
