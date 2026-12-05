package com.aicamera.core.model

/**
 * 动态拉取到的视觉模型及其人类可读的简介与单次预估花费
 */
data class VisionModelOption(
    val id: String,
    val tag: String,
    val priceHint: String,
    val description: String
)

object ModelCatalogDescriber {

    /**
     * 按拍照单帧（512px 压缩图约 600 Tokens）估算单次费用并生成大白话说明
     */
    fun describe(modelId: String): VisionModelOption {
        val lower = modelId.lowercase()
        return when {
            "glm-4v-flash" in lower -> VisionModelOption(
                id = modelId,
                tag = "免费/入门",
                priceHint = "免费或极低",
                description = "智谱轻量视觉模型，适合日常尝鲜与基础构图建议"
            )
            "vl-flash" in lower || "vision-lite" in lower -> VisionModelOption(
                id = modelId,
                tag = "省钱首选",
                priceHint = "约 ¥0.0005/次",
                description = "速度极快、花销极低，适合高频日常随手拍"
            )
            "vl-plus" in lower -> VisionModelOption(
                id = modelId,
                tag = "推荐均衡",
                priceHint = "约 ¥0.0015/次",
                description = "取景框定位准、光影判断稳，性价比最高"
            )
            "vl-max" in lower || "vision-pro" in lower -> VisionModelOption(
                id = modelId,
                tag = "旗舰精准",
                priceHint = "约 ¥0.004/次",
                description = "复杂逆光、人像层次与高级构图理解更细腻"
            )
            "ocr" in lower -> VisionModelOption(
                id = modelId,
                tag = "文字识别",
                priceHint = "约 ¥0.001/次",
                description = "偏重文档/招牌文字识别，普通拍照建议选 VL 系列"
            )
            "omni" in lower -> VisionModelOption(
                id = modelId,
                tag = "全模态",
                priceHint = "约 ¥0.002/次",
                description = "通用全模态模型，部分版本响应较慢；拍照建议优先选 VL 系列"
            )
            "vl" in lower || "vision" in lower || "4v" in lower || "qvq" in lower -> VisionModelOption(
                id = modelId,
                tag = "视觉模型",
                priceHint = "约 ¥0.002/次",
                description = "支持看图构图与手机参数推荐"
            )
            else -> VisionModelOption(
                id = modelId,
                tag = "可用模型",
                priceHint = "按平台计费",
                description = "当前密钥下可用的接口模型"
            )
        }
    }
}
