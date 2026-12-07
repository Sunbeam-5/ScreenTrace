package com.screentrace.app.data

import com.screentrace.app.data.parse.UsageDumpParser
import com.screentrace.app.data.sync.SyncFailure
import com.screentrace.app.data.sync.SyncResult
import com.screentrace.app.data.sync.WebDavConfig
import com.screentrace.app.data.sync.WebDavProvider
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 发版前质量加固（Claude 评审 #1～#6）专项回归测试：
 * - M-H1（#1）：WebDAV PUT/DELETE 收到 405/409/301 绝不误报成功，仅 MKCOL 放行 405/409；
 * - M-H2（#6）：UsageDumpParser.durMs 遇到单个损坏 token 跳过该行，不导致整次拉取崩溃。
 */
class Pre14fHardeningTest {

    private lateinit var server: MockWebServer
    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun testProvider(): WebDavProvider = WebDavProvider(
        config = {
            WebDavConfig(
                baseUrl = server.url("/dav/").toString(),
                username = "u",
                password = "p",
                remoteDir = "/screentrace/"
            )
        },
        allowInsecureHttpForTests = true
    )

    @Test
    fun `M-H1 WebDAV PUT收到405或409或301必须报错绝不误报成功`() = runBlocking {
        val provider = testProvider()

        // PUT -> 405（MKCOL 返回 405 已存在，随后 PUT 返回 405 只读目录）
        server.enqueue(MockResponse().setResponseCode(405))
        server.enqueue(MockResponse().setResponseCode(405))
        val res405 = provider.upload("manual.json", "{}".toByteArray())
        assertTrue("PUT 405 必须返回 Err 而非假成功", res405 is SyncResult.Err)

        // PUT -> 409（目录缺失/冲突）
        server.enqueue(MockResponse().setResponseCode(409))
        server.enqueue(MockResponse().setResponseCode(409))
        val res409 = provider.upload("manual.json", "{}".toByteArray())
        assertTrue("PUT 409 必须返回 Err 而非假成功", res409 is SyncResult.Err)

        // PUT -> 301 重定向必须直接报 FORMAT 错误，不得跟随转为无 body GET
        server.enqueue(MockResponse().setResponseCode(201))
        server.enqueue(MockResponse().setResponseCode(301).addHeader("Location", server.url("/dav/other/").toString()))
        val res301 = provider.upload("manual.json", "{}".toByteArray())
        assertTrue("PUT 301 必须返回 Err", res301 is SyncResult.Err)
        assertEquals(SyncFailure.FORMAT, (res301 as SyncResult.Err).kind)

        // PUT -> 201 正常成功
        server.enqueue(MockResponse().setResponseCode(405)) // MKCOL 已存在放行
        server.enqueue(MockResponse().setResponseCode(201))
        val res201 = provider.upload("manual.json", "{}".toByteArray())
        assertTrue("MKCOL 405 + PUT 201 应返回 Ok", res201 is SyncResult.Ok)
    }

    @Test
    fun `M-H1 WebDAV DELETE收到405或409报错_404与204幂等成功`() = runBlocking {
        val provider = testProvider()

        server.enqueue(MockResponse().setResponseCode(405))
        assertTrue("DELETE 405 必须返回 Err", provider.delete("old.json") is SyncResult.Err)

        server.enqueue(MockResponse().setResponseCode(409))
        assertTrue("DELETE 409 必须返回 Err", provider.delete("old.json") is SyncResult.Err)

        server.enqueue(MockResponse().setResponseCode(404))
        assertTrue("DELETE 404 幂等返回 Ok", provider.delete("old.json") is SyncResult.Ok)

        server.enqueue(MockResponse().setResponseCode(204))
        assertTrue("DELETE 204 返回 Ok", provider.delete("old.json") is SyncResult.Ok)
    }

    @Test
    fun `M-H2 UsageDumpParser遇到单个损坏totalTimeUsed不炸整次拉取`() {
        val day = LocalDate.of(2026, 12, 1)
        val human = buildString {
            appendLine("user=0")
            appendLine("  In-memory daily stats")
            appendLine("  timeRange=\"2026/12/01 08:00 – 2026/12/01 10:00\"")
            appendLine("    packages")
            appendLine("      package=com.broken.app totalTimeUsed=\"99:99:99:99\" lastTimeUsed=\"2026-12-01 09:00:00\" appLaunchCount=1")
            appendLine("      package=com.good.app totalTimeUsed=\"15:00\" lastTimeUsed=\"2026-12-01 09:30:00\" appLaunchCount=2")
            appendLine("  In-memory weekly stats")
        }
        val res = UsageDumpParser.parse("", human, zone, today = day)
        assertTrue("坏 token 行应被跳过", res.appUsage.none { it.pkg == "com.broken.app" })
        val good = res.appUsage.single { it.pkg == "com.good.app" }
        assertEquals(15 * 60_000L, good.totalMs)
        assertEquals(2, good.launches)
    }
}
