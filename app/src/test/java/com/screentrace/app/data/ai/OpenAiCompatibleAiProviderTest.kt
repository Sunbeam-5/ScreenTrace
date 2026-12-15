package com.screentrace.app.data.ai

import com.screentrace.app.contract.AppCategory
import com.screentrace.app.contract.AppUsage
import com.screentrace.app.contract.DailyPoint
import com.screentrace.app.contract.DayQuality
import com.screentrace.app.contract.PeriodSummaryCalculator
import com.screentrace.app.contract.PeriodType
import java.time.LocalDate
import kotlinx.coroutines.test.runTest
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
 * 批 14b / P2-4：验证 [AiSecurityPolicy] 与 [OpenAiCompatibleAiProvider]：
 * - 生产默认配置在发包前即阻断 `http://` 明文地址（0 次 HTTP 请求）；
 * - 拦截 302 重定向避免泄露 Bearer API Key；
 * - 清洗 `<think>` 与 `reasoning_content`-only 降级；
 * - 各种异常响应（401/403/404/429/500/坏 JSON）不回显密钥。
 */
class OpenAiCompatibleAiProviderTest {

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

    private fun samplePayload(): AiPromptPayload {
        val period = PeriodSummaryCalculator.build(
            type = PeriodType.WEEK,
            today = LocalDate.of(2026, 12, 16),
            trend = listOf(
                DailyPoint(LocalDate.of(2026, 12, 14), 120, recorded = true, dayQuality = DayQuality.EXACT),
                DailyPoint(LocalDate.of(2026, 12, 15), 150, recorded = true, dayQuality = DayQuality.EXACT)
            ),
            previousSummary = null,
            apps = listOf(AppUsage(LocalDate.of(2026, 12, 15), "pkg.a", "应用A", 90, 5, AppCategory.TOOLS)),
            hours = emptyList()
        )
        return AiPromptBuilder.buildPrompt(period, includeAppNames = false)
    }

    @Test
    fun `security policy enforces https and normalizes chat completions path`() {
        assertEquals(
            AiTransportSecurity.HTTPS,
            assessAiEndpointSecurity("https://api.openai.com/v1").security
        )
        assertEquals(
            AiTransportSecurity.HTTP_PLAINTEXT,
            assessAiEndpointSecurity("http://api.openai.com/v1").security
        )
        assertTrue(assessAiEndpointSecurity("http://api.openai.com/v1").isPlaintext)
        assertEquals(
            AiTransportSecurity.INVALID,
            assessAiEndpointSecurity("ftp://example.com").security
        )
        assertEquals(
            "https://api.openai.com/v1/chat/completions",
            resolveChatCompletionsUrl("https://api.openai.com/v1/")
        )
        assertEquals(
            "https://api.openai.com/v1/chat/completions",
            resolveChatCompletionsUrl("https://api.openai.com/v1/chat/completions")
        )
        assertNull(resolveChatCompletionsUrl("not a url"))
    }

    @Test
    fun `production provider blocks http plaintext before making network request`() = runTest {
        val prodProvider = OpenAiCompatibleAiProvider()
        val httpUrl = server.url("/v1").toString()
        assertTrue(httpUrl.startsWith("http://"))

        val result = prodProvider.summarize(
            config = AiRequestConfig(httpUrl, "gpt-4o-mini", "sk-secret-key"),
            prompt = samplePayload()
        )

        assertTrue(result is AiResult.Error)
        assertTrue((result as AiResult.Error).message.contains("HTTPS"))
        assertFalse(result.message.contains("sk-secret-key"))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `summarize strips think tags and sends bearer token`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "choices": [
                        {
                          "message": {
                            "role": "assistant",
                            "content": "<think>hidden reasoning</think>\n1. 日均较稳定。\n2. 夜间偏低。"
                          }
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )
        val provider = OpenAiCompatibleAiProvider(
            client = OpenAiCompatibleAiProvider.defaultClient(),
            allowInsecureForTest = true
        )

        val result = provider.summarize(
            config = AiRequestConfig(server.url("/v1").toString(), "deepseek-chat", "sk-test-token-123"),
            prompt = samplePayload()
        )

        assertTrue(result is AiResult.Ok)
        assertEquals("1. 日均较稳定。\n2. 夜间偏低。", (result as AiResult.Ok).value)

        val req = server.takeRequest()
        assertEquals("/v1/chat/completions", req.path)
        assertEquals("Bearer sk-test-token-123", req.getHeader("Authorization"))
    }

    @Test
    fun `summarize handles reasoning_content only fallback and array content parts`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "choices": [
                        {
                          "message": {
                            "role": "assistant",
                            "content": "",
                            "reasoning_content": "思考链路占用完所有输出长度"
                          }
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "choices": [
                        {
                          "message": {
                            "role": "assistant",
                            "content": [
                              {"type": "text", "text": "<reasoning>draft</reasoning>第一条建议。"}
                            ]
                          }
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )
        val provider = OpenAiCompatibleAiProvider(
            client = OpenAiCompatibleAiProvider.defaultClient(),
            allowInsecureForTest = true
        )
        val config = AiRequestConfig(server.url("/v1").toString(), "deepseek-r1", "sk-key")

        val fallbackRes = provider.summarize(config, samplePayload())
        assertTrue(fallbackRes is AiResult.Error)
        assertEquals(AiResponseSanitizer.REASONING_ONLY_MESSAGE, (fallbackRes as AiResult.Error).message)

        val partsRes = provider.summarize(config, samplePayload())
        assertTrue(partsRes is AiResult.Ok)
        assertEquals("第一条建议。", (partsRes as AiResult.Ok).value)
    }

    @Test
    fun `blocks http redirects without following`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(302)
                .addHeader("Location", server.url("/redirected").toString())
        )
        val provider = OpenAiCompatibleAiProvider(
            client = OpenAiCompatibleAiProvider.defaultClient(),
            allowInsecureForTest = true
        )

        val result = provider.testConnection(
            AiRequestConfig(server.url("/v1").toString(), "gpt-4o-mini", "sk-no-leak")
        )

        assertTrue(result is AiResult.Error)
        assertTrue((result as AiResult.Error).message.contains("重定向"))
        assertFalse(result.message.contains("sk-no-leak"))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `maps http errors and malformed json cleanly without leaking api key`() = runTest {
        val codes = listOf(401, 403, 404, 429, 502)
        val provider = OpenAiCompatibleAiProvider(
            client = OpenAiCompatibleAiProvider.defaultClient(),
            allowInsecureForTest = true
        )
        val secretKey = "sk-ultra-secret-xyz"
        val config = AiRequestConfig(server.url("/v1").toString(), "gpt-4o-mini", secretKey)

        codes.forEach { code ->
            server.enqueue(MockResponse().setResponseCode(code).setBody("""{"error":"bad"}"""))
            val res = provider.summarize(config, samplePayload())
            assertTrue("Expected Error for HTTP $code", res is AiResult.Error)
            val msg = (res as AiResult.Error).message
            assertTrue("Expected HTTP hint for $code in '$msg'", msg.contains(code.toString()))
            assertFalse("Secret leaked on HTTP $code", msg.contains(secretKey))
        }

        server.enqueue(MockResponse().setResponseCode(200).setBody("not-json"))
        val badJson = provider.testConnection(config)
        assertTrue(badJson is AiResult.Error)
        assertTrue((badJson as AiResult.Error).message.contains("JSON"))
        assertFalse(badJson.message.contains(secretKey))
    }

    @Test
    fun `handles nested object text parts and rejects oversized response body cleanly`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "choices": [
                        {
                          "message": {
                            "role": "assistant",
                            "content": [
                              {"type": "text", "text": {"value": "嵌套文本结论。"}},
                              {"type": "image_url", "text": {"other": 123}}
                            ]
                          }
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )
        val oversized = "a".repeat(OpenAiCompatibleAiProvider.MAX_RESPONSE_BYTES.toInt() + 64)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"choices":[{"message":{"content":"$oversized"}}]}""")
        )
        val provider = OpenAiCompatibleAiProvider(
            client = OpenAiCompatibleAiProvider.defaultClient(),
            allowInsecureForTest = true
        )
        val config = AiRequestConfig(server.url("/v1").toString(), "gpt-4o-mini", "sk-key")

        val nestedRes = provider.summarize(config, samplePayload())
        assertTrue(nestedRes is AiResult.Ok)
        assertEquals("嵌套文本结论。", (nestedRes as AiResult.Ok).value)

        val oversizedRes = provider.summarize(config, samplePayload())
        assertTrue(oversizedRes is AiResult.Error)
        assertTrue((oversizedRes as AiResult.Error).message.contains("过大"))
    }
}
