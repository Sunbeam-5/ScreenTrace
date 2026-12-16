package com.screentrace.app.data.ai

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * 批 14b / AI 2.0（§5.11）：AI API Key 持久化接口，支持多服务商配置档按 [profileId] 隔离存储，
 * 同时兼容历史单一密钥接口与单测内存假实现。
 */
interface AiKeyStore {
    var apiKey: String?
    fun hasApiKey(): Boolean
    fun clear()

    fun getApiKey(profileId: String): String? = apiKey
    fun setApiKey(profileId: String, value: String?) {
        apiKey = value
    }
    fun hasApiKey(profileId: String): Boolean = !getApiKey(profileId).isNullOrBlank()
    fun clear(profileId: String) {
        setApiKey(profileId, null)
    }
    fun savedProfileIds(): Set<String> = emptySet()
    fun migrateLegacyKeyTo(profileId: String): Boolean = false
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

    override fun getApiKey(profileId: String): String? {
        val scoped = prefs.getString(profileKey(profileId), null)?.takeIf { it.isNotBlank() }
        if (scoped != null) return scoped
        return if (shouldUseLegacyFallback(profileId)) apiKey else null
    }

    override fun setApiKey(profileId: String, value: String?) {
        val clean = value?.trim()
        val key = profileKey(profileId)
        val editor = prefs.edit()
        if (clean.isNullOrEmpty()) {
            editor.remove(key)
            if (shouldUseLegacyFallback(profileId)) {
                editor.remove(KEY_API_KEY)
            }
        } else {
            editor.putString(key, clean)
        }
        editor.apply()
    }

    override fun hasApiKey(profileId: String): Boolean = !getApiKey(profileId).isNullOrBlank()

    override fun clear(profileId: String) {
        val editor = prefs.edit()
        editor.remove(profileKey(profileId))
        if (shouldUseLegacyFallback(profileId)) {
            editor.remove(KEY_API_KEY)
        }
        editor.apply()
    }

    override fun savedProfileIds(): Set<String> {
        val out = LinkedHashSet<String>()
        prefs.all.forEach { (k, v) ->
            if (k.startsWith(KEY_PREFIX) && v is String && v.isNotBlank()) {
                out.add(k.removePrefix(KEY_PREFIX))
            }
        }
        if (hasApiKey()) {
            out.add(AiProviderPreset.CUSTOM.id)
        }
        return out
    }

    override fun migrateLegacyKeyTo(profileId: String): Boolean {
        val legacy = apiKey ?: return false
        val targetKey = profileKey(profileId)
        val existing = prefs.getString(targetKey, null)?.takeIf { it.isNotBlank() }
        val editor = prefs.edit()
        if (existing == null) {
            editor.putString(targetKey, legacy)
        }
        editor.remove(KEY_API_KEY)
        editor.apply()
        return existing == null
    }

    private fun shouldUseLegacyFallback(profileId: String): Boolean =
        hasApiKey() && profileId == AiProviderPreset.CUSTOM.id

    private fun profileKey(profileId: String): String = "$KEY_PREFIX${profileId.trim().lowercase()}"

    private companion object {
        const val KEY_API_KEY = "ai_api_key"
        const val KEY_PREFIX = "ai_api_key_"
    }
}
