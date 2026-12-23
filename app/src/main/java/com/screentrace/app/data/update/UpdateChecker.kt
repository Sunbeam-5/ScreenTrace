package com.screentrace.app.data.update

import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * F-02：轻量 GitHub Releases 检查更新结果模型（零 @Serializable、零 REQUEST_INSTALL_PACKAGES）。
 */
data class ReleaseUpdate(
    val tagName: String,
    val versionName: String,
    val title: String,
    val releaseNotes: String,
    val htmlUrl: String,
    val downloadUrl: String
)

sealed interface UpdateCheckResult {
    data class Available(val release: ReleaseUpdate) : UpdateCheckResult
    data class UpToDate(val currentVersion: String) : UpdateCheckResult
    data class Error(val detail: String) : UpdateCheckResult
}

/**
 * GitHub Releases 检查更新纯逻辑 + 轻量 HttpURLConnection 客户端。
 *
 * 硬约束：
 * - 零新增运行时依赖；
 * - 默认不静默联网（仅手动点击或用户显式开启「启动时自动检查」且过 24h 冷却时触发）；
 * - 发现新版只跳转系统浏览器下载，绝不声明 REQUEST_INSTALL_PACKAGES。
 */
object UpdateChecker {
    const val DEFAULT_API_URL =
        "https://api.github.com/repos/Sunbeam-5/ScreenTrace/releases/latest"
    const val COOLDOWN_MS: Long = 24L * 60 * 60 * 1000
    private const val TIMEOUT_MS = 8_000

    fun normalizeVersion(raw: String): String =
        raw.trim().removePrefix("v").removePrefix("V").substringBefore("-").substringBefore("+")

    /** 比较三段/多段语义化版本号；[remoteTag] 严格高于 [currentVersion] 时返回 true。 */
    fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
        val remoteParts = normalizeVersion(remoteTag).split(".").map { it.toIntOrNull() ?: 0 }
        val localParts = normalizeVersion(currentVersion).split(".").map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(remoteParts.size, localParts.size)
        for (i in 0 until maxLen) {
            val r = remoteParts.getOrElse(i) { 0 }
            val l = localParts.getOrElse(i) { 0 }
            if (r != l) return r > l
        }
        return false
    }

    /** 仅在用户显式开启开关且距离上次检查 >= 24 小时才允许冷启动自动检查。 */
    fun shouldAutoCheck(
        enabled: Boolean,
        lastCheckedMs: Long,
        nowMs: Long,
        cooldownMs: Long = COOLDOWN_MS
    ): Boolean {
        if (!enabled) return false
        if (lastCheckedMs <= 0L) return true
        return (nowMs - lastCheckedMs) >= cooldownMs
    }

    /** 解析 GitHub `/releases/latest` JSON；优先选取首个 `.apk` 资产链接，否则回退 Release 页面。 */
    fun parseLatestReleaseJson(json: String): ReleaseUpdate? = runCatching {
        val obj = JSONObject(json)
        val tagName = obj.optString("tag_name").trim()
        val htmlUrl = obj.optString("html_url").trim()
        if (tagName.isEmpty() || !htmlUrl.startsWith("https://")) return@runCatching null
        val versionName = normalizeVersion(tagName)
        val title = obj.optString("name").trim().ifEmpty { tagName }
        val releaseNotes = obj.optString("body").trim()
        var apkUrl: String? = null
        val assets = obj.optJSONArray("assets")
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                val assetName = asset.optString("name")
                val url = asset.optString("browser_download_url").trim()
                if (assetName.endsWith(".apk", ignoreCase = true) && url.startsWith("https://")) {
                    apkUrl = url
                    break
                }
            }
        }
        ReleaseUpdate(
            tagName = tagName,
            versionName = versionName,
            title = title,
            releaseNotes = releaseNotes,
            htmlUrl = htmlUrl,
            downloadUrl = apkUrl ?: htmlUrl
        )
    }.getOrNull()

    suspend fun checkLatest(
        currentVersion: String,
        ignoredTag: String = "",
        ignoreFilter: Boolean = false,
        apiUrl: String = DEFAULT_API_URL
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        val conn = runCatching {
            (URL(apiUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "ScreenTrace/$currentVersion")
            }
        }.getOrElse { return@withContext UpdateCheckResult.Error(it.message ?: "network") }

        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                return@withContext UpdateCheckResult.Error("HTTP $code")
            }
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val release = parseLatestReleaseJson(body)
                ?: return@withContext UpdateCheckResult.Error("invalid_payload")
            if (!isNewerVersion(release.tagName, currentVersion)) {
                return@withContext UpdateCheckResult.UpToDate(currentVersion)
            }
            if (!ignoreFilter && ignoredTag.isNotBlank() &&
                ignoredTag.equals(release.tagName, ignoreCase = true)
            ) {
                return@withContext UpdateCheckResult.UpToDate(currentVersion)
            }
            UpdateCheckResult.Available(release)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            UpdateCheckResult.Error(e.message ?: "network")
        } finally {
            conn.disconnect()
        }
    }
}
