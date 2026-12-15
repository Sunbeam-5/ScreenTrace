package com.screentrace.app.data.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

data class AiRequestConfig(
    val baseUrl: String,
    val model: String,
    val apiKey: String
)

sealed interface AiResult<out T> {
    data class Ok<T>(val value: T) : AiResult<T>
    data class Error(val message: String) : AiResult<Nothing>
}

interface AiProvider {
    suspend fun testConnection(config: AiRequestConfig): AiResult<String>
    suspend fun summarize(config: AiRequestConfig, prompt: AiPromptPayload): AiResult<String>
}

/**
 * 批 14b（§5.11）：OpenAI 兼容接口适配器（`/chat/completions`）。
 *
 * - 超时 30 秒，关闭自动重试与 HTTP 重定向（避免 `Authorization` 头在重定向中泄露）；
 * - 默认强制校验 `https://`，阻断明文 `http://`；
 * - 使用 `kotlinx.serialization.json` DOM 构造/解析，免 `@Serializable` 反射/混淆配置；
 * - 任何错误均剔除 API Key 后转换为用户可读提示。
 */
class OpenAiCompatibleAiProvider internal constructor(
    private val client: OkHttpClient,
    private val allowInsecureForTest: Boolean
) : AiProvider {

    constructor() : this(client = defaultClient(), allowInsecureForTest = false)

    override suspend fun testConnection(config: AiRequestConfig): AiResult<String> {
        val messages = buildJsonArray {
            addJsonObject {
                put("role", "user")
                put("content", "Reply with OK.")
            }
        }
        return executeChatCompletion(config = config, messages = messages, isConnectionTest = true)
    }

    override suspend fun summarize(config: AiRequestConfig, prompt: AiPromptPayload): AiResult<String> {
        val messages = buildJsonArray {
            addJsonObject {
                put("role", "system")
                put("content", prompt.systemPrompt)
            }
            addJsonObject {
                put("role", "user")
                put("content", prompt.userPrompt)
            }
        }
        return executeChatCompletion(config = config, messages = messages, isConnectionTest = false)
    }

    private suspend fun executeChatCompletion(
        config: AiRequestConfig,
        messages: JsonArray,
        isConnectionTest: Boolean
    ): AiResult<String> {
        val trimmedUrl = config.baseUrl.trim()
        val trimmedModel = config.model.trim()
        val trimmedKey = config.apiKey.trim()

        if (trimmedUrl.isEmpty()) return AiResult.Error("请填写接口地址（Base URL）")
        if (trimmedModel.isEmpty()) return AiResult.Error("请填写模型名称")
        if (trimmedKey.isEmpty()) return AiResult.Error("请填写 API Key")

        if (!allowInsecureForTest) {
            val assessment = assessAiEndpointSecurity(trimmedUrl)
            if (assessment.security != AiTransportSecurity.HTTPS) {
                return AiResult.Error(assessment.warningMessage ?: "接口地址仅支持 https://")
            }
        }

        val targetUrl = resolveChatCompletionsUrl(trimmedUrl)
            ?: return AiResult.Error("接口地址格式无效，请检查后重试")

        val payloadJson = buildJsonObject {
            put("model", trimmedModel)
            put("messages", messages)
        }.toString()

        val request = Request.Builder()
            .url(targetUrl)
            .header("Authorization", "Bearer $trimmedKey")
            .header("Content-Type", "application/json")
            .post(payloadJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return withContext(Dispatchers.IO) {
            try {
                client.newCall(request).execute().use { response ->
                    val code = response.code
                    if (code in 300..399) {
                        return@withContext AiResult.Error(
                            "接口发生重定向，出于安全原因已拦截，请填写最终的 HTTPS 接口地址"
                        )
                    }
                    val rawBody = readBoundedBody(response.body)
                        ?: return@withContext AiResult.Error(
                            "接口返回内容过大（超过 1 MB），请检查是否为 OpenAI 兼容接口"
                        )
                    if (!response.isSuccessful) {
                        return@withContext AiResult.Error(mapHttpError(code))
                    }
                    parseSuccessBody(rawBody, trimmedKey, isConnectionTest)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                AiResult.Error(mapNetworkError(t, trimmedKey))
            }
        }
    }

    private fun parseSuccessBody(
        rawBody: String,
        apiKey: String,
        isConnectionTest: Boolean
    ): AiResult<String> {
        val root = runCatching { Json.parseToJsonElement(rawBody).jsonObject }.getOrNull()
            ?: return AiResult.Error("接口返回内容不是有效 JSON，请检查接口地址是否兼容 OpenAI 格式")

        val choices = root["choices"] as? JsonArray
            ?: return AiResult.Error("接口返回格式不符合 OpenAI 兼容规范（缺少 choices）")
        if (choices.isEmpty()) {
            return AiResult.Error("模型未返回候选结果，请稍后重试")
        }
        if (isConnectionTest) {
            return AiResult.Ok("连接成功")
        }

        val message = runCatching { choices[0].jsonObject["message"]?.jsonObject }.getOrNull()
            ?: return AiResult.Error("接口返回格式不符合 OpenAI 兼容规范（缺少 message）")

        val rawContent = extractContentText(message)
        val rawReasoning = extractReasoningText(message)
        val sanitized = AiResponseSanitizer.sanitize(rawContent, rawReasoning)

        return when {
            sanitized.text.isNotEmpty() -> AiResult.Ok(sanitized.text)
            sanitized.reasoningOnlyFallback -> AiResult.Error(AiResponseSanitizer.REASONING_ONLY_MESSAGE)
            else -> AiResult.Error(scrubSecret("模型未返回有效正文内容，请稍后重试", apiKey))
        }
    }

    private fun extractContentText(message: JsonObject): String? {
        val element = message["content"] ?: return null
        return when (element) {
            is JsonPrimitive -> element.contentOrNull
            is JsonArray -> element.mapNotNull { part ->
                val obj = part as? JsonObject ?: return@mapNotNull null
                (obj["text"] as? JsonPrimitive)?.contentOrNull
                    ?: ((obj["text"] as? JsonObject)?.get("value") as? JsonPrimitive)?.contentOrNull
                    ?: (obj["content"] as? JsonPrimitive)?.contentOrNull
            }.joinToString(separator = "")
            else -> null
        }
    }

    private fun extractReasoningText(message: JsonObject): String? {
        val primary = (message["reasoning_content"] as? JsonPrimitive)?.contentOrNull
        if (!primary.isNullOrBlank()) return primary
        return (message["reasoning"] as? JsonPrimitive)?.contentOrNull
    }

    private fun mapHttpError(code: Int): String = when (code) {
        401 -> "API Key 无效或已过期（401），请检查密钥配置"
        403 -> "无权访问该接口或模型（403），请检查账户权限"
        404 -> "接口地址或模型不存在（404），请确认地址与模型名称"
        429 -> "请求过于频繁或额度不足（429），请稍后重试"
        in 500..599 -> "服务端暂时不可用（HTTP $code），请稍后重试"
        else -> "请求失败（HTTP $code），请检查配置后重试"
    }

    private fun mapNetworkError(t: Throwable, apiKey: String): String = when (t) {
        is UnknownHostException,
        is ConnectException,
        is NoRouteToHostException -> "网络不可用，请检查网络连接或关闭飞行模式后重试"
        is SocketTimeoutException -> "请求超时（30 秒），请检查网络或稍后重试"
        is SSLException -> "HTTPS 安全连接校验失败，请检查接口证书与地址"
        else -> {
            val detail = scrubSecret(t.message.orEmpty(), apiKey).trim()
            if (detail.isEmpty()) "网络请求异常，请稍后重试" else "网络请求异常：$detail"
        }
    }

    private fun scrubSecret(message: String, secret: String): String {
        if (secret.isBlank() || message.isBlank()) return message
        return message.replace(secret, "***")
    }

    private fun readBoundedBody(body: okhttp3.ResponseBody?): String? {
        if (body == null) return ""
        val source = body.source()
        if (source.request(MAX_RESPONSE_BYTES + 1)) {
            return null
        }
        return source.readUtf8()
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val TIMEOUT_SECONDS = 30L
        internal const val MAX_RESPONSE_BYTES = 1_048_576L

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}
