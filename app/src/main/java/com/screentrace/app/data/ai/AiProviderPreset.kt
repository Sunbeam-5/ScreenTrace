package com.screentrace.app.data.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * AI 2.0：支持的主流接口协议。
 * - [OPENAI_COMPATIBLE]：`/chat/completions` + `Authorization: Bearer`（OpenAI / DeepSeek / 通义 / 智谱 / Kimi / OpenRouter / 自建兼容）
 * - [GEMINI_NATIVE]：Google Gemini REST `generateContent` / `streamGenerateContent?alt=sse` + `x-goog-api-key` 请求头
 * - [ANTHROPIC_NATIVE]：Anthropic Messages API `/messages` + `x-api-key` 请求头
 */
enum class AiApiProtocol(val id: String, val label: String) {
    OPENAI_COMPATIBLE("openai", "OpenAI 兼容"),
    GEMINI_NATIVE("gemini", "Gemini 原生"),
    ANTHROPIC_NATIVE("anthropic", "Claude 原生");

    companion object {
        fun fromId(id: String?): AiApiProtocol =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: OPENAI_COMPATIBLE
    }
}

/**
 * AI 2.0：主流服务商一键预设（参考 Fushi / RikkaHub），选中即填默认 HTTPS 地址与推荐模型。
 */
enum class AiProviderPreset(
    val id: String,
    val displayName: String,
    val protocol: AiApiProtocol,
    val defaultBaseUrl: String,
    val defaultModel: String,
    val suggestedModels: List<String>,
    val keyHint: String
) {
    DEEPSEEK(
        id = "deepseek",
        displayName = "DeepSeek",
        protocol = AiApiProtocol.OPENAI_COMPATIBLE,
        defaultBaseUrl = "https://api.deepseek.com/v1",
        defaultModel = "deepseek-chat",
        suggestedModels = listOf("deepseek-chat", "deepseek-reasoner"),
        keyHint = "sk-..."
    ),
    GEMINI(
        id = "gemini",
        displayName = "Gemini",
        protocol = AiApiProtocol.GEMINI_NATIVE,
        defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta",
        defaultModel = "gemini-2.5-flash",
        suggestedModels = listOf("gemini-2.5-flash", "gemini-2.5-pro", "gemini-2.0-flash"),
        keyHint = "AIza..."
    ),
    OPENAI(
        id = "openai",
        displayName = "OpenAI",
        protocol = AiApiProtocol.OPENAI_COMPATIBLE,
        defaultBaseUrl = "https://api.openai.com/v1",
        defaultModel = "gpt-4o-mini",
        suggestedModels = listOf("gpt-4o-mini", "gpt-4.1-mini", "gpt-4o"),
        keyHint = "sk-..."
    ),
    ANTHROPIC(
        id = "anthropic",
        displayName = "Claude",
        protocol = AiApiProtocol.ANTHROPIC_NATIVE,
        defaultBaseUrl = "https://api.anthropic.com/v1",
        defaultModel = "claude-3-5-haiku-latest",
        suggestedModels = listOf("claude-3-5-haiku-latest", "claude-sonnet-4-20250514"),
        keyHint = "sk-ant-..."
    ),
    QWEN(
        id = "qwen",
        displayName = "通义千问",
        protocol = AiApiProtocol.OPENAI_COMPATIBLE,
        defaultBaseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
        defaultModel = "qwen-plus",
        suggestedModels = listOf("qwen-plus", "qwen-turbo", "qwq-32b"),
        keyHint = "sk-..."
    ),
    ZHIPU(
        id = "zhipu",
        displayName = "智谱 GLM",
        protocol = AiApiProtocol.OPENAI_COMPATIBLE,
        defaultBaseUrl = "https://open.bigmodel.cn/api/paas/v4",
        defaultModel = "glm-4-flash",
        suggestedModels = listOf("glm-4-flash", "glm-4-plus"),
        keyHint = "API Key"
    ),
    KIMI(
        id = "kimi",
        displayName = "Kimi",
        protocol = AiApiProtocol.OPENAI_COMPATIBLE,
        defaultBaseUrl = "https://api.moonshot.cn/v1",
        defaultModel = "moonshot-v1-8k",
        suggestedModels = listOf("moonshot-v1-8k", "kimi-k2-0711-preview"),
        keyHint = "sk-..."
    ),
    OPENROUTER(
        id = "openrouter",
        displayName = "OpenRouter",
        protocol = AiApiProtocol.OPENAI_COMPATIBLE,
        defaultBaseUrl = "https://openrouter.ai/api/v1",
        defaultModel = "openai/gpt-4o-mini",
        suggestedModels = listOf(
            "openai/gpt-4o-mini",
            "deepseek/deepseek-chat-v3-0324",
            "google/gemini-2.5-flash"
        ),
        keyHint = "sk-or-..."
    ),
    CUSTOM(
        id = "custom",
        displayName = "自定义",
        protocol = AiApiProtocol.OPENAI_COMPATIBLE,
        defaultBaseUrl = "",
        defaultModel = "",
        suggestedModels = emptyList(),
        keyHint = "sk-..."
    );

    companion object {
        fun fromId(id: String?): AiProviderPreset =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: CUSTOM

        fun inferFromUrl(baseUrl: String): AiProviderPreset {
            val lower = baseUrl.trim().lowercase()
            if (lower.isEmpty()) return DEEPSEEK
            return when {
                "deepseek.com" in lower -> DEEPSEEK
                "generativelanguage.googleapis.com" in lower -> GEMINI
                "api.openai.com" in lower -> OPENAI
                "api.anthropic.com" in lower -> ANTHROPIC
                "dashscope.aliyuncs.com" in lower -> QWEN
                "open.bigmodel.cn" in lower -> ZHIPU
                "api.moonshot.cn" in lower -> KIMI
                "openrouter.ai" in lower -> OPENROUTER
                else -> CUSTOM
            }
        }
    }
}

/** 单个服务商配置档的非机密持久字段（密钥独立存于 [AiKeyStore]）。 */
data class AiProfileConfig(
    val presetId: String,
    val baseUrl: String,
    val model: String,
    val protocol: AiApiProtocol
)

internal fun encodeProfilesJson(profiles: Map<String, AiProfileConfig>): String {
    val root = buildJsonObject {
        profiles.entries.sortedBy { it.key }.forEach { (key, cfg) ->
            put(
                key,
                buildJsonObject {
                    put("baseUrl", cfg.baseUrl)
                    put("model", cfg.model)
                    put("protocol", cfg.protocol.id)
                }
            )
        }
    }
    return root.toString()
}

internal fun decodeProfilesJson(raw: String): Map<String, AiProfileConfig> {
    if (raw.isBlank()) return emptyMap()
    val root = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return emptyMap()
    val out = LinkedHashMap<String, AiProfileConfig>()
    root.forEach { (presetId, value) ->
        val obj = value as? JsonObject ?: return@forEach
        val baseUrl = (obj["baseUrl"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val model = (obj["model"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val protocolId = (obj["protocol"] as? JsonPrimitive)?.contentOrNull
        val preset = AiProviderPreset.fromId(presetId)
        val protocol = if (protocolId.isNullOrBlank()) preset.protocol else AiApiProtocol.fromId(protocolId)
        out[presetId] = AiProfileConfig(
            presetId = presetId,
            baseUrl = baseUrl,
            model = model,
            protocol = protocol
        )
    }
    return out
}
