package com.screentrace.app.ui

import java.net.URI

/**
 * U-06：云同步已连接状态卡脱敏展示工具（纯 Kotlin，JVM 单测可覆盖）。
 */
internal fun maskWebDavEndpoint(url: String): String {
    val trimmed = url.trim()
    if (trimmed.isEmpty()) return ""
    val normalized = if (trimmed.contains("://")) trimmed else "https://$trimmed"
    val uri = runCatching { URI(normalized) }.getOrNull()
    val host = uri?.host?.takeIf { it.isNotBlank() }
    if (host == null) {
        return trimmed
            .substringAfter("://", trimmed)
            .substringAfter('@')
            .substringBefore('?')
            .substringBefore('#')
            .trimEnd('/')
    }
    val segments = uri.path
        ?.split('/')
        ?.filter { it.isNotBlank() }
        .orEmpty()
    return when {
        segments.isEmpty() -> host
        segments.size == 1 -> "$host/${segments[0]}"
        else -> "$host/${segments[0]}/..."
    }
}

internal fun maskAccountLabel(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    val at = trimmed.indexOf('@')
    if (at > 0 && at < trimmed.lastIndex) {
        val local = trimmed.substring(0, at)
        val domain = trimmed.substring(at + 1)
        val prefix = if (local.length <= 2) local.take(1) else local.take(2)
        return "$prefix***@$domain"
    }
    return when {
        trimmed.length <= 3 -> "${trimmed.take(1)}***"
        else -> "${trimmed.take(2)}***${trimmed.takeLast(2)}"
    }
}
