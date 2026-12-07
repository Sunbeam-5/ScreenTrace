package com.screentrace.app.data.sync

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

enum class WebDavTransportSecurity {
    HTTPS,
    HTTP_PLAINTEXT,
    INVALID
}

data class WebDavSecurityAssessment(
    val security: WebDavTransportSecurity,
    val isPlaintext: Boolean,
    val warningMessage: String?
)

/**
 * WebDAV 传输安全边界判定（纯函数，发版前质量加固 #2）：
 * - 仅允许 `https://` 主流加密云盘（如坚果云等），与 Android targetSdk 34 默认禁明文策略严格一致；
 * - `http://` 明确标记为 `HTTP_PLAINTEXT` 并阻断发包，避免假承诺；
 * - 其他/非法 scheme 判 `INVALID`。
 */
fun assessWebDavSecurity(baseUrl: String): WebDavSecurityAssessment {
    val trimmed = baseUrl.trim()
    val url = trimmed.toHttpUrlOrNull()
    if (url == null) {
        return WebDavSecurityAssessment(
            security = WebDavTransportSecurity.INVALID,
            isPlaintext = false,
            warningMessage = "WebDAV 地址格式无效，请以 https:// 开头（如坚果云）"
        )
    }
    return when (url.scheme.lowercase()) {
        "https" -> WebDavSecurityAssessment(
            security = WebDavTransportSecurity.HTTPS,
            isPlaintext = false,
            warningMessage = null
        )
        "http" -> WebDavSecurityAssessment(
            security = WebDavTransportSecurity.HTTP_PLAINTEXT,
            isPlaintext = true,
            warningMessage = "出于传输安全与系统限制，仅支持 HTTPS 加密云盘（如坚果云等），不支持 HTTP 明文连接"
        )
        else -> WebDavSecurityAssessment(
            security = WebDavTransportSecurity.INVALID,
            isPlaintext = false,
            warningMessage = "仅支持 https:// 协议"
        )
    }
}
