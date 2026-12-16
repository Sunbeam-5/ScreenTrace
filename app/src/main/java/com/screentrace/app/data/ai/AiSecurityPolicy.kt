package com.screentrace.app.data.ai

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

enum class AiTransportSecurity {
    HTTPS,
    HTTP_PLAINTEXT,
    INVALID
}

data class AiSecurityAssessment(
    val security: AiTransportSecurity,
    val isPlaintext: Boolean,
    val warningMessage: String?
)

/**
 * 批 14b / P2-4：AI 接口传输安全边界判定（纯函数，与 TD-08 WebDAV 安全策略保持一致）。
 * - 仅允许 `https://`，防止 API Key 与使用总结以明文传输；
 * - 明确识别 `http://` 为 `HTTP_PLAINTEXT` 并阻断发包；
 * - 其余或格式非法地址判 `INVALID`。
 */
fun assessAiEndpointSecurity(baseUrl: String): AiSecurityAssessment {
    val trimmed = baseUrl.trim()
    val url = trimmed.toHttpUrlOrNull()
    if (url == null) {
        return AiSecurityAssessment(
            security = AiTransportSecurity.INVALID,
            isPlaintext = false,
            warningMessage = "接口地址格式无效，请以 https:// 开头（如 https://api.openai.com/v1）"
        )
    }
    return when (url.scheme.lowercase()) {
        "https" -> AiSecurityAssessment(
            security = AiTransportSecurity.HTTPS,
            isPlaintext = false,
            warningMessage = null
        )
        "http" -> AiSecurityAssessment(
            security = AiTransportSecurity.HTTP_PLAINTEXT,
            isPlaintext = true,
            warningMessage = "出于传输安全与系统限制，AI 接口仅支持 HTTPS 加密连接，不支持 HTTP 明文传输 API Key"
        )
        else -> AiSecurityAssessment(
            security = AiTransportSecurity.INVALID,
            isPlaintext = false,
            warningMessage = "接口地址仅支持 https:// 协议"
        )
    }
}

/**
 * 将用户填写的 Base URL 或完整 `/chat/completions` 地址规范化为最终请求地址。
 * 若输入为合法 `http(s)://...` 但缺少具体路径或末尾带 `/`，统一拼接 `/chat/completions`。
 */
fun resolveChatCompletionsUrl(baseUrl: String): String? {
    val url = baseUrl.trim().toHttpUrlOrNull() ?: return null
    val normalized = url.toString().trimEnd('/')
    return if (normalized.endsWith("/chat/completions", ignoreCase = true)) {
        normalized
    } else {
        "$normalized/chat/completions"
    }
}

/** 规范化 Anthropic Messages API 端点。 */
fun resolveAnthropicMessagesUrl(baseUrl: String): String? {
    val url = baseUrl.trim().toHttpUrlOrNull() ?: return null
    val normalized = url.toString().trimEnd('/')
    return if (normalized.endsWith("/messages", ignoreCase = true)) {
        normalized
    } else {
        "$normalized/messages"
    }
}

/** 规范化 Google Gemini 原生端点（API Key 一律走 `x-goog-api-key` 请求头，绝不拼入 URL）。 */
fun resolveGeminiGenerateUrl(baseUrl: String, model: String, stream: Boolean): String? {
    val url = baseUrl.trim().toHttpUrlOrNull() ?: return null
    val cleanModel = model.trim().removePrefix("models/").trim('/')
    if (cleanModel.isEmpty() || !cleanModel.all { it in '\u0021'..'\u007E' && it != '?' && it != '#' && it != '/' }) {
        return null
    }
    val action = if (stream) "streamGenerateContent" else "generateContent"
    val builder = url.newBuilder()
        .addPathSegment("models")
        .addPathSegment("$cleanModel:$action")
    if (stream) {
        builder.addQueryParameter("alt", "sse")
    }
    return builder.build().toString()
}

/** 按协议规范化模型列表接口 URL（`GET /models`）。 */
fun resolveModelsUrl(baseUrl: String, protocol: AiApiProtocol = AiApiProtocol.OPENAI_COMPATIBLE): String? {
    val url = baseUrl.trim().toHttpUrlOrNull() ?: return null
    val normalized = url.toString().trimEnd('/')
    val root = when (protocol) {
        AiApiProtocol.OPENAI_COMPATIBLE -> normalized.removeSuffixIgnoreCase("/chat/completions")
        AiApiProtocol.ANTHROPIC_NATIVE -> normalized.removeSuffixIgnoreCase("/messages")
        AiApiProtocol.GEMINI_NATIVE -> normalized
    }
    return if (root.endsWith("/models", ignoreCase = true)) root else "$root/models"
}

private fun String.removeSuffixIgnoreCase(suffix: String): String =
    if (endsWith(suffix, ignoreCase = true)) substring(0, length - suffix.length) else this
