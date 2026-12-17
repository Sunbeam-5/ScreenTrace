package com.screentrace.app.data.sync

import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 批 8b-2（P1-1 #3）：Google Drive OAuth 令牌生命周期管理器。
 *
 * - 使用 [Mutex] + 双重检查锁（提前 60 秒缓冲判定过期），并发请求单飞刷新。
 * - 当 Google 返回 `invalid_grant` 时，仅调用 [SyncCredentials.clearGoogleDrive] 清理
 *   Google Drive 令牌，**绝不触碰 WebDAV 凭据**。
 */
class GoogleDriveTokenManager(
    private val credentials: SyncCredentials,
    private val clientIdProvider: suspend () -> String,
    private val oauthClient: GoogleDriveOAuthClient = GoogleDriveOAuthClient(),
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val expiryBufferMs: Long = DEFAULT_EXPIRY_BUFFER_MS,
    private val random: SecureRandom = SecureRandom()
) {
    private val refreshMutex = Mutex()
    /** 会话代际号：disconnect() 时递增，防止在途刷新/换票请求完成后回写复活已退出会话。 */
    private val authGeneration = AtomicLong(0L)

    sealed interface TokenResult {
        data class Ok(val accessToken: String) : TokenResult
        data class Err(val failure: SyncFailure, val detail: String) : TokenResult
    }

    sealed interface AuthStartResult {
        data class Ready(val authUrl: String) : AuthStartResult
        data class Invalid(val message: String) : AuthStartResult
    }

    sealed interface AuthCompleteResult {
        data object Ok : AuthCompleteResult
        data class Failed(val message: String) : AuthCompleteResult
    }

    /** 准备一次 PKCE 授权会话并持久化挂起态，返回待打开的授权 URL。 */
    fun prepareAuthorization(rawClientId: String): AuthStartResult {
        val err = GoogleDriveOAuth.validateClientId(rawClientId)
        if (err != null) return AuthStartResult.Invalid(err)
        val clientId = rawClientId.trim()
        val verifier = GoogleDriveOAuth.generateCodeVerifier(random)
        val challenge = GoogleDriveOAuth.codeChallengeS256(verifier)
        val state = GoogleDriveOAuth.generateState(random)
        credentials.saveGoogleOAuthPending(
            state = state,
            codeVerifier = verifier,
            clientId = clientId,
            createdAtMs = clockMs()
        )
        val url = GoogleDriveOAuth.buildAuthorizationUrl(
            clientId = clientId,
            codeChallenge = challenge,
            state = state
        )
        return AuthStartResult.Ready(url)
    }

    /**
     * 校验 OAuth 重定向回调（含 state 防 CSRF 与超时校验）并用授权码换取令牌。
     *
     * P1-1 安全加固：严禁在校验前无条件清除挂起会话，避免第三方恶意 Intent 向已导出的
     * `GoogleDriveAuthActivity` 发送非法或伪造 state 回调而阻断正在进行的合法登录。
     */
    suspend fun completeAuthorization(redirectUri: String): AuthCompleteResult {
        val callback = GoogleDriveOAuth.parseRedirectUri(redirectUri)
        val pending = credentials.readGoogleOAuthPending()

        return when (callback) {
            is GoogleDriveOAuth.RedirectCallback.Denied -> {
                if (pending != null) {
                    val stateMatches = callback.state == null ||
                        GoogleDriveOAuth.verifyState(pending.state, callback.state)
                    if (!stateMatches) {
                        return AuthCompleteResult.Failed("授权状态校验失败（state 不匹配），已拦截")
                    }
                    credentials.clearGoogleOAuthPending()
                }
                val msg = if (callback.error.equals("access_denied", ignoreCase = true)) {
                    "已取消 Google 账号授权"
                } else {
                    "授权被拒绝：${callback.description ?: callback.error}"
                }
                AuthCompleteResult.Failed(msg)
            }
            is GoogleDriveOAuth.RedirectCallback.Invalid ->
                AuthCompleteResult.Failed("授权回调无效：${callback.reason}")
            is GoogleDriveOAuth.RedirectCallback.Authorized -> {
                if (pending == null) {
                    return AuthCompleteResult.Failed("未找到有效的授权会话，请重新发起登录")
                }
                val ageMs = clockMs() - pending.createdAtMs
                if (ageMs < 0L || ageMs > GoogleDriveOAuth.SESSION_TTL_MS) {
                    credentials.clearGoogleOAuthPending()
                    return AuthCompleteResult.Failed("授权会话已超时，请重新发起登录")
                }
                if (!GoogleDriveOAuth.verifyState(pending.state, callback.state)) {
                    return AuthCompleteResult.Failed("授权状态校验失败（state 不匹配），已拦截")
                }
                // 校验通过后一次性消费挂起会话
                credentials.clearGoogleOAuthPending()
                val gen = authGeneration.get()
                when (val exchanged = oauthClient.exchangeCode(pending.clientId, callback.code, pending.codeVerifier)) {
                    is GoogleDriveOAuthClient.TokenExchangeResult.Ok -> {
                        if (authGeneration.get() != gen) {
                            return AuthCompleteResult.Failed("授权已被取消，请重新登录")
                        }
                        val expiresAtMs = clockMs() + (exchanged.expiresInSec.coerceAtLeast(60L) * 1000L)
                        credentials.saveGoogleTokens(
                            accessToken = exchanged.accessToken,
                            refreshToken = exchanged.refreshToken,
                            expiresAtMs = expiresAtMs
                        )
                        AuthCompleteResult.Ok
                    }
                    is GoogleDriveOAuthClient.TokenExchangeResult.Err -> {
                        AuthCompleteResult.Failed("换取访问令牌失败：${exchanged.detail}")
                    }
                }
            }
        }
    }

    /**
     * 获取有效访问令牌；过期（含 60s 缓冲）或 [forceRefresh] 为 true 时走互斥锁单飞刷新。
     *
     * P1-2：当调用方因 401 触发强制刷新时，传入实际收到 401 的 [failedToken]；
     * 若并发等待期间已有其他协程刷新出新令牌（`latestToken != failedToken`），直接复用，避免重复刷新。
     */
    suspend fun getValidAccessToken(
        forceRefresh: Boolean = false,
        failedToken: String? = null
    ): TokenResult {
        val currentToken = credentials.googleAccessToken
        if (!forceRefresh && isFresh(currentToken, credentials.googleTokenExpiresAtMs)) {
            return TokenResult.Ok(currentToken!!)
        }
        val baselineToken = failedToken ?: currentToken
        return refreshMutex.withLock {
            val latestToken = credentials.googleAccessToken
            val latestExpiry = credentials.googleTokenExpiresAtMs
            // 双重检查：若并发等待期间已被其他协程刷新出新令牌，直接复用，不再重复请求
            val refreshedByPeer = forceRefresh &&
                !latestToken.isNullOrEmpty() &&
                latestToken != baselineToken &&
                isFresh(latestToken, latestExpiry)
            if ((!forceRefresh && isFresh(latestToken, latestExpiry)) || refreshedByPeer) {
                return@withLock TokenResult.Ok(latestToken!!)
            }

            val refreshToken = credentials.googleRefreshToken
            if (refreshToken.isNullOrEmpty()) {
                return@withLock TokenResult.Err(SyncFailure.AUTH, "尚未登录 Google Drive，请先授权")
            }
            val clientId = clientIdProvider().trim()
            if (clientId.isEmpty()) {
                return@withLock TokenResult.Err(SyncFailure.AUTH, "请先配置 Google OAuth Client ID")
            }

            val gen = authGeneration.get()
            when (val res = oauthClient.refreshToken(clientId, refreshToken)) {
                is GoogleDriveOAuthClient.TokenExchangeResult.Ok -> {
                    if (authGeneration.get() != gen) {
                        return@withLock TokenResult.Err(SyncFailure.AUTH, "已退出 Google Drive 登录")
                    }
                    val expiresAtMs = clockMs() + (res.expiresInSec.coerceAtLeast(60L) * 1000L)
                    credentials.saveGoogleTokens(
                        accessToken = res.accessToken,
                        refreshToken = res.refreshToken,
                        expiresAtMs = expiresAtMs
                    )
                    TokenResult.Ok(res.accessToken)
                }
                is GoogleDriveOAuthClient.TokenExchangeResult.Err -> {
                    if (res.isInvalidGrant) {
                        credentials.clearGoogleDrive()
                        TokenResult.Err(SyncFailure.AUTH, "Google Drive 授权已失效，请重新登录")
                    } else {
                        TokenResult.Err(res.failure, res.detail)
                    }
                }
            }
        }
    }

    /** 退出登录：递增代际并立即清理本机 Google Drive 令牌（不动 WebDAV），再尽力吊销远端令牌。 */
    suspend fun disconnect() {
        val tokenToRevoke = credentials.googleRefreshToken ?: credentials.googleAccessToken
        authGeneration.incrementAndGet()
        credentials.clearGoogleDrive()
        if (!tokenToRevoke.isNullOrEmpty()) {
            oauthClient.revokeToken(tokenToRevoke)
        }
    }

    private fun isFresh(token: String?, expiresAtMs: Long): Boolean =
        !token.isNullOrEmpty() && expiresAtMs > clockMs() + expiryBufferMs

    companion object {
        const val DEFAULT_EXPIRY_BUFFER_MS = 60_000L
    }
}
