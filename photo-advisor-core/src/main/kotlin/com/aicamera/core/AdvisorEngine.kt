package com.aicamera.core

import com.aicamera.core.client.OpenAiVisionClient
import com.aicamera.core.model.FrameMeta
import com.aicamera.core.model.ModelCatalogDescriber
import com.aicamera.core.model.PhotoAdvice
import com.aicamera.core.model.ProviderConfig
import com.aicamera.core.model.VisionModelOption
import com.aicamera.core.parser.AdviceParser
import com.aicamera.core.prompt.PromptBuilder

/**
 * photo-advisor-core 对外唯一入口：
 * 既可在桌面端直接批测与 A/B 评测本地相册图片，也可直接引入 Android App 独立运行。
 */
class AdvisorEngine(
    private val config: ProviderConfig,
    private val visionClient: OpenAiVisionClient = OpenAiVisionClient(config)
) {

    fun listVisionModelOptions(): Result<List<VisionModelOption>> = runCatching {
        visionClient.listVisionModels().map(ModelCatalogDescriber::describe)
    }

    fun listVisionModels(): Result<List<String>> = runCatching {
        visionClient.listVisionModels()
    }

    fun analyzeFrame(
        compressedJpegBytes: ByteArray,
        meta: FrameMeta = FrameMeta()
    ): Result<PhotoAdvice> = runCatching {
        val userPrompt = PromptBuilder.buildUserPrompt(meta)
        val raw = visionClient.requestAdvice(
            systemPrompt = PromptBuilder.SYSTEM_PROMPT,
            userPrompt = userPrompt,
            jpegBytes = compressedJpegBytes
        )
        AdviceParser.parse(
            rawContent = raw.content,
            meta = meta,
            usageTokens = raw.totalTokens,
            latencyMs = raw.latencyMs,
            modelUsed = raw.modelUsed
        )
    }

    /**
     * 保留 v1.0.0 Prompt 入口，专门服务桌面端 BatchPhotoEvaluator 同模型 A/B 对比评测
     */
    fun analyzeFrameV1(
        compressedJpegBytes: ByteArray,
        meta: FrameMeta = FrameMeta()
    ): Result<PhotoAdvice> = runCatching {
        val userPrompt = PromptBuilder.buildV1UserPrompt(meta)
        val raw = visionClient.requestAdvice(
            systemPrompt = PromptBuilder.V1_SYSTEM_PROMPT,
            userPrompt = userPrompt,
            jpegBytes = compressedJpegBytes
        )
        AdviceParser.parse(
            rawContent = raw.content,
            meta = meta,
            usageTokens = raw.totalTokens,
            latencyMs = raw.latencyMs,
            modelUsed = raw.modelUsed
        )
    }
}
