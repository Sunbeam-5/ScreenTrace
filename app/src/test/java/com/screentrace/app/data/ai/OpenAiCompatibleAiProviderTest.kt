package com.screentrace.app.data.ai

import com.screentrace.app.contract.AppCategory
import com.screentrace.app.contract.AppUsage
import com.screentrace.app.contract.DailyPoint
import com.screentrace.app.contract.DayQuality
import com.screentrace.app.contract.PeriodSummaryCalculator
import com.screentrace.app.contract.PeriodType
import java.time.LocalDate
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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

    @Test
    fun `openai summarizeStream emits SSE deltas merges reasoning and fetches sorted models`() = runTest {
        val sseBody = """
            data: {"choices":[{"delta":{"reasoning_content":"先算均值，"}}]}

            data: {"choices":[{"delta":{"reasoning_content":"再看夜间。","content":"<thi"}}]}

            data: {"choices":[{"delta":{"content":"nk>内部标签</think>### 核心观察\n"}}]}

            data: {"choices":[{"delta":{"content":"- 日均稳定。"}}]}

            data: [DONE]

        """.trimIndent()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream")
                .setBody(sseBody)
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"data":[{"id":"gpt-4o"},{"id":"deepseek-chat"},{"id":"gpt-4o"}]}""")
        )
        val provider = OpenAiCompatibleAiProvider(
            client = OpenAiCompatibleAiProvider.defaultClient(),
            allowInsecureForTest = true
        )
        val config = AiRequestConfig(server.url("/v1").toString(), "deepseek-reasoner", "sk-sse-123")

        val deltas = mutableListOf<AiStreamDelta>()
        val streamRes = provider.summarizeStream(config, samplePayload()) { deltas += it }
        assertTrue(streamRes is AiResult.Ok)
        val outcome = (streamRes as AiResult.Ok).value
        assertEquals("### 核心观察\n- 日均稳定。", outcome.content)
        assertTrue(outcome.reasoning?.contains("先算均值，再看夜间。") == true)
        assertTrue(deltas.size >= 4)

        val modelsRes = provider.fetchModels(config)
        assertTrue(modelsRes is AiResult.Ok)
        assertEquals(listOf("deepseek-chat", "gpt-4o"), (modelsRes as AiResult.Ok).value)
        val req2 = server.takeRequest()
        val reqModels = server.takeRequest()
        assertEquals("/v1/chat/completions", req2.path)
        assertEquals("/v1/models", reqModels.path)
    }

    @Test
    fun `gemini native uses x-goog-api-key header without url query leak and supports SSE and models`() = runTest {
        val sseBody = """
            data: {"candidates":[{"content":{"parts":[{"text":"整理思路中","thought":true}]}}]}

            data: {"candidates":[{"content":{"parts":[{"text":"### Gemini 观察\n"}]}}]}

            data: {"candidates":[{"content":{"parts":[{"text":"- 夜间占比偏高。"}]}}]}

        """.trimIndent()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream")
                .setBody(sseBody)
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "models": [
                        {"name": "models/gemini-2.5-flash", "supportedGenerationMethods": ["generateContent"]},
                        {"name": "models/embedding-001", "supportedGenerationMethods": ["embedContent"]}
                      ]
                    }
                    """.trimIndent()
                )
        )
        val provider = OpenAiCompatibleAiProvider(
            client = OpenAiCompatibleAiProvider.defaultClient(),
            allowInsecureForTest = true
        )
        val config = AiRequestConfig(
            baseUrl = server.url("/v1beta").toString(),
            model = "gemini-2.5-flash",
            apiKey = "AIza-secret-gemini",
            protocol = AiApiProtocol.GEMINI_NATIVE
        )

        val res = provider.summarizeStream(config, samplePayload()) {}
        assertTrue(res is AiResult.Ok)
        val outcome = (res as AiResult.Ok).value
        assertEquals("### Gemini 观察\n- 夜间占比偏高。", outcome.content)
        assertEquals("整理思路中", outcome.reasoning)

        val reqStream = server.takeRequest()
        assertEquals("/v1beta/models/gemini-2.5-flash:streamGenerateContent?alt=sse", reqStream.path)
        assertEquals("AIza-secret-gemini", reqStream.getHeader("x-goog-api-key"))
        assertFalse("API key must never appear in URL!", reqStream.path.orEmpty().contains("AIza-secret-gemini"))

        val modelsRes = provider.fetchModels(config)
        assertTrue(modelsRes is AiResult.Ok)
        assertEquals(listOf("gemini-2.5-flash"), (modelsRes as AiResult.Ok).value)
        val reqModels = server.takeRequest()
        assertEquals("AIza-secret-gemini", reqModels.getHeader("x-goog-api-key"))
    }

    @Test
    fun `anthropic native sends x-api-key and parses content_block_delta streaming`() = runTest {
        val sseBody = """
            data: {"type":"content_block_delta","delta":{"type":"thinking_delta","thinking":"分析思考"}}

            data: {"type":"content_block_delta","delta":{"type":"text_delta","text":"### Claude 点评\n- 表现稳健。"}}

        """.trimIndent()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream")
                .setBody(sseBody)
        )
        val provider = OpenAiCompatibleAiProvider(
            client = OpenAiCompatibleAiProvider.defaultClient(),
            allowInsecureForTest = true
        )
        val config = AiRequestConfig(
            baseUrl = server.url("/v1").toString(),
            model = "claude-3-5-haiku-latest",
            apiKey = "sk-ant-secret",
            protocol = AiApiProtocol.ANTHROPIC_NATIVE
        )

        val res = provider.summarizeStream(config, samplePayload()) {}
        assertTrue(res is AiResult.Ok)
        val outcome = (res as AiResult.Ok).value
        assertEquals("### Claude 点评\n- 表现稳健。", outcome.content)
        assertEquals("分析思考", outcome.reasoning)

        val req = server.takeRequest()
        assertEquals("/v1/messages", req.path)
        assertEquals("sk-ant-secret", req.getHeader("x-api-key"))
        assertEquals("2023-06-01", req.getHeader("anthropic-version"))
    }

    @Test
    fun `rejects non-ascii keys and invalid gemini model names before okhttp header or url builder throws`() = runTest {
        val provider = OpenAiCompatibleAiProvider(
            client = OpenAiCompatibleAiProvider.defaultClient(),
            allowInsecureForTest = true
        )
        val badKey = "sk-key\u200B-中文"
        val badGeminiRes = provider.summarizeStream(
            AiRequestConfig(
                baseUrl = server.url("/v1beta").toString(),
                model = "gemini-2.5-flash",
                apiKey = badKey,
                protocol = AiApiProtocol.GEMINI_NATIVE
            ),
            samplePayload()
        ) {}
        assertTrue(badGeminiRes is AiResult.Error)
        assertFalse((badGeminiRes as AiResult.Error).message.contains(badKey))
        assertTrue(badGeminiRes.message.contains("非法字符"))

        val badModelRes = provider.testConnection(
            AiRequestConfig(
                baseUrl = server.url("/v1beta").toString(),
                model = "gemini-2.5?key=evil",
                apiKey = "AIza-clean-key-999",
                protocol = AiApiProtocol.GEMINI_NATIVE
            )
        )
        assertTrue(badModelRes is AiResult.Error)
        assertFalse((badModelRes as AiResult.Error).message.contains("AIza-clean-key-999"))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `bounded sse line reader aborts oversized single line without newline before OOM`() = runTest {
        val hugeSingleLine = "data: " + "x".repeat(OpenAiCompatibleAiProvider.MAX_STREAM_BYTES.toInt() + 128)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream")
                .setBody(hugeSingleLine)
        )
        val provider = OpenAiCompatibleAiProvider(
            client = OpenAiCompatibleAiProvider.defaultClient(),
            allowInsecureForTest = true
        )
        val config = AiRequestConfig(server.url("/v1").toString(), "deepseek-chat", "sk-stream-limit")

        val res = provider.summarizeStream(config, samplePayload()) {}
        assertTrue(res is AiResult.Error)
        assertTrue((res as AiResult.Error).message.contains("超过 2 MB"))
        assertFalse(res.message.contains("sk-stream-limit"))
    }

    @Test
    fun `chatStream sends multi-turn messages across openai gemini and anthropic protocols`() = runTest {
        val sseOpenAi = """
            data: {"choices":[{"delta":{"content":"最近两天微信略高。"}}]}

            data: [DONE]

        """.trimIndent()
        val sseGemini = """
            data: {"candidates":[{"content":{"parts":[{"text":"Gemini 追问回复。"}]}}]}

        """.trimIndent()
        val sseAnthropic = """
            data: {"type":"content_block_delta","delta":{"type":"text_delta","text":"Claude 追问回复。"}}

        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Content-Type", "text/event-stream").setBody(sseOpenAi))
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Content-Type", "text/event-stream").setBody(sseGemini))
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Content-Type", "text/event-stream").setBody(sseAnthropic))

        val provider = OpenAiCompatibleAiProvider(
            client = OpenAiCompatibleAiProvider.defaultClient(),
            allowInsecureForTest = true
        )
        val history = listOf(
            AiChatMessage(AiChatRole.USER, "今天用了多久？"),
            AiChatMessage(AiChatRole.ASSISTANT, "今天共 3 小时。"),
            AiChatMessage(AiChatRole.USER, "主要花在哪？")
        )

        val resOpenAi = provider.chatStream(
            AiRequestConfig(server.url("/v1").toString(), "deepseek-chat", "sk-oa", AiApiProtocol.OPENAI_COMPATIBLE),
            systemPrompt = "系统快照",
            messages = history
        ) {}
        assertEquals("最近两天微信略高。", (resOpenAi as AiResult.Ok).value.content)
        val bodyOpenAi = server.takeRequest().body.readUtf8()
        assertTrue(bodyOpenAi.contains("\"role\":\"system\""))
        assertTrue(bodyOpenAi.contains("\"role\":\"assistant\""))
        assertTrue(bodyOpenAi.contains("主要花在哪？"))

        val resGemini = provider.chatStream(
            AiRequestConfig(server.url("/v1beta").toString(), "gemini-2.5-flash", "AIza-gem", AiApiProtocol.GEMINI_NATIVE),
            systemPrompt = "系统快照",
            messages = history
        ) {}
        assertEquals("Gemini 追问回复。", (resGemini as AiResult.Ok).value.content)
        val reqGemini = server.takeRequest()
        assertEquals("AIza-gem", reqGemini.getHeader("x-goog-api-key"))
        val bodyGemini = reqGemini.body.readUtf8()
        assertTrue(bodyGemini.contains("\"role\":\"model\""))
        assertTrue(bodyGemini.contains("\"systemInstruction\""))

        val resAnthropic = provider.chatStream(
            AiRequestConfig(server.url("/v1").toString(), "claude-3-5-haiku-latest", "sk-ant", AiApiProtocol.ANTHROPIC_NATIVE),
            systemPrompt = "系统快照",
            messages = history
        ) {}
        assertEquals("Claude 追问回复。", (resAnthropic as AiResult.Ok).value.content)
        val reqAnt = server.takeRequest()
        assertEquals("sk-ant", reqAnt.getHeader("x-api-key"))
        val bodyAnt = reqAnt.body.readUtf8()
        assertTrue(bodyAnt.contains("\"system\":\"系统快照\""))
        assertTrue(bodyAnt.contains("\"role\":\"assistant\""))
    }

    @Test
    fun `gemini chatStream normalizes leading assistant and merges consecutive same-role turns`() = runTest {
        val sseGemini = """
            data: {"candidates":[{"content":{"parts":[{"text":"规范化成功。"}]}}]}

        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Content-Type", "text/event-stream").setBody(sseGemini))

        val provider = OpenAiCompatibleAiProvider(
            client = OpenAiCompatibleAiProvider.defaultClient(),
            allowInsecureForTest = true
        )
        val messyHistory = listOf(
            AiChatMessage(AiChatRole.ASSISTANT, "被截断遗留的首条助手消息"),
            AiChatMessage(AiChatRole.USER, "问题一"),
            AiChatMessage(AiChatRole.USER, "补充问题一"),
            AiChatMessage(AiChatRole.ASSISTANT, "回答一"),
            AiChatMessage(AiChatRole.USER, "追问二")
        )

        val res = provider.chatStream(
            AiRequestConfig(server.url("/v1beta").toString(), "gemini-2.5-flash", "AIza-norm", AiApiProtocol.GEMINI_NATIVE),
            systemPrompt = "系统快照",
            messages = messyHistory
        ) {}
        assertTrue(res is AiResult.Ok)

        val bodyJson = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        val contents = bodyJson["contents"]!!.jsonArray
        assertEquals(3, contents.size)
        assertEquals("user", contents[0].jsonObject["role"]!!.jsonPrimitive.content)
        val mergedText = contents[0].jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(mergedText.contains("问题一") && mergedText.contains("补充问题一"))
        assertEquals("model", contents[1].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("user", contents[2].jsonObject["role"]!!.jsonPrimitive.content)
    }
}
