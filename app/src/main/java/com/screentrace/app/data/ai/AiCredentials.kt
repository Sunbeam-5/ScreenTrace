package com.screentrace.app.data.ai

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * 批 14b（§5.11）：AI API Key 持久化接口，便于单测注入内存实现而不触发 AndroidKeyStore。
 */
interface AiKeyStore {
    var apiKey: String?
    fun hasApiKey(): Boolean
    fun clear()
}

/**
 * §5.11 / §7-28：AI API Key 仅存 EncryptedSharedPreferences，
 * 严禁写入 Room、DataStore、日志、异常文案或备份 JSON。
 */
class AiCredentials(context: Context) : AiKeyStore {

    private val prefs: SharedPreferences = run {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "ai_credentials",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    override var apiKey: String?
        get() = prefs.getString(KEY_API_KEY, null)?.takeIf { it.isNotBlank() }
        set(value) {
            val clean = value?.trim()
            val editor = prefs.edit()
            if (clean.isNullOrEmpty()) editor.remove(KEY_API_KEY) else editor.putString(KEY_API_KEY, clean)
            editor.apply()
        }

    override fun hasApiKey(): Boolean = !apiKey.isNullOrBlank()

    override fun clear() {
        prefs.edit().clear().apply()
    }

    private companion object {
        const val KEY_API_KEY = "ai_api_key"
    }
}
