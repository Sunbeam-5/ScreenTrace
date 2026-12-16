package com.screentrace.app.data.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSource
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

data class AiRequestConfig(
    val baseUrl: String,
    val model: String,
    val apiKey: String,
    val protocol: AiApiProtocol = AiApiProtocol.OPENAI_COMPATIBLE
)

data class AiStreamDelta(
    val contentChunk: String = "",
    val reasoningChunk: String = ""
)

data class AiSummaryOutcome(
    val content: String,
    val reasoning: String? = null
)

enum class AiChatRole { USER, ASSISTANT }

data class AiChatMessage(
    val role: AiChatRole,
    val content: String
)

sealed interface AiResult<out T> {
    data class Ok<T>(val value: T) : AiResult<T>
    data class Error(val message: String) : AiResult<Nothing>
}

interface AiProvider {
    suspend fun testConnection(config: AiRequestConfig): AiResult<String>
    suspend fun summarize(config: AiRequestConfig, prompt: AiPromptPayload): AiResult<String>

    suspend fun fetchModels(config: AiRequestConfig): AiResult<List<String>> =
        AiResult.Error("当前服务商不支持拉取模型列表")

    suspend fun summarizeStream(
        config: AiRequestConfig,
        prompt: AiPromptPayload,
        onDelta: suspend (AiStreamDelta) -> Unit
    ): AiResult<AiSummaryOutcome> = when (val result = summarize(config, prompt)) {
        is AiResult.Ok -> AiResult.Ok(AiSummaryOutcome(content = result.value))
        is AiResult.Error -> result
    }

    suspend fun chatStream(
        config: AiRequestConfig,
        systemPrompt: String,
        messages: List<AiChatMessage>,
        onDelta: suspend (AiStreamDelta) -> Unit
    ): AiResult<AiSummaryOutcome> {
        val lastUser = messages.lastOrNull { it.role == AiChatRole.USER && it.content.isNotBlank() }?.content
            ?: messages.lastOrNull { it.content.isNotBlank() }?.content
            ?: ""
        return summarizeStream(
            config = config,
            prompt = AiPromptPayload(
                systemPrompt = systemPrompt,
                userPrompt = lastUser,
                clipboardText = lastUser
            ),
            onDelta = onDelta
        )
    }
}

/**
 * 批 14b / AI 2.0（§5.11）：多协议大模型适配器（OpenAI 兼容 / Google Gemini 原生 / Anthropic 原生）。
 *
 * - 支持 SSE 流式输出（含流式客户端 60s 读超时与 180s 总超时，协程取消立即 abort socket）；
 * - 支持一键拉取服务商 `/models` 模型列表；
 * - 默认强制校验 `https://`，阻断明文 `http://` 与 3xx 重定向；Gemini Key 走 `x-goog-api-key` 请求头，绝不拼入 URL；
 * - 使用 `kotlinx.serialization.json` DOM 构造/解析，零 `@Serializable` 反射/混淆负担；
 * - 所有错误信息经 [scrubSecret] 脱敏后返回用户可读提示。
 */
class OpenAiCompatibleAiProvider internal constructor(
    private val client: OkHttpClient,
    private val streamingClient: OkHttpClient,
    private val allowInsecureForTest: Boolean
) : AiProvider {

    internal constructor(client: OkHttpClient, allowInsecureForTest: Boolean) : this(
        client = client,
        streamingClient = client,
        allowInsecureForTest = allowInsecureForTest
    )

    constructor() : this(
        client = defaultClient(),
        streamingClient = defaultStreamingClient(),
        allowInsecureForTest = false
    )

    override suspend fun testConnection(config: AiRequestConfig): AiResult<String> {
        val validation = validateConfig(config, requireModel = true)
        if (validation != null) return validation

        val trimmedUrl = config.baseUrl.trim()
        val trimmedModel = config.model.trim()
        val trimmedKey = config.apiKey.trim()

        val request = runCatching {
            when (config.protocol) {
                AiApiProtocol.OPENAI_COMPATIBLE -> {
                    val targetUrl = resolveChatCompletionsUrl(trimmedUrl)
                        ?: return AiResult.Error("接口地址格式无效，请检查后重试")
                    val body = buildJsonObject {
                        put("model", trimmedModel)
                        put(
                            "messages",
                            buildJsonArray {
                                addJsonObject {
                                    put("role", "user")
                                    put("content", "Reply with OK.")
                                }
                            }
                        )
                    }.toString()
                    buildAuthorizedPost(targetUrl, config.protocol, trimmedKey, body)
                }
                AiApiProtocol.GEMINI_NATIVE -> {
                    val targetUrl = resolveGeminiGenerateUrl(trimmedUrl, trimmedModel, stream = false)
                        ?: return AiResult.Error("接口地址或模型名称无效，请检查后重试")
                    val body = buildJsonObject {
                        put(
                            "contents",
                            buildJsonArray {
                                addJsonObject {
                                    put("role", "user")
                                    put("parts", buildJsonArray { addJsonObject { put("text", "Reply with OK.") } })
                                }
                            }
                        )
                    }.toString()
                    buildAuthorizedPost(targetUrl, config.protocol, trimmedKey, body)
                }
                AiApiProtocol.ANTHROPIC_NATIVE -> {
                    val targetUrl = resolveAnthropicMessagesUrl(trimmedUrl)
                        ?: return AiResult.Error("接口地址格式无效，请检查后重试")
                    val body = buildJsonObject {
                        put("model", trimmedModel)
                        put("max_tokens", 16)
                        put(
                            "messages",
                            buildJsonArray {
                                addJsonObject {
                                    put("role", "user")
                                    put("content", "Reply with OK.")
                                }
                            }
                        )
                    }.toString()
                    buildAuthorizedPost(targetUrl, config.protocol, trimmedKey, body)
                }
            }
        }.getOrElse { t ->
            return AiResult.Error(mapRequestBuildError(t, trimmedKey))
        }

        return executeBlocking(request, trimmedKey) { rawBody ->
            parseNonStreamingResponse(
                protocol = config.protocol,
                rawBody = rawBody,
                apiKey = trimmedKey,
                isConnectionTest = true
            ).let { res ->
                when (res) {
                    is AiResult.Ok -> AiResult.Ok("连接成功")
                    is AiResult.Error -> res
                }
            }
        }
    }

    override suspend fun fetchModels(config: AiRequestConfig): AiResult<List<String>> {
        val validation = validateConfig(config, requireModel = false)
        if (validation != null) return validation

        val trimmedUrl = config.baseUrl.trim()
        val trimmedKey = config.apiKey.trim()
        val targetUrl = resolveModelsUrl(trimmedUrl, config.protocol)
            ?: return AiResult.Error("接口地址格式无效，请检查后重试")

        val request = runCatching {
            val reqBuilder = Request.Builder().url(targetUrl).get()
            applyAuthHeaders(reqBuilder, config.protocol, trimmedKey)
            reqBuilder.build()
        }.getOrElse { t ->
            return AiResult.Error(mapRequestBuildError(t, trimmedKey))
        }

        return executeBlocking(request, trimmedKey) { rawBody ->
            parseModelsList(config.protocol, rawBody)
        }
    }

    override suspend fun summarize(config: AiRequestConfig, prompt: AiPromptPayload): AiResult<String> {
        val validation = validateConfig(config, requireModel = true)
        if (validation != null) return validation

        val trimmedUrl = config.baseUrl.trim()
        val trimmedModel = config.model.trim()
        val trimmedKey = config.apiKey.trim()
        val request = runCatching {
            buildGenerateRequest(
                protocol = config.protocol,
                baseUrl = trimmedUrl,
                model = trimmedModel,
                apiKey = trimmedKey,
                prompt = prompt,
                stream = false
            )
        }.getOrElse { t ->
            return AiResult.Error(mapRequestBuildError(t, trimmedKey))
        } ?: return AiResult.Error("接口地址或模型名称无效，请检查后重试")

        return executeBlocking(request, trimmedKey) { rawBody ->
            when (val res = parseNonStreamingResponse(config.protocol, rawBody, trimmedKey, isConnectionTest = false)) {
                is AiResult.Ok -> AiResult.Ok(res.value.content)
                is AiResult.Error -> res
            }
        }
    }

    override suspend fun summarizeStream(
        config: AiRequestConfig,
        prompt: AiPromptPayload,
        onDelta: suspend (AiStreamDelta) -> Unit
    ): AiResult<AiSummaryOutcome> {
        val validation = validateConfig(config, requireModel = true)
        if (validation != null) return validation

        val trimmedUrl = config.baseUrl.trim()
        val trimmedModel = config.model.trim()
        val trimmedKey = config.apiKey.trim()
        val request = runCatching {
            buildGenerateRequest(
                protocol = config.protocol,
                baseUrl = trimmedUrl,
                model = trimmedModel,
                apiKey = trimmedKey,
                prompt = prompt,
                stream = true
            )
        }.getOrElse { t ->
            return AiResult.Error(mapRequestBuildError(t, trimmedKey))
        } ?: return AiResult.Error("接口地址或模型名称无效，请检查后重试")

        return executeStreamingRequest(
            protocol = config.protocol,
            request = request,
            trimmedKey = trimmedKey,
            onDelta = onDelta
        )
    }

    override suspend fun chatStream(
        config: AiRequestConfig,
        systemPrompt: String,
        messages: List<AiChatMessage>,
        onDelta: suspend (AiStreamDelta) -> Unit
    ): AiResult<AiSummaryOutcome> {
        val validation = validateConfig(config, requireModel = true)
        if (validation != null) return validation
        val cleanMessages = messages.mapNotNull { msg ->
            val trimmed = msg.content.trim()
            if (trimmed.isEmpty()) null else AiChatMessage(msg.role, trimmed)
        }
        if (cleanMessages.isEmpty()) {
            return AiResult.Error("请输入要咨询的问题")
        }

        val trimmedUrl = config.baseUrl.trim()
        val trimmedModel = config.model.trim()
        val trimmedKey = config.apiKey.trim()
        val request = runCatching {
            buildChatRequest(
                protocol = config.protocol,
                baseUrl = trimmedUrl,
                model = trimmedModel,
                apiKey = trimmedKey,
                systemPrompt = systemPrompt.trim(),
                messages = cleanMessages,
                stream = true
            )
        }.getOrElse { t ->
            return AiResult.Error(mapRequestBuildError(t, trimmedKey))
        } ?: return AiResult.Error("接口地址或模型名称无效，请检查后重试")

        return executeStreamingRequest(
            protocol = config.protocol,
            request = request,
            trimmedKey = trimmedKey,
            onDelta = onDelta
        )
    }

    private suspend fun executeStreamingRequest(
        protocol: AiApiProtocol,
        request: Request,
        trimmedKey: String,
        onDelta: suspend (AiStreamDelta) -> Unit
    ): AiResult<AiSummaryOutcome> {
        return withContext(Dispatchers.IO) {
            val call = streamingClient.newCall(request)
            val completionHandle = currentCoroutineContext()[Job]?.invokeOnCompletion {
                call.cancel()
            }
            try {
                call.execute().use { response ->
                    val code = response.code
                    if (code in 300..399) {
                        return@withContext AiResult.Error(
                            "接口发生重定向，出于安全原因已拦截，请填写最终的 HTTPS 接口地址"
                        )
                    }
                    if (!response.isSuccessful) {
                        // Drain up to a tiny bound to avoid leaking, still map clean HTTP error
                        runCatching { readBoundedBody(response.body, MAX_ERROR_BYTES) }
                        return@withContext AiResult.Error(mapHttpError(code))
                    }

                    val body = response.body
                        ?: return@withContext AiResult.Error("模型未返回有效正文内容，请稍后重试")
                    val contentType = response.header("Content-Type").orEmpty().lowercase()
                    val source = body.source()

                    // Peek first few bytes: if server ignored stream=true and returned JSON directly, use JSON parser
                    if (!contentType.contains("text/event-stream") && isLikelyPlainJson(source)) {
                        val rawBody = readBoundedSource(source, MAX_RESPONSE_BYTES)
                            ?: return@withContext AiResult.Error(
                                "接口返回内容过大（超过 1 MB），请检查接口配置"
                            )
                        val parsed = parseNonStreamingResponse(
                            protocol = protocol,
                            rawBody = rawBody,
                            apiKey = trimmedKey,
                            isConnectionTest = false
                        )
                        if (parsed is AiResult.Ok) {
                            onDelta(
                                AiStreamDelta(
                                    contentChunk = parsed.value.content,
                                    reasoningChunk = parsed.value.reasoning.orEmpty()
                                )
                            )
                        }
                        return@withContext parsed
                    }

                    readSseStream(
                        protocol = protocol,
                        source = source,
                        apiKey = trimmedKey,
                        onDelta = onDelta
                    )
                }
            } catch (ce: CancellationException) {
                call.cancel()
                throw ce
            } catch (t: Throwable) {
                AiResult.Error(mapNetworkError(t, trimmedKey))
            } finally {
                completionHandle?.dispose()
            }
        }
    }

    private fun validateConfig(config: AiRequestConfig, requireModel: Boolean): AiResult.Error? {
        val trimmedUrl = config.baseUrl.trim()
        val trimmedModel = config.model.trim()
        val trimmedKey = config.apiKey.trim()

        if (trimmedUrl.isEmpty()) return AiResult.Error("请填写接口地址（Base URL）")
        if (requireModel && trimmedModel.isEmpty()) return AiResult.Error("请填写模型名称")
        if (trimmedKey.isEmpty()) return AiResult.Error("请填写 API Key")
        if (!trimmedKey.all { it in '\u0021'..'\u007E' }) {
            return AiResult.Error("API Key 包含非法字符或空白，请重新粘贴")
        }

        if (!allowInsecureForTest) {
            val assessment = assessAiEndpointSecurity(trimmedUrl)
            if (assessment.security != AiTransportSecurity.HTTPS) {
                return AiResult.Error(assessment.warningMessage ?: "接口地址仅支持 https://")
            }
        }
        return null
    }

    private fun buildGenerateRequest(
        protocol: AiApiProtocol,
        baseUrl: String,
        model: String,
        apiKey: String,
        prompt: AiPromptPayload,
        stream: Boolean
    ): Request? = buildChatRequest(
        protocol = protocol,
        baseUrl = baseUrl,
        model = model,
        apiKey = apiKey,
        systemPrompt = prompt.systemPrompt,
        messages = listOf(AiChatMessage(AiChatRole.USER, prompt.userPrompt)),
        stream = stream
    )

    private fun buildChatRequest(
        protocol: AiApiProtocol,
        baseUrl: String,
        model: String,
        apiKey: String,
        systemPrompt: String,
        messages: List<AiChatMessage>,
        stream: Boolean
    ): Request? {
        return when (protocol) {
            AiApiProtocol.OPENAI_COMPATIBLE -> {
                val targetUrl = resolveChatCompletionsUrl(baseUrl) ?: return null
                val body = buildJsonObject {
                    put("model", model)
                    if (stream) put("stream", true)
                    put(
                        "messages",
                        buildJsonArray {
                            if (systemPrompt.isNotBlank()) {
                                addJsonObject {
                                    put("role", "system")
                                    put("content", systemPrompt)
                                }
                            }
                            messages.forEach { msg ->
                                addJsonObject {
                                    put(
                                        "role",
                                        if (msg.role == AiChatRole.USER) "user" else "assistant"
                                    )
                                    put("content", msg.content)
                                }
                            }
                        }
                    )
                }.toString()
                buildAuthorizedPost(targetUrl, protocol, apiKey, body, acceptSse = stream)
            }
            AiApiProtocol.GEMINI_NATIVE -> {
                val targetUrl = resolveGeminiGenerateUrl(baseUrl, model, stream = stream) ?: return null
                val normalized = normalizeAlternatingMessages(messages)
                if (normalized.isEmpty()) return null
                val body = buildJsonObject {
                    if (systemPrompt.isNotBlank()) {
                        put(
                            "systemInstruction",
                            buildJsonObject {
                                put("parts", buildJsonArray { addJsonObject { put("text", systemPrompt) } })
                            }
                        )
                    }
                    put(
                        "contents",
                        buildJsonArray {
                            normalized.forEach { msg ->
                                addJsonObject {
                                    put(
                                        "role",
                                        if (msg.role == AiChatRole.USER) "user" else "model"
                                    )
                                    put("parts", buildJsonArray { addJsonObject { put("text", msg.content) } })
                                }
                            }
                        }
                    )
                }.toString()
                buildAuthorizedPost(targetUrl, protocol, apiKey, body, acceptSse = stream)
            }
            AiApiProtocol.ANTHROPIC_NATIVE -> {
                val targetUrl = resolveAnthropicMessagesUrl(baseUrl) ?: return null
                val normalized = normalizeAlternatingMessages(messages)
                if (normalized.isEmpty()) return null
                val body = buildJsonObject {
                    put("model", model)
                    put("max_tokens", ANTHROPIC_MAX_TOKENS)
                    if (stream) put("stream", true)
                    if (systemPrompt.isNotBlank()) {
                        put("system", systemPrompt)
                    }
                    put(
                        "messages",
                        buildJsonArray {
                            normalized.forEach { msg ->
                                addJsonObject {
                                    put(
                                        "role",
                                        if (msg.role == AiChatRole.USER) "user" else "assistant"
                                    )
                                    put("content", msg.content)
                                }
                            }
                        }
                    )
                }.toString()
                buildAuthorizedPost(targetUrl, protocol, apiKey, body, acceptSse = stream)
            }
        }
    }

    private fun normalizeAlternatingMessages(raw: List<AiChatMessage>): List<AiChatMessage> {
        val merged = mutableListOf<AiChatMessage>()
        raw.forEach { msg ->
            val trimmed = msg.content.trim()
            if (trimmed.isEmpty()) return@forEach
            val prev = merged.lastOrNull()
            if (prev == null) {
                if (msg.role == AiChatRole.USER) {
                    merged += AiChatMessage(AiChatRole.USER, trimmed)
                }
            } else if (prev.role == msg.role) {
                merged[merged.lastIndex] = prev.copy(content = "${prev.content}\n\n$trimmed")
            } else {
                merged += AiChatMessage(msg.role, trimmed)
            }
        }
        return merged
    }

    private fun buildAuthorizedPost(
        url: String,
        protocol: AiApiProtocol,
        apiKey: String,
        jsonBody: String,
        acceptSse: Boolean = false
    ): Request {
        val builder = Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
            .post(jsonBody.toRequestBody(JSON_MEDIA_TYPE))
        if (acceptSse) {
            builder.header("Accept", "text/event-stream")
        }
        applyAuthHeaders(builder, protocol, apiKey)
        return builder.build()
    }

    private fun applyAuthHeaders(
        builder: Request.Builder,
        protocol: AiApiProtocol,
        apiKey: String
    ) {
        when (protocol) {
            AiApiProtocol.OPENAI_COMPATIBLE -> builder.header("Authorization", "Bearer $apiKey")
            AiApiProtocol.GEMINI_NATIVE -> builder.header("x-goog-api-key", apiKey)
            AiApiProtocol.ANTHROPIC_NATIVE -> {
                builder.header("x-api-key", apiKey)
                builder.header("anthropic-version", ANTHROPIC_VERSION)
            }
        }
    }

    private suspend fun <T> executeBlocking(
        request: Request,
        apiKey: String,
        parser: (String) -> AiResult<T>
    ): AiResult<T> = withContext(Dispatchers.IO) {
        val call: Call = client.newCall(request)
        val completionHandle = currentCoroutineContext()[Job]?.invokeOnCompletion {
            call.cancel()
        }
        try {
            call.execute().use { response ->
                val code = response.code
                if (code in 300..399) {
                    return@withContext AiResult.Error(
                        "接口发生重定向，出于安全原因已拦截，请填写最终的 HTTPS 接口地址"
                    )
                }
                val rawBody = readBoundedBody(response.body, MAX_RESPONSE_BYTES)
                    ?: return@withContext AiResult.Error(
                        "接口返回内容过大（超过 1 MB），请检查是否为兼容接口"
                    )
                if (!response.isSuccessful) {
                    return@withContext AiResult.Error(mapHttpError(code))
                }
                parser(rawBody)
            }
        } catch (ce: CancellationException) {
            call.cancel()
            throw ce
        } catch (t: Throwable) {
            AiResult.Error(mapNetworkError(t, apiKey))
        } finally {
            completionHandle?.dispose()
        }
    }

    private fun parseModelsList(protocol: AiApiProtocol, rawBody: String): AiResult<List<String>> {
        val root = runCatching { Json.parseToJsonElement(rawBody).jsonObject }.getOrNull()
            ?: return AiResult.Error("模型列表返回格式无效，请检查接口地址")
        val ids: List<String> = when (protocol) {
            AiApiProtocol.OPENAI_COMPATIBLE, AiApiProtocol.ANTHROPIC_NATIVE -> {
                val data = root["data"] as? JsonArray
                    ?: return AiResult.Error("服务端未返回模型列表（缺少 data）")
                data.mapNotNull { elem ->
                    val obj = elem as? JsonObject ?: return@mapNotNull null
                    (obj["id"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                }
            }
            AiApiProtocol.GEMINI_NATIVE -> {
                val models = root["models"] as? JsonArray
                    ?: return AiResult.Error("Gemini 未返回模型列表（缺少 models）")
                models.mapNotNull { elem ->
                    val obj = elem as? JsonObject ?: return@mapNotNull null
                    val methods = (obj["supportedGenerationMethods"] as? JsonArray)
                        ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    if (methods != null && methods.none { it.equals("generateContent", ignoreCase = true) }) {
                        return@mapNotNull null
                    }
                    (obj["name"] as? JsonPrimitive)?.contentOrNull
                        ?.trim()
                        ?.removePrefix("models/")
                        ?.takeIf { it.isNotEmpty() }
                }
            }
        }
        val clean = ids.distinct().sorted()
        return if (clean.isEmpty()) {
            AiResult.Error("接口未返回可用模型")
        } else {
            AiResult.Ok(clean)
        }
    }

    private sealed interface BoundedLine {
        data class Text(val value: String) : BoundedLine
        data object Eof : BoundedLine
        data object Overflow : BoundedLine
    }

    private fun readBoundedUtf8Line(source: BufferedSource, maxBytes: Long): BoundedLine {
        if (maxBytes <= 0L) {
            return if (source.exhausted()) BoundedLine.Eof else BoundedLine.Overflow
        }
        val newlineIdx = source.indexOf('\n'.code.toByte(), 0L, maxBytes)
        if (newlineIdx >= 0L) {
            val line = source.readByteString(newlineIdx).utf8().trimEnd('\r')
            source.skip(1L)
            return BoundedLine.Text(line)
        }
        if (source.request(maxBytes + 1L)) {
            return BoundedLine.Overflow
        }
        val tail = source.readUtf8().trimEnd('\r')
        return if (tail.isEmpty()) BoundedLine.Eof else BoundedLine.Text(tail)
    }

    private suspend fun readSseStream(
        protocol: AiApiProtocol,
        source: BufferedSource,
        apiKey: String,
        onDelta: suspend (AiStreamDelta) -> Unit
    ): AiResult<AiSummaryOutcome> {
        val accumulator = AiStreamAccumulator()
        var totalBytes = 0L
        val eventData = StringBuilder()

        suspend fun flushEvent(): AiResult.Error? {
            if (eventData.isEmpty()) return null
            val payload = eventData.toString().trim()
            eventData.setLength(0)
            if (payload.isEmpty() || payload == "[DONE]") return null

            val root = runCatching { Json.parseToJsonElement(payload).jsonObject }.getOrNull()
                ?: return null
            val errObj = root["error"] as? JsonObject
            if (errObj != null) {
                val errMsg = (errObj["message"] as? JsonPrimitive)?.contentOrNull?.trim()
                val safeMsg = scrubSecret(errMsg ?: "流式请求出错，请稍后重试", apiKey)
                return AiResult.Error(safeMsg)
            }

            val delta = extractStreamDelta(protocol, root)
            if (delta != null && (delta.contentChunk.isNotEmpty() || delta.reasoningChunk.isNotEmpty())) {
                accumulator.append(delta.contentChunk, delta.reasoningChunk)
                onDelta(delta)
            }
            return null
        }

        while (true) {
            val remaining = MAX_STREAM_BYTES - totalBytes
            when (val bounded = readBoundedUtf8Line(source, remaining)) {
                BoundedLine.Overflow -> {
                    return AiResult.Error("流式返回内容过长（超过 2 MB），已安全中止")
                }
                BoundedLine.Eof -> break
                is BoundedLine.Text -> {
                    val line = bounded.value
                    totalBytes += line.toByteArray(Charsets.UTF_8).size + 1L
                    if (totalBytes > MAX_STREAM_BYTES) {
                        return AiResult.Error("流式返回内容过长（超过 2 MB），已安全中止")
                    }
                    if (line.isEmpty()) {
                        val err = flushEvent()
                        if (err != null) return err
                    } else if (line.startsWith("data:")) {
                        val chunk = line.removePrefix("data:").trimStart()
                        if (chunk == "[DONE]") {
                            eventData.setLength(0)
                            break
                        }
                        if (eventData.isNotEmpty()) eventData.append('\n')
                        eventData.append(chunk)
                    } else if (eventData.isEmpty() && line.trimStart().startsWith("{")) {
                        // Handle NDJSON / fallback single-line JSON chunks
                        eventData.append(line.trim())
                        val err = flushEvent()
                        if (err != null) return err
                    }
                }
            }
        }
        val tailErr = flushEvent()
        if (tailErr != null) return tailErr

        val sanitized = accumulator.finish()
        return when {
            sanitized.text.isNotEmpty() -> AiResult.Ok(
                AiSummaryOutcome(content = sanitized.text, reasoning = sanitized.reasoning)
            )
            sanitized.reasoningOnlyFallback -> AiResult.Error(AiResponseSanitizer.REASONING_ONLY_MESSAGE)
            else -> AiResult.Error(scrubSecret("模型未返回有效正文内容，请稍后重试", apiKey))
        }
    }

    private fun extractStreamDelta(protocol: AiApiProtocol, root: JsonObject): AiStreamDelta? {
        return when (protocol) {
        AiApiProtocol.OPENAI_COMPATIBLE -> {
            val choices = root["choices"] as? JsonArray ?: return null
            if (choices.isEmpty()) return null
            val first = choices[0] as? JsonObject ?: return null
            val deltaObj = (first["delta"] as? JsonObject) ?: (first["message"] as? JsonObject) ?: return null
            val content = extractContentText(deltaObj).orEmpty()
            val reasoning = extractReasoningText(deltaObj).orEmpty()
            AiStreamDelta(contentChunk = content, reasoningChunk = reasoning)
        }
        AiApiProtocol.GEMINI_NATIVE -> extractGeminiParts(root)
        AiApiProtocol.ANTHROPIC_NATIVE -> {
            val type = (root["type"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            if (type != "content_block_delta") return null
            val delta = root["delta"] as? JsonObject ?: return null
            val deltaType = (delta["type"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            when (deltaType) {
                "thinking_delta" -> AiStreamDelta(
                    reasoningChunk = (delta["thinking"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                )
                else -> AiStreamDelta(
                    contentChunk = (delta["text"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                )
            }
        }
        }
    }

    private fun parseNonStreamingResponse(
        protocol: AiApiProtocol,
        rawBody: String,
        apiKey: String,
        isConnectionTest: Boolean
    ): AiResult<AiSummaryOutcome> {
        val root = runCatching { Json.parseToJsonElement(rawBody).jsonObject }.getOrNull()
            ?: return AiResult.Error("接口返回内容不是有效 JSON，请检查接口地址是否匹配所选协议")

        var rawContent: String? = null
        var rawReasoning: String? = null

        when (protocol) {
            AiApiProtocol.OPENAI_COMPATIBLE -> {
                val choices = root["choices"] as? JsonArray
                    ?: return AiResult.Error("接口返回格式不符合 OpenAI 兼容规范（缺少 choices）")
                if (choices.isEmpty()) {
                    return AiResult.Error("模型未返回候选结果，请稍后重试")
                }
                if (isConnectionTest) {
                    return AiResult.Ok(AiSummaryOutcome("连接成功"))
                }
                val message = runCatching { choices[0].jsonObject["message"]?.jsonObject }.getOrNull()
                    ?: return AiResult.Error("接口返回格式不符合 OpenAI 兼容规范（缺少 message）")
                rawContent = extractContentText(message)
                rawReasoning = extractReasoningText(message)
            }
            AiApiProtocol.GEMINI_NATIVE -> {
                val candidates = root["candidates"] as? JsonArray
                    ?: return AiResult.Error("Gemini 返回格式异常（缺少 candidates）")
                if (candidates.isEmpty()) {
                    return AiResult.Error("Gemini 未返回候选结果，请稍后重试")
                }
                if (isConnectionTest) {
                    return AiResult.Ok(AiSummaryOutcome("连接成功"))
                }
                val delta = extractGeminiParts(root)
                rawContent = delta?.contentChunk
                rawReasoning = delta?.reasoningChunk
            }
            AiApiProtocol.ANTHROPIC_NATIVE -> {
                val blocks = root["content"] as? JsonArray
                    ?: return AiResult.Error("Claude 返回格式异常（缺少 content）")
                if (blocks.isEmpty()) {
                    return AiResult.Error("Claude 未返回候选结果，请稍后重试")
                }
                if (isConnectionTest) {
                    return AiResult.Ok(AiSummaryOutcome("连接成功"))
                }
                val contentSb = StringBuilder()
                val reasonSb = StringBuilder()
                blocks.forEach { elem ->
                    val obj = elem as? JsonObject ?: return@forEach
                    when ((obj["type"] as? JsonPrimitive)?.contentOrNull) {
                        "thinking" -> reasonSb.append((obj["thinking"] as? JsonPrimitive)?.contentOrNull.orEmpty())
                        else -> contentSb.append((obj["text"] as? JsonPrimitive)?.contentOrNull.orEmpty())
                    }
                }
                rawContent = contentSb.toString()
                rawReasoning = reasonSb.toString().ifBlank { null }
            }
        }

        val sanitized = AiResponseSanitizer.sanitize(rawContent, rawReasoning)
        return when {
            sanitized.text.isNotEmpty() -> AiResult.Ok(
                AiSummaryOutcome(content = sanitized.text, reasoning = sanitized.reasoning)
            )
            sanitized.reasoningOnlyFallback -> AiResult.Error(AiResponseSanitizer.REASONING_ONLY_MESSAGE)
            else -> AiResult.Error(scrubSecret("模型未返回有效正文内容，请稍后重试", apiKey))
        }
    }

    private fun extractGeminiParts(root: JsonObject): AiStreamDelta? {
        val candidates = root["candidates"] as? JsonArray ?: return null
        if (candidates.isEmpty()) return null
        val contentObj = (candidates[0] as? JsonObject)?.get("content") as? JsonObject ?: return null
        val parts = contentObj["parts"] as? JsonArray ?: return null
        val textSb = StringBuilder()
        val thoughtSb = StringBuilder()
        parts.forEach { part ->
            val obj = part as? JsonObject ?: return@forEach
            val text = (obj["text"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val isThought = (obj["thought"] as? JsonPrimitive)?.booleanOrNull == true
            if (isThought) thoughtSb.append(text) else textSb.append(text)
        }
        return AiStreamDelta(contentChunk = textSb.toString(), reasoningChunk = thoughtSb.toString())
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

    private fun isLikelyPlainJson(source: BufferedSource): Boolean {
        val peek = source.peek()
        for (i in 0 until 64) {
            if (!peek.request((i + 1).toLong())) break
            val b = peek.buffer[i.toLong()].toInt() and 0xFF
            if (b == ' '.code || b == '\t'.code || b == '\r'.code || b == '\n'.code) continue
            return b == '{'.code
        }
        return false
    }

    private fun mapHttpError(code: Int): String = when (code) {
        401 -> "API Key 无效或已过期（401），请检查密钥"
        403 -> "无权访问该接口或模型（403），请检查账户权限"
        404 -> "接口地址或模型不存在（404），请确认模型名称与地址"
        429 -> "请求过于频繁或额度不足（429），请稍后重试"
        in 500..599 -> "服务端暂时不可用（HTTP $code），请稍后重试"
        else -> "请求失败（HTTP $code），请检查配置后重试"
    }

    private fun mapRequestBuildError(t: Throwable, apiKey: String): String {
        val detail = scrubSecret(t.message.orEmpty(), apiKey).trim()
        return if (detail.isEmpty()) "请求配置格式无效，请检查后重试" else "请求配置无效：$detail"
    }

    private fun mapNetworkError(t: Throwable, apiKey: String): String = when (t) {
        is UnknownHostException,
        is ConnectException,
        is NoRouteToHostException -> "网络不可用，请检查网络连接或关闭飞行模式后重试"
        is SocketTimeoutException -> "请求超时，请检查网络或切换响应更快的模型"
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

    private fun readBoundedBody(body: okhttp3.ResponseBody?, limit: Long): String? {
        if (body == null) return ""
        return readBoundedSource(body.source(), limit)
    }

    private fun readBoundedSource(source: BufferedSource, limit: Long): String? {
        if (source.request(limit + 1)) {
            return null
        }
        return source.readUtf8()
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val TIMEOUT_SECONDS = 30L
        private const val STREAM_CONNECT_TIMEOUT_SECONDS = 20L
        private const val STREAM_READ_TIMEOUT_SECONDS = 60L
        private const val STREAM_CALL_TIMEOUT_SECONDS = 180L
        private const val ANTHROPIC_VERSION = "2023-06-01"
        private const val ANTHROPIC_MAX_TOKENS = 1536
        private const val MAX_ERROR_BYTES = 16_384L
        internal const val MAX_RESPONSE_BYTES = 1_048_576L
        internal const val MAX_STREAM_BYTES = 2_097_152L

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        fun defaultStreamingClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(STREAM_CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(STREAM_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(STREAM_CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}
