package com.screentrace.app.data.sync

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * §5.10：云同步凭据用 EncryptedSharedPreferences 存储，
 * 禁止明文写入数据库、日志或备份 JSON（§6 硬约束）。
 *
 * 只放**机密**（WebDAV 授权密码、OAuth 令牌）；非机密配置（地址/账号/远端目录/
 * 同步频率/仅 Wi-Fi/上次同步状态）在 SettingsStore（DataStore）。
 */
class SyncCredentials internal constructor(
    private val prefs: SharedPreferences
) {
    constructor(context: Context) : this(createEncryptedPrefs(context))

    /** WebDAV 密码（坚果云为「第三方应用授权密码」，不是登录密码）。 */
    var webdavPassword: String?
        get() = prefs.getString(KEY_WEBDAV_PASSWORD, null)
        set(value) = prefs.edit().putString(KEY_WEBDAV_PASSWORD, value).apply()

    /** 批 14f：WebDAV 可选云端端到端加密口令（不进日志/数据库/备份，传空串清除）。 */
    var encryptionPassphrase: String?
        get() = prefs.getString(KEY_ENCRYPTION_PASSPHRASE, null)?.takeIf { it.isNotEmpty() }
        set(value) {
            val editor = prefs.edit()
            if (value.isNullOrEmpty()) editor.remove(KEY_ENCRYPTION_PASSPHRASE)
            else editor.putString(KEY_ENCRYPTION_PASSPHRASE, value)
            editor.apply()
        }

    /** 批 8b-2：Google Drive 独立可选端到端加密口令（与 WebDAV 彻底隔离，传空串清除）。 */
    var googleDrivePassphrase: String?
        get() = prefs.getString(KEY_GOOGLE_PASSPHRASE, null)?.takeIf { it.isNotEmpty() }
        set(value) {
            val editor = prefs.edit()
            if (value.isNullOrEmpty()) editor.remove(KEY_GOOGLE_PASSPHRASE)
            else editor.putString(KEY_GOOGLE_PASSPHRASE, value)
            editor.apply()
        }

    /** Google OAuth 访问令牌（8b-2）；退出登录或 invalid_grant 时由 [clearGoogleDrive] 清除。 */
    var googleAccessToken: String?
        get() = prefs.getString(KEY_GOOGLE_TOKEN, null)?.takeIf { it.isNotEmpty() }
        set(value) {
            val editor = prefs.edit()
            if (value.isNullOrEmpty()) editor.remove(KEY_GOOGLE_TOKEN)
            else editor.putString(KEY_GOOGLE_TOKEN, value)
            editor.apply()
        }

    /** Google OAuth 刷新令牌（8b-2）；支持离线静默刷新访问令牌。 */
    var googleRefreshToken: String?
        get() = prefs.getString(KEY_GOOGLE_REFRESH_TOKEN, null)?.takeIf { it.isNotEmpty() }
        set(value) {
            val editor = prefs.edit()
            if (value.isNullOrEmpty()) editor.remove(KEY_GOOGLE_REFRESH_TOKEN)
            else editor.putString(KEY_GOOGLE_REFRESH_TOKEN, value)
            editor.apply()
        }

    /** Google OAuth 访问令牌过期时间戳（Epoch 毫秒，0 表示未知/已过期）。 */
    var googleTokenExpiresAtMs: Long
        get() = prefs.getLong(KEY_GOOGLE_EXPIRES_AT_MS, 0L)
        set(value) = prefs.edit().putLong(KEY_GOOGLE_EXPIRES_AT_MS, value).apply()

    /** 是否已持有可用的 Google Drive 授权会话（有刷新令牌或访问令牌）。 */
    fun hasGoogleDriveSession(): Boolean =
        !googleRefreshToken.isNullOrEmpty() || !googleAccessToken.isNullOrEmpty()

    /** 原子写入 Google OAuth 令牌三元组（保留既有 refresh_token 当服务端未轮换时）。 */
    fun saveGoogleTokens(accessToken: String, refreshToken: String?, expiresAtMs: Long) {
        val editor = prefs.edit()
            .putString(KEY_GOOGLE_TOKEN, accessToken)
            .putLong(KEY_GOOGLE_EXPIRES_AT_MS, expiresAtMs)
        if (!refreshToken.isNullOrEmpty()) {
            editor.putString(KEY_GOOGLE_REFRESH_TOKEN, refreshToken)
        }
        editor.apply()
    }

    /** 持久化挂起中的 OAuth PKCE 会话，避免浏览器授权期间系统回收进程导致回调校验失败。 */
    fun saveGoogleOAuthPending(state: String, codeVerifier: String, clientId: String, createdAtMs: Long) {
        prefs.edit()
            .putString(KEY_GOOGLE_OAUTH_STATE, state)
            .putString(KEY_GOOGLE_OAUTH_VERIFIER, codeVerifier)
            .putString(KEY_GOOGLE_OAUTH_CLIENT_ID, clientId)
            .putLong(KEY_GOOGLE_OAUTH_CREATED_AT, createdAtMs)
            .apply()
    }

    fun readGoogleOAuthPending(): GoogleOAuthPendingSession? {
        val state = prefs.getString(KEY_GOOGLE_OAUTH_STATE, null)?.takeIf { it.isNotEmpty() } ?: return null
        val verifier = prefs.getString(KEY_GOOGLE_OAUTH_VERIFIER, null)?.takeIf { it.isNotEmpty() } ?: return null
        val clientId = prefs.getString(KEY_GOOGLE_OAUTH_CLIENT_ID, null)?.takeIf { it.isNotEmpty() } ?: return null
        val createdAtMs = prefs.getLong(KEY_GOOGLE_OAUTH_CREATED_AT, 0L)
        return GoogleOAuthPendingSession(state, verifier, clientId, createdAtMs)
    }

    fun clearGoogleOAuthPending() {
        prefs.edit()
            .remove(KEY_GOOGLE_OAUTH_STATE)
            .remove(KEY_GOOGLE_OAUTH_VERIFIER)
            .remove(KEY_GOOGLE_OAUTH_CLIENT_ID)
            .remove(KEY_GOOGLE_OAUTH_CREATED_AT)
            .apply()
    }

    /**
     * P1-1 硬约束：仅清除 Google Drive 令牌与 OAuth 挂起态，
     * **绝不触碰** WebDAV 密码、WebDAV 加密口令与 Google Drive 加密口令。
     */
    fun clearGoogleDrive() {
        prefs.edit()
            .remove(KEY_GOOGLE_TOKEN)
            .remove(KEY_GOOGLE_REFRESH_TOKEN)
            .remove(KEY_GOOGLE_EXPIRES_AT_MS)
            .remove(KEY_GOOGLE_OAUTH_STATE)
            .remove(KEY_GOOGLE_OAUTH_VERIFIER)
            .remove(KEY_GOOGLE_OAUTH_CLIENT_ID)
            .remove(KEY_GOOGLE_OAUTH_CREATED_AT)
            .apply()
    }

    /** 清除全部机密（仅限全量重置，单端退出登录请用 [clearGoogleDrive]）。 */
    fun clear() {
        prefs.edit().clear().apply()
    }

    data class GoogleOAuthPendingSession(
        val state: String,
        val codeVerifier: String,
        val clientId: String,
        val createdAtMs: Long
    )

    private companion object {
        const val KEY_WEBDAV_PASSWORD = "webdav_password"
        const val KEY_ENCRYPTION_PASSPHRASE = "webdav_encryption_passphrase"
        const val KEY_GOOGLE_PASSPHRASE = "google_drive_encryption_passphrase"
        const val KEY_GOOGLE_TOKEN = "google_access_token"
        const val KEY_GOOGLE_REFRESH_TOKEN = "google_refresh_token"
        const val KEY_GOOGLE_EXPIRES_AT_MS = "google_token_expires_at_ms"
        const val KEY_GOOGLE_OAUTH_STATE = "google_oauth_pending_state"
        const val KEY_GOOGLE_OAUTH_VERIFIER = "google_oauth_pending_verifier"
        const val KEY_GOOGLE_OAUTH_CLIENT_ID = "google_oauth_pending_client_id"
        const val KEY_GOOGLE_OAUTH_CREATED_AT = "google_oauth_pending_created_at_ms"

        fun createEncryptedPrefs(context: Context): SharedPreferences {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            return EncryptedSharedPreferences.create(
                context,
                "sync_credentials",
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }
    }
}
