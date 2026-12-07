package com.screentrace.app.data.sync

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * TD-08 + 质量加固 #2：WebDAV 强制 HTTPS 边界单测。
 */
class WebDavSecurityPolicyTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `M_TD2_仅放行HTTPS_HTTP明文与非法scheme均标记并提示拒绝`() {
        val https = assessWebDavSecurity("https://dav.jianguoyun.com/dav/")
        assertEquals(WebDavTransportSecurity.HTTPS, https.security)
        assertFalse(https.isPlaintext)
        assertNull(https.warningMessage)

        val http = assessWebDavSecurity("http://192.168.1.2:8080/dav/")
        assertEquals(WebDavTransportSecurity.HTTP_PLAINTEXT, http.security)
        assertTrue("http:// 必须标记明文传输", http.isPlaintext)
        assertNotNull(http.warningMessage)
        assertTrue(http.warningMessage!!.contains("HTTPS"))

        val invalid = assessWebDavSecurity("ftp://192.168.1.2/dav/")
        assertEquals(WebDavTransportSecurity.INVALID, invalid.security)
        assertFalse(invalid.isPlaintext)
        assertNotNull(invalid.warningMessage)
    }

    @Test
    fun `WebDavProvider默认严格拦截http明文请求不发包`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(207))
        val provider = WebDavProvider(
            config = {
                WebDavConfig(
                    baseUrl = server.url("/dav/").toString(), // MockWebServer 默认 http://
                    username = "nas",
                    password = "secret",
                    remoteDir = "/screen-time/"
                )
            }
        )
        val res = provider.testConnection()
        assertTrue("生产默认配置必须拦截 http:// 明文请求", res is SyncResult.Err)
        assertEquals(SyncFailure.FORMAT, (res as SyncResult.Err).kind)
        assertEquals("拦截后绝不应向远端发送任何 HTTP 请求", 0, server.requestCount)
    }
}
