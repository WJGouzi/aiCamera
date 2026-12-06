package com.aicamera.core.client

import com.aicamera.core.model.ProviderConfig
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit

@Serializable
private data class ChatRequest(
    val model: String,
    val messages: List<ChatMessage>,
    val temperature: Double = 0.2,
    @SerialName("max_tokens") val maxTokens: Int = 560,
    @SerialName("enable_thinking") val enableThinking: Boolean? = null
)

@Serializable
private data class ChatMessage(
    val role: String,
    val content: List<ContentPart>
)

@Serializable
private data class ContentPart(
    val type: String,
    val text: String? = null,
    @SerialName("image_url") val imageUrl: ImageUrlPart? = null
)

@Serializable
private data class ImageUrlPart(
    val url: String
)

@Serializable
private data class ChatResponse(
    val choices: List<Choice> = emptyList(),
    val usage: Usage? = null
)

@Serializable
private data class Choice(
    val message: ResponseMessage? = null
)

@Serializable
private data class ResponseMessage(
    val content: String? = null
)

@Serializable
private data class Usage(
    @SerialName("total_tokens") val totalTokens: Int = 0
)

@Serializable
private data class ModelsResponse(
    val data: List<ModelItem> = emptyList()
)

@Serializable
private data class ModelItem(
    val id: String = ""
)

data class RawVisionResult(
    val content: String,
    val totalTokens: Int,
    val latencyMs: Long,
    val modelUsed: String
)

/**
 * OpenAI 协议兼容的轻量视觉客户端：
 * 默认直连国内厂商（阿里云百炼 / 火山方舟 / 智谱），无任何自建后端依赖。
 */
class OpenAiVisionClient(
    private val config: ProviderConfig,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(minOf(10L, config.timeoutSeconds), TimeUnit.SECONDS)
        .readTimeout(config.timeoutSeconds, TimeUnit.SECONDS)
        .writeTimeout(config.timeoutSeconds, TimeUnit.SECONDS)
        .build()
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun listVisionModels(): List<String> {
        require(config.apiKey.isNotBlank()) { "请先填写 API Key" }
        require(config.baseUrl.isNotBlank()) { "Base URL 不能为空" }

        val endpoint = config.baseUrl.trimEnd('/') + "/models"
        val request = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer ${config.apiKey}")
            .get()
            .build()

        httpClient.newCall(request).execute().use { response ->
            val responseBody = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("拉取模型列表失败 (HTTP ${response.code}): ${responseBody.take(200)}")
            }
            val parsed = json.decodeFromString<ModelsResponse>(responseBody)
            val excludedKeywords = listOf(
                "realtime", "audio", "tts", "asr", "embedding", "rerank", "video", "live", "captioner"
            )
            val eligibleIds = parsed.data
                .map { it.id.trim() }
                .filter { id ->
                    id.isNotBlank() && excludedKeywords.none { kw -> kw in id.lowercase() }
                }
                .distinct()

            val pureVl = eligibleIds.filter { id ->
                val lower = id.lowercase()
                ("vl" in lower || "vision" in lower || "4v" in lower) && "ocr" !in lower
            }
            val nonRealtimeOmni = eligibleIds.filter { id ->
                val lower = id.lowercase()
                "omni" in lower && "ocr" !in lower && id !in pureVl
            }
            val ocrOrQvq = eligibleIds.filter { id ->
                val lower = id.lowercase()
                ("ocr" in lower || "qvq" in lower) && id !in pureVl && id !in nonRealtimeOmni
            }
            val ranked = (pureVl + nonRealtimeOmni + ocrOrQvq).ifEmpty { eligibleIds }
            return ranked.take(12)
        }
    }

    fun requestAdvice(
        systemPrompt: String,
        userPrompt: String,
        jpegBytes: ByteArray
    ): RawVisionResult {
        require(config.apiKey.isNotBlank()) { "API Key 不能为空，请先在设置中配置密钥" }
        require(config.baseUrl.isNotBlank()) { "Base URL 不能为空" }

        return try {
            executeRequest(config.model, systemPrompt, userPrompt, jpegBytes)
        } catch (err: IOException) {
            val msg = err.message.orEmpty()
            if ("HTTP 404" in msg) {
                val liveModel = runCatching { listVisionModels() }
                    .getOrNull()
                    ?.firstOrNull { it != config.model }
                if (liveModel != null) {
                    return executeRequest(liveModel, systemPrompt, userPrompt, jpegBytes)
                }
            }
            throw err
        }
    }

    private fun executeRequest(
        model: String,
        systemPrompt: String,
        userPrompt: String,
        jpegBytes: ByteArray
    ): RawVisionResult {
        val base64Image = Base64.getEncoder().encodeToString(jpegBytes)
        val dataUrl = "data:image/jpeg;base64,$base64Image"

        val combinedPrompt = buildString {
            if (systemPrompt.isNotBlank()) {
                append(systemPrompt.trim())
                append("\n\n")
            }
            append(userPrompt)
        }

        val shouldDisableThinking = "dashscope" in config.baseUrl.lowercase() &&
            ("qwen3" in model.lowercase() || "omni" in model.lowercase())
        return try {
            sendChatCompletion(model, combinedPrompt, dataUrl, enableThinking = if (shouldDisableThinking) false else null)
        } catch (err: IOException) {
            // 若模型不支持 enable_thinking 参数（返回 400），自动回退不带该字段重试一次
            if (shouldDisableThinking && "HTTP 400" in err.message.orEmpty()) {
                sendChatCompletion(model, combinedPrompt, dataUrl, enableThinking = null)
            } else {
                throw err
            }
        }
    }

    private fun sendChatCompletion(
        model: String,
        combinedPrompt: String,
        dataUrl: String,
        enableThinking: Boolean?
    ): RawVisionResult {
        val payload = ChatRequest(
            model = model,
            messages = listOf(
                ChatMessage(
                    role = "user",
                    content = listOf(
                        ContentPart(type = "text", text = combinedPrompt),
                        ContentPart(type = "image_url", imageUrl = ImageUrlPart(url = dataUrl))
                    )
                )
            ),
            enableThinking = enableThinking
        )

        val endpoint = config.baseUrl.trimEnd('/') + "/chat/completions"
        val bodyJson = json.encodeToString(payload)
        val request = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer ${config.apiKey}")
            .header("Content-Type", "application/json")
            .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        val startNs = System.nanoTime()
        httpClient.newCall(request).execute().use { response ->
            val latencyMs = (System.nanoTime() - startNs) / 1_000_000L
            val responseBody = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("视觉模型接口请求失败 (HTTP ${response.code}): ${responseBody.take(300)}")
            }
            val parsed = json.decodeFromString<ChatResponse>(responseBody)
            val content = parsed.choices.firstOrNull()?.message?.content
                ?: throw IOException("模型返回为空: ${responseBody.take(200)}")
            return RawVisionResult(
                content = content,
                totalTokens = parsed.usage?.totalTokens ?: 0,
                latencyMs = latencyMs,
                modelUsed = model
            )
        }
    }
}
