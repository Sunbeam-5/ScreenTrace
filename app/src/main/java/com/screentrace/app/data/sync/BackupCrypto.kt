package com.screentrace.app.data.sync

import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * 批 14f（v2 加固）：WebDAV 云端备份可选口令端到端加密封装。
 *
 * - 不修改 Room v12 与备份 `schemaVersion = 7`；加密封装位于备份 JSON 传输外层。
 * - 默认采用 OWASP 推荐的 `PBKDF2WithHmacSHA256`（600,000 次迭代）+ `AES/GCM/NoPadding`
 *   （256-bit 密钥，128-bit 认证标签，16B 随机盐，12B 随机 IV），并将封装头元数据
 *   （版本、KDF、迭代次数、加密算法）纳入 GCM AAD 认证，防封装头篡改。
 * - 最低口令策略：拒绝空白与少于 [MIN_PASSPHRASE_LENGTH]（8 位）的弱口令。
 * - 向后兼容：解密范围覆盖 `[MIN_ITERATIONS]..[MAX_ITERATIONS]`（含历史 120,000 次密文）；
 *   非加密封装返回 [DecryptResult.Plaintext] 透传。
 * - 手动构建 `JsonObject`，不引入 `@Serializable` 类，零 Release R8 混淆风险。
 */
object BackupCrypto {

    const val ENVELOPE_VERSION = 1
    const val DEFAULT_ITERATIONS = 600_000
    const val MIN_ITERATIONS = 10_000
    const val MAX_ITERATIONS = 1_000_000
    const val MIN_PASSPHRASE_LENGTH = 8

    private const val KDF_ALGO = "PBKDF2WithHmacSHA256"
    private const val CIPHER_ALGO = "AES/GCM/NoPadding"
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val KEY_BITS = 256
    private const val GCM_TAG_BITS = 128
    private const val GCM_TAG_BYTES = GCM_TAG_BITS / 8

    private const val FIELD_VERSION = "screentraceEncrypted"
    private const val FIELD_KDF = "kdf"
    private const val FIELD_ITERATIONS = "iterations"
    private const val FIELD_CIPHER = "cipher"
    private const val FIELD_SALT = "saltB64"
    private const val FIELD_IV = "ivB64"
    private const val FIELD_CIPHERTEXT = "ciphertextB64"

    private val secureRandom = SecureRandom()
    private val json = Json { ignoreUnknownKeys = true }

    sealed interface DecryptResult {
        /** 远端内容为未加密明文备份，直接交由 BackupCodec 解码。 */
        data class Plaintext(val bytes: ByteArray) : DecryptResult

        /** 已成功使用口令解密为明文备份 UTF-8 字节。 */
        data class Decrypted(val bytes: ByteArray) : DecryptResult

        /** 远端内容已加密，但本地尚未配置加密口令。 */
        object MissingPassphrase : DecryptResult

        /** 口令错误、密文或封装头被篡改、或封装格式不合法。 */
        data class Failed(val reason: String) : DecryptResult
    }

    /**
     * 校验用户输入的加密口令强度；合法返回 null，不合法返回中文提示。
     */
    fun validatePassphrase(passphrase: String): String? = when {
        passphrase.isBlank() -> "加密口令不能为空或仅包含空白字符"
        passphrase.length < MIN_PASSPHRASE_LENGTH -> "加密口令至少需要 $MIN_PASSPHRASE_LENGTH 位字符"
        else -> null
    }

    /** 使用用户口令将明文 UTF-8 备份封装为带 AAD 认证的加密 JSON。 */
    fun encrypt(
        plaintext: ByteArray,
        passphrase: String,
        iterations: Int = DEFAULT_ITERATIONS
    ): ByteArray {
        val err = validatePassphrase(passphrase)
        require(err == null) { err ?: "加密口令不合法" }
        require(iterations in MIN_ITERATIONS..MAX_ITERATIONS) {
            "PBKDF2 迭代次数超出允许范围（$MIN_ITERATIONS..$MAX_ITERATIONS）"
        }
        val salt = ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { secureRandom.nextBytes(it) }
        val key = deriveKey(passphrase, salt, iterations)
        val cipher = Cipher.getInstance(CIPHER_ALGO)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(buildAad(ENVELOPE_VERSION, KDF_ALGO, iterations, CIPHER_ALGO))
        val ciphertext = cipher.doFinal(plaintext)

        val encoder = Base64.getEncoder()
        val envelope = buildJsonObject {
            put(FIELD_VERSION, ENVELOPE_VERSION)
            put(FIELD_KDF, KDF_ALGO)
            put(FIELD_ITERATIONS, iterations)
            put(FIELD_CIPHER, CIPHER_ALGO)
            put(FIELD_SALT, encoder.encodeToString(salt))
            put(FIELD_IV, encoder.encodeToString(iv))
            put(FIELD_CIPHERTEXT, encoder.encodeToString(ciphertext))
        }
        return envelope.toString().toByteArray(Charsets.UTF_8)
    }

    /** 快速判断字节内容是否为屏迹加密封装。 */
    fun isEncryptedEnvelope(bytes: ByteArray): Boolean = parseEnvelope(bytes) != null

    /**
     * 解密远端字节：
     * - 非加密封装 → [DecryptResult.Plaintext]（向后兼容历史明文备份）
     * - 加密封装但无口令 → [DecryptResult.MissingPassphrase]
     * - 加密封装 + 完整头校验 + AAD + 正确口令 → [DecryptResult.Decrypted]
     * - 口令错 / 头或密文被篡改 / 参数异常 → [DecryptResult.Failed]
     */
    fun decrypt(bytes: ByteArray, passphrase: String?): DecryptResult {
        val obj = parseEnvelope(bytes) ?: return DecryptResult.Plaintext(bytes)
        val version = (obj[FIELD_VERSION] as? JsonPrimitive)?.intOrNull
        if (version != ENVELOPE_VERSION) {
            return DecryptResult.Failed("不支持的云端加密版本（v${version ?: "?"}）")
        }
        val kdf = (obj[FIELD_KDF] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (kdf != KDF_ALGO) {
            return DecryptResult.Failed("不支持的密钥派生算法（${kdf ?: "缺失"}）")
        }
        val cipherName = (obj[FIELD_CIPHER] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (cipherName != CIPHER_ALGO) {
            return DecryptResult.Failed("不支持的加密算法（${cipherName ?: "缺失"}）")
        }
        val iterations = (obj[FIELD_ITERATIONS] as? JsonPrimitive)?.intOrNull
            ?.takeIf { it in MIN_ITERATIONS..MAX_ITERATIONS }
            ?: return DecryptResult.Failed("加密备份参数异常（迭代次数无效）")
        if (passphrase.isNullOrEmpty()) {
            return DecryptResult.MissingPassphrase
        }
        val saltB64 = (obj[FIELD_SALT] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: return DecryptResult.Failed("加密备份缺少盐值字段")
        val ivB64 = (obj[FIELD_IV] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: return DecryptResult.Failed("加密备份缺少 IV 字段")
        val cipherB64 = (obj[FIELD_CIPHERTEXT] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: return DecryptResult.Failed("加密备份缺少密文字段")

        return try {
            val decoder = Base64.getDecoder()
            val salt = decoder.decode(saltB64)
            val iv = decoder.decode(ivB64)
            val ciphertext = decoder.decode(cipherB64)
            if (salt.size != SALT_BYTES || iv.size != IV_BYTES || ciphertext.size <= GCM_TAG_BYTES) {
                return DecryptResult.Failed("加密备份结构损坏")
            }
            val key = deriveKey(passphrase, salt, iterations)
            val cipher = Cipher.getInstance(CIPHER_ALGO)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(buildAad(version, kdf, iterations, cipherName))
            DecryptResult.Decrypted(cipher.doFinal(ciphertext))
        } catch (_: AEADBadTagException) {
            DecryptResult.Failed("解密失败：加密口令不正确或远端文件已损坏")
        } catch (_: IllegalArgumentException) {
            DecryptResult.Failed("加密备份编码损坏")
        } catch (e: GeneralSecurityException) {
            DecryptResult.Failed("解密失败：${e.message ?: "安全校验未通过"}")
        }
    }

    private fun buildAad(version: Int, kdf: String, iterations: Int, cipher: String): ByteArray =
        "screentrace-backup-v$version|$kdf|$iterations|$cipher".toByteArray(Charsets.UTF_8)

    private fun parseEnvelope(bytes: ByteArray): JsonObject? {
        if (bytes.isEmpty()) return null
        val text = runCatching { bytes.toString(Charsets.UTF_8) }.getOrNull() ?: return null
        val trimmed = text.trimStart()
        if (!trimmed.startsWith("{") || !trimmed.contains(FIELD_VERSION)) return null
        val element = runCatching { json.parseToJsonElement(trimmed) }.getOrNull() ?: return null
        val obj = element as? JsonObject ?: return null
        return if (FIELD_VERSION in obj) obj else null
    }

    private fun deriveKey(passphrase: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, iterations, KEY_BITS)
        return try {
            val factory = SecretKeyFactory.getInstance(KDF_ALGO)
            SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
        } finally {
            spec.clearPassword()
        }
    }
}
