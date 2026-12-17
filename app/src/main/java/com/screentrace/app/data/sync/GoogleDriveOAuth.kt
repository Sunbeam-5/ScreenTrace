package com.screentrace.app.data.sync

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * 批 8b-2（A1 / P1-1）：纯 OAuth 2.0 PKCE（S256）工具与令牌端点客户端。
 *
 * 零 GMS、零 androidx.browser 依赖：通过原生 `Intent(ACTION_VIEW)` 附加 Custom Tabs Extra
 * 唤起系统浏览器完成授权，回调至固定自定义 scheme `com.screentrace.app:/oauth2redirect`。
 * 仅申请 `drive.appdata` 最小权限（A2），绝不触碰用户普通网盘文件。
 */
object GoogleDriveOAuth {
    const val REDIRECT_SCHEME = "com.screentrace.app"
    const val REDIRECT_PATH = "/oauth2redirect"
    const val REDIRECT_URI = "$REDIRECT_SCHEME:$REDIRECT_PATH"
    const val SCOPE_DRIVE_APPDATA = "https://www.googleapis.com/auth/drive.appdata"
    const val AUTH_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth"
    const val TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"
    const val REVOKE_ENDPOINT = "https://oauth2.googleapis.com/revoke"

    /** 挂起 OAuth 会话有效期（10 分钟），超时自动拒绝回调。 */
    const val SESSION_TTL_MS = 10 * 60 * 1000L

    /** Custom Tabs 协议约定 Extra（无需引入 androidx.browser）。 */
    const val EXTRA_CUSTOM_TABS_SESSION = "android.support.customtabs.extra.SESSION"
    const val EXTRA_CUSTOM_TABS_URLBAR_HIDING = "android.support.customtabs.extra.ENABLE_URLBAR_HIDING"

    private val urlEncoder = Base64.getUrlEncoder().withoutPadding()

    /** 生成 32 字节高熵 PKCE code_verifier（43 字符 URL-safe Base64 无填充）。 */
    fun generateCodeVerifier(random: SecureRandom = SecureRandom()): String {
        val bytes = ByteArray(32)
        random.nextBytes(bytes)
        return urlEncoder.encodeToString(bytes)
    }

    /** RFC 7636 S256：`BASE64URL(SHA256(ASCII(code_verifier)))`。 */
    fun codeChallengeS256(codeVerifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(codeVerifier.toByteArray(Charsets.US_ASCII))
        return urlEncoder.encodeToString(digest)
    }

    /** 生成 24 字节高熵防 CSRF state 参数。 */
    fun generateState(random: SecureRandom = SecureRandom()): String {
        val bytes = ByteArray(24)
        random.nextBytes(bytes)
        return urlEncoder.encodeToString(bytes)
    }

    /** 常量时间比对 state，防止 CSRF 注入或重放。 */
    fun verifyState(expected: String, actual: String?): Boolean {
        if (expected.isEmpty() || actual.isNullOrEmpty()) return false
        return MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            actual.toByteArray(Charsets.UTF_8)
        )
    }

    /** 校验用户输入的 GCP Android OAuth Client ID 基本格式；通过返回 null，否则返回提示文案。 */
    fun validateClientId(raw: String): String? {
        val clean = raw.trim()
        if (clean.isEmpty()) return "请先填写 GCP Android OAuth Client ID"
        if (clean.any { it.isWhitespace() }) return "Client ID 不能包含空格"
        if (!clean.endsWith(".apps.googleusercontent.com")) {
            return "Client ID 应以 .apps.googleusercontent.com 结尾"
        }
        return null
    }

    /** 构造 Google OAuth 2.0 授权 URL（PKCE S256 + state + drive.appdata）。 */
    fun buildAuthorizationUrl(
        clientId: String,
        codeChallenge: String,
        state: String,
        authEndpoint: String = AUTH_ENDPOINT
    ): String = authEndpoint.toHttpUrl().newBuilder()
        .addQueryParameter("client_id", clientId.trim())
        .addQueryParameter("redirect_uri", REDIRECT_URI)
        .addQueryParameter("response_type", "code")
        .addQueryParameter("scope", SCOPE_DRIVE_APPDATA)
        .addQueryParameter("code_challenge", codeChallenge)
        .addQueryParameter("code_challenge_method", "S256")
        .addQueryParameter("state", state)
        .addQueryParameter("access_type", "offline")
        .addQueryParameter("prompt", "consent")
        .build()
        .toString()

    /** 构造零依赖 Custom Tabs Intent（不支持 Custom Tabs 的浏览器会自动以普通标签页打开）。 */
    fun buildCustomTabsIntent(authUrl: String): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse(authUrl)).apply {
            val extras = Bundle().apply {
                putBinder(EXTRA_CUSTOM_TABS_SESSION, null)
            }
            putExtras(extras)
            putExtra(EXTRA_CUSTOM_TABS_URLBAR_HIDING, true)
        }

    sealed interface RedirectCallback {
        data class Authorized(val code: String, val state: String) : RedirectCallback
        data class Denied(val error: String, val description: String?, val state: String? = null) : RedirectCallback
        data class Invalid(val reason: String) : RedirectCallback
    }

    /** 纯 JVM 解析 OAuth 重定向 URI（严格校验 scheme 与 path）。 */
    fun parseRedirectUri(uriString: String?): RedirectCallback {
        if (uriString.isNullOrBlank()) return RedirectCallback.Invalid("回调地址为空")
        val uri = runCatching { URI(uriString) }.getOrNull()
            ?: return RedirectCallback.Invalid("回调地址格式非法")
        if (!uri.scheme.equals(REDIRECT_SCHEME, ignoreCase = true)) {
            return RedirectCallback.Invalid("回调 scheme 不匹配")
        }
        val path = uri.path ?: uri.schemeSpecificPart?.substringBefore('?')
        if (path != REDIRECT_PATH) {
            return RedirectCallback.Invalid("回调路径不匹配")
        }
        val rawQuery = uri.rawQuery ?: uri.rawSchemeSpecificPart?.substringAfter('?', "")
        val params = parseQuery(rawQuery.orEmpty())
        val error = params["error"]
        if (!error.isNullOrBlank()) {
            return RedirectCallback.Denied(
                error = error,
                description = params["error_description"],
                state = params["state"]?.trim()?.takeIf { it.isNotEmpty() }
            )
        }
        val code = params["code"]?.trim()
        val state = params["state"]?.trim()
        if (code.isNullOrEmpty()) return RedirectCallback.Invalid("缺少授权码 code")
        if (state.isNullOrEmpty()) return RedirectCallback.Invalid("缺少校验参数 state")
        return RedirectCallback.Authorized(code = code, state = state)
    }

    private fun parseQuery(rawQuery: String): Map<String, String> {
        if (rawQuery.isBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        rawQuery.split('&').forEach { pair ->
            if (pair.isEmpty()) return@forEach
            val idx = pair.indexOf('=')
            val key = decodePart(if (idx >= 0) pair.substring(0, idx) else pair)
            val value = if (idx >= 0) decodePart(pair.substring(idx + 1)) else ""
            if (key.isNotEmpty()) out[key] = value
        }
        return out
    }

    private fun decodePart(part: String): String =
        runCatching { URLDecoder.decode(part, Charsets.UTF_8.name()) }.getOrDefault(part)
}

/**
 * 进程内 OAuth 回调中继（P2-2）：单消费者缓冲 Channel，消除挂起槽位与 SharedFlow 双轨竞态。
 */
object GoogleDriveOAuthCoordinator {
    private val channel = Channel<String>(Channel.BUFFERED)

    fun onRedirect(uriString: String) {
        channel.trySend(uriString)
    }

    suspend fun collectRedirects(onRedirect: suspend (String) -> Unit) {
        for (uri in channel) {
            onRedirect(uri)
        }
    }
}

/**
 * Google OAuth 2.0 令牌端点 OkHttp 客户端（零 @Serializable，强制 HTTPS 与禁重定向）。
 */
class GoogleDriveOAuthClient(
    private val client: OkHttpClient = defaultClient(),
    private val tokenEndpoint: String = GoogleDriveOAuth.TOKEN_ENDPOINT,
    private val revokeEndpoint: String = GoogleDriveOAuth.REVOKE_ENDPOINT,
    internal val allowInsecureHttpForTests: Boolean = false
) {
    private val strictClient: OkHttpClient by lazy {
        client.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    sealed interface TokenExchangeResult {
        data class Ok(
            val accessToken: String,
            val refreshToken: String?,
            val expiresInSec: Long
        ) : TokenExchangeResult

        data class Err(
            val failure: SyncFailure,
            val detail: String,
            val isInvalidGrant: Boolean = false
        ) : TokenExchangeResult
    }

    suspend fun exchangeCode(
        clientId: String,
        code: String,
        codeVerifier: String
    ): TokenExchangeResult {
        val body = FormBody.Builder()
            .add("client_id", clientId.trim())
            .add("code", code)
            .add("code_verifier", codeVerifier)
            .add("redirect_uri", GoogleDriveOAuth.REDIRECT_URI)
            .add("grant_type", "authorization_code")
            .build()
        return executeTokenRequest(body)
    }

    suspend fun refreshToken(
        clientId: String,
        refreshToken: String
    ): TokenExchangeResult {
        val body = FormBody.Builder()
            .add("client_id", clientId.trim())
            .add("refresh_token", refreshToken)
            .add("grant_type", "refresh_token")
            .build()
        return executeTokenRequest(body)
    }

    /** 退出登录时尽力吊销远端令牌；网络异常不阻塞本地清理。 */
    suspend fun revokeToken(token: String) {
        if (token.isBlank()) return
        if (!isAllowedEndpoint(revokeEndpoint)) return
        withContext(Dispatchers.IO) {
            try {
                val body = FormBody.Builder().add("token", token).build()
                val req = Request.Builder()
                    .url(revokeEndpoint)
                    .post(body)
                    .build()
                strictClient.newCall(req).execute().close()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 吊销失败不阻塞本地令牌清理
            }
        }
    }

    private suspend fun executeTokenRequest(body: FormBody): TokenExchangeResult {
        if (!isAllowedEndpoint(tokenEndpoint)) {
            return TokenExchangeResult.Err(SyncFailure.AUTH, "令牌端点必须使用 HTTPS")
        }
        return withContext(Dispatchers.IO) {
            try {
                val req = Request.Builder()
                    .url(tokenEndpoint)
                    .post(body)
                    .build()
                strictClient.newCall(req).execute().use { resp ->
                    val raw = readBoundedString(resp.body, MAX_TOKEN_RESPONSE_BYTES)
                        ?: return@withContext TokenExchangeResult.Err(
                            SyncFailure.FORMAT,
                            "令牌响应体积超出上限"
                        )
                    val json = parseJsonObject(raw)
                    if (resp.isSuccessful) {
                        val access = json?.get("access_token")?.jsonPrimitive?.contentOrNull
                        if (access.isNullOrBlank()) {
                            return@withContext TokenExchangeResult.Err(
                                SyncFailure.FORMAT,
                                "令牌响应缺少 access_token"
                            )
                        }
                        val refresh = json["refresh_token"]?.jsonPrimitive?.contentOrNull
                            ?.takeIf { it.isNotBlank() }
                        val expiresIn = json["expires_in"]?.jsonPrimitive?.longOrNull ?: 3600L
                        TokenExchangeResult.Ok(
                            accessToken = access,
                            refreshToken = refresh,
                            expiresInSec = expiresIn
                        )
                    } else {
                        val errCode = json?.get("error")?.jsonPrimitive?.contentOrNull.orEmpty()
                        val errDesc = json?.get("error_description")?.jsonPrimitive?.contentOrNull.orEmpty()
                        val invalidGrant = errCode.equals("invalid_grant", ignoreCase = true)
                        val failure = when {
                            invalidGrant || resp.code == 400 || resp.code == 401 || resp.code == 403 ->
                                SyncFailure.AUTH
                            else -> SyncFailure.UNKNOWN
                        }
                        val detail = listOf(errCode, errDesc)
                            .filter { it.isNotBlank() }
                            .joinToString(": ")
                            .ifEmpty { "HTTP ${resp.code}" }
                        TokenExchangeResult.Err(
                            failure = failure,
                            detail = detail,
                            isInvalidGrant = invalidGrant
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                TokenExchangeResult.Err(SyncFailure.NETWORK, "网络连接失败，请检查网络后重试")
            } catch (_: Exception) {
                TokenExchangeResult.Err(SyncFailure.UNKNOWN, "令牌请求失败")
            }
        }
    }

    private fun readBoundedString(body: okhttp3.ResponseBody?, maxBytes: Int): String? {
        if (body == null) return ""
        val source = body.source()
        if (source.request(maxBytes.toLong() + 1L)) return null
        return source.readByteArray().toString(Charsets.UTF_8)
    }

    private fun isAllowedEndpoint(url: String): Boolean =
        url.startsWith("https://", ignoreCase = true) ||
            (allowInsecureHttpForTests && url.startsWith("http://", ignoreCase = true))

    private fun parseJsonObject(raw: String): JsonObject? =
        runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()

    companion object {
        private const val MAX_TOKEN_RESPONSE_BYTES = 1024 * 1024 // 1 MB

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}
