package com.screentrace.app.data.sync

import android.content.SharedPreferences
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 批 8b-2（P1-1 #1 & #3）：GoogleDriveTokenManager 互斥单飞刷新、60s 缓冲过期判定、
 * `state` 防 CSRF 校验与 `invalid_grant` 仅清 Google Drive 凭据（绝不动 WebDAV）单测。
 */
class GoogleDriveTokenManagerTest {

    private lateinit var server: MockWebServer
    private lateinit var prefs: InMemorySharedPreferences
    private lateinit var credentials: SyncCredentials
    private var nowMs: Long = 1_700_000_000_000L

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        prefs = InMemorySharedPreferences()
        credentials = SyncCredentials(prefs)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun newManager(clientId: String = "12345.apps.googleusercontent.com"): GoogleDriveTokenManager {
        val oauthClient = GoogleDriveOAuthClient(
            tokenEndpoint = server.url("/token").toString(),
            revokeEndpoint = server.url("/revoke").toString(),
            allowInsecureHttpForTests = true
        )
        return GoogleDriveTokenManager(
            credentials = credentials,
            clientIdProvider = { clientId },
            oauthClient = oauthClient,
            clockMs = { nowMs }
        )
    }

    @Test
    fun `有效期内命中缓存不发网络请求 60秒缓冲内自动刷新`() = runBlocking {
        val manager = newManager()
        credentials.saveGoogleTokens("tok-1", "ref-1", nowMs + 120_000L)

        // 还有 120s，大于 60s 缓冲 → 直接命中缓存
        val cached = manager.getValidAccessToken()
        assertTrue(cached is GoogleDriveTokenManager.TokenResult.Ok)
        assertEquals("tok-1", (cached as GoogleDriveTokenManager.TokenResult.Ok).accessToken)
        assertEquals(0, server.requestCount)

        // 推进 70s（仅剩 50s <= 60s 缓冲）→ 触发刷新
        nowMs += 70_000L
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"access_token":"tok-2","expires_in":3600}""")
        )
        val refreshed = manager.getValidAccessToken()
        assertTrue(refreshed is GoogleDriveTokenManager.TokenResult.Ok)
        assertEquals("tok-2", (refreshed as GoogleDriveTokenManager.TokenResult.Ok).accessToken)
        assertEquals(1, server.requestCount)
        assertEquals("ref-1", credentials.googleRefreshToken)
    }

    @Test
    fun `并发过期刷新走Mutex单飞仅发一次HTTP请求`() = runBlocking {
        val manager = newManager()
        credentials.saveGoogleTokens("expired-tok", "ref-concurrent", nowMs - 1_000L)

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBodyDelay(80, java.util.concurrent.TimeUnit.MILLISECONDS)
                .setBody("""{"access_token":"fresh-tok","expires_in":3600}""")
        )

        val results = (1..6).map {
            async { manager.getValidAccessToken() }
        }.awaitAll()

        assertEquals(1, server.requestCount)
        results.forEach { res ->
            assertTrue(res is GoogleDriveTokenManager.TokenResult.Ok)
            assertEquals("fresh-tok", (res as GoogleDriveTokenManager.TokenResult.Ok).accessToken)
        }
    }

    @Test
    fun `M_GD_2_invalid_grant仅清除GoogleDrive令牌绝不触碰WebDAV凭据`() = runBlocking {
        val manager = newManager()
        credentials.webdavPassword = "webdav-secret-password"
        credentials.encryptionPassphrase = "webdav-e2ee-passphrase"
        credentials.googleDrivePassphrase = "gdrive-e2ee-passphrase"
        credentials.saveGoogleTokens("old-tok", "revoked-ref", nowMs - 1_000L)

        server.enqueue(
            MockResponse()
                .setResponseCode(400)
                .setBody("""{"error":"invalid_grant","error_description":"Token has been expired or revoked."}""")
        )

        val res = manager.getValidAccessToken()
        assertTrue(res is GoogleDriveTokenManager.TokenResult.Err)
        assertEquals(SyncFailure.AUTH, (res as GoogleDriveTokenManager.TokenResult.Err).failure)

        // Google Drive OAuth 令牌已清除
        assertNull(credentials.googleAccessToken)
        assertNull(credentials.googleRefreshToken)
        assertFalse(credentials.hasGoogleDriveSession())

        // WebDAV 凭据与独立加密口令完好无损
        assertEquals("webdav-secret-password", credentials.webdavPassword)
        assertEquals("webdav-e2ee-passphrase", credentials.encryptionPassphrase)
        assertEquals("gdrive-e2ee-passphrase", credentials.googleDrivePassphrase)
    }

    @Test
    fun `M_GD_1_completeAuthorization拦截state篡改与非法URI且不破坏挂起会话`() = runBlocking {
        val manager = newManager()
        val started = manager.prepareAuthorization("12345.apps.googleusercontent.com")
        assertTrue(started is GoogleDriveTokenManager.AuthStartResult.Ready)
        val pending = credentials.readGoogleOAuthPending()!!

        // 1. P1-1：外部应用注入非法 URI 不得销毁合法 pending 会话
        val invalid = manager.completeAuthorization("com.screentrace.app:/wrongpath?code=x&state=y")
        assertTrue(invalid is GoogleDriveTokenManager.AuthCompleteResult.Failed)
        assertEquals(0, server.requestCount)
        assertEquals(pending.state, credentials.readGoogleOAuthPending()?.state)

        // 2. P1-1：伪造 state 必须被拦截、不发换票请求，且保留合法 pending 会话
        val tampered = manager.completeAuthorization(
            "com.screentrace.app:/oauth2redirect?code=abc&state=forged-state"
        )
        assertTrue(tampered is GoogleDriveTokenManager.AuthCompleteResult.Failed)
        assertEquals(0, server.requestCount)
        assertEquals(pending.state, credentials.readGoogleOAuthPending()?.state)

        // 3. 随后真正的合法回调到达（同一 pending，无需重新发起登录）→ 正常换票并消费 pending
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"access_token":"new-acc","refresh_token":"new-ref","expires_in":3600}""")
        )
        val ok = manager.completeAuthorization(
            "com.screentrace.app:/oauth2redirect?code=good-code&state=${pending.state}"
        )
        assertTrue(ok is GoogleDriveTokenManager.AuthCompleteResult.Ok)
        assertEquals("new-acc", credentials.googleAccessToken)
        assertEquals("new-ref", credentials.googleRefreshToken)
        assertNull(credentials.readGoogleOAuthPending())
    }

    @Test
    fun `P1_2_晚到的401携带旧failedToken直接复用新令牌不重复请求刷新端点`() = runBlocking {
        val manager = newManager()
        credentials.saveGoogleTokens("tok-old", "ref-1", nowMs + 3_600_000L)

        // 协程 A 收到 tok-old 的 401 并完成刷新 → 写入 tok-new
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"access_token":"tok-new","expires_in":3600}""")
        )
        val first = manager.getValidAccessToken(forceRefresh = true, failedToken = "tok-old")
        assertTrue(first is GoogleDriveTokenManager.TokenResult.Ok)
        assertEquals("tok-new", (first as GoogleDriveTokenManager.TokenResult.Ok).accessToken)
        assertEquals(1, server.requestCount)

        // 协程 B 稍晚因同一个 tok-old 收到 401 → 携带 failedToken="tok-old" 应直接复用 tok-new，不再请求 /token
        val second = manager.getValidAccessToken(forceRefresh = true, failedToken = "tok-old")
        assertTrue(second is GoogleDriveTokenManager.TokenResult.Ok)
        assertEquals("tok-new", (second as GoogleDriveTokenManager.TokenResult.Ok).accessToken)
        assertEquals(1, server.requestCount)
    }
}

/** 纯 JVM 内存 SharedPreferences 替身，供令牌与凭据隔离单测复用。 */
internal class InMemorySharedPreferences : SharedPreferences {
    private val map = LinkedHashMap<String, Any?>()

    override fun getAll(): MutableMap<String, *> = LinkedHashMap(map)
    override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        (map[key] as? Set<String>)?.toMutableSet() ?: defValues
    override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
    override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
    override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
    override fun contains(key: String?): Boolean = map.containsKey(key)

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val pending = LinkedHashMap<String, Any?>()
        private val removals = HashSet<String>()
        private var clearAll = false

        override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
        override fun putStringSet(key: String?, values: MutableSet<String>?) =
            apply { if (key != null) pending[key] = values?.toSet() }
        override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
        override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
        override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
        override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
        override fun remove(key: String?) = apply { if (key != null) removals += key }
        override fun clear() = apply { clearAll = true }

        override fun commit(): Boolean {
            if (clearAll) map.clear()
            removals.forEach { map.remove(it) }
            pending.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
            return true
        }

        override fun apply() {
            commit()
        }
    }

    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
}
