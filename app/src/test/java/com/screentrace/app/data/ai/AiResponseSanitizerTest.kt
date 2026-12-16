package com.screentrace.app.data.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 批 14b / P2-4：纯 JVM 覆盖 [AiResponseSanitizer] 所有推理/控制标签与降级边界：
 * - 大小写不敏感 `<think>` / `<THINK>` / `<Thinking>` / `<thought>` / `<reasoning>` / `<analysis>`；
 * - 嵌套标签与多段推理块；
 * - `max_tokens` 截断等引起的未闭合推理块；
 * - 模型控制 token 清除；
 * - 仅返回 `reasoning_content` 或正文全为推理块时的安全降级。
 */
class AiResponseSanitizerTest {

    @Test
    fun `strips paired reasoning tags case insensitively`() {
        val raw = """
            <THINK>internal chain of thought</think>
            <Thinking lang="zh">
            second block
            </THINKING>
            <Thought>third</thought>
            <reasoning>fourth</REASONING>
            <analysis>fifth</analysis>
            1. 工作日日均 3 小时，较为稳定。
        """.trimIndent()

        val result = AiResponseSanitizer.sanitize(raw)
        assertFalse(result.reasoningOnlyFallback)
        assertTrue(result.hadStrippedReasoning)
        assertFalse(result.hadUnclosedReasoning)
        assertEquals("1. 工作日日均 3 小时，较为稳定。", result.text)
    }

    @Test
    fun `strips nested and multiple reasoning blocks while preserving surrounding body`() {
        val raw = "前缀结论。\n<think>外层分析 <thought>内层推演</thought> 继续分析</think>\n后半段结论。"

        val result = AiResponseSanitizer.sanitize(raw)
        assertEquals("前缀结论。\n\n后半段结论。", result.text)
        assertFalse(result.reasoningOnlyFallback)
        assertFalse(result.hadUnclosedReasoning)
    }

    @Test
    fun `strips unclosed reasoning block caused by truncation`() {
        val raw = "1. 本周使用整体平稳。\n<think>开始继续分析但被 max_tokens 截断没有闭合标签"

        val result = AiResponseSanitizer.sanitize(raw)
        assertEquals("1. 本周使用整体平稳。", result.text)
        assertTrue(result.hadStrippedReasoning)
        assertTrue(result.hadUnclosedReasoning)
        assertFalse(result.reasoningOnlyFallback)
    }

    @Test
    fun `only unclosed reasoning block triggers reasoningOnlyFallback`() {
        val raw = "<THINK>只有思考过程没有闭合也没有正文"

        val result = AiResponseSanitizer.sanitize(raw)
        assertEquals("", result.text)
        assertTrue(result.reasoningOnlyFallback)
        assertTrue(result.hadUnclosedReasoning)
    }

    @Test
    fun `empty content with non blank reasoning_content triggers reasoningOnlyFallback`() {
        val result = AiResponseSanitizer.sanitize(
            rawContent = "   ",
            rawReasoningContent = "用户本周使用时长 12 小时……"
        )
        assertEquals("", result.text)
        assertTrue(result.reasoningOnlyFallback)
    }

    @Test
    fun `strips model control tokens and collapses excess newlines`() {
        val raw = "<|im_start|>assistant\n观察 1：夜间占比偏高。\n\n\n\n观察 2：周末波动较小。<|im_end|><|endoftext|><｜end▁of▁sentence｜>"

        val result = AiResponseSanitizer.sanitize(raw)
        assertEquals("观察 1：夜间占比偏高。\n\n观察 2：周末波动较小。", result.text)
        assertFalse(result.reasoningOnlyFallback)
    }

    @Test
    fun `preserves normal body without false positives`() {
        val raw = "1. 本周日均 2 小时 30 分钟。\n2. 建议睡前减少 15 分钟屏幕浏览。"

        val result = AiResponseSanitizer.sanitize(raw)
        assertEquals(raw, result.text)
        assertFalse(result.hadStrippedReasoning)
        assertFalse(result.hadUnclosedReasoning)
        assertFalse(result.reasoningOnlyFallback)
    }

    @Test
    fun `stream accumulator buffers split think tags across chunks and extracts reasoning cleanly`() {
        val acc = AiStreamAccumulator()
        val chunks = listOf(
            "前言：",
            "<thi",
            "nk>内部推",
            "演步骤</thi",
            "nk>\n### 核心观察\n- 日均稳定。"
        )
        val seenVisible = mutableListOf<String>()
        chunks.forEach { chunk ->
            acc.append(contentChunk = chunk)
            val snap = acc.snapshot()
            seenVisible += snap.visibleContent
            assertFalse("Split tag leaked into visibleContent: '${snap.visibleContent}'", snap.visibleContent.contains("<thi"))
            assertFalse("Internal thought leaked into visibleContent: '${snap.visibleContent}'", snap.visibleContent.contains("内部推演"))
        }

        // 流式中间时刻可见思考状态与思考内容
        acc.append(contentChunk = "")
        val final = acc.finish()
        assertEquals("前言：\n### 核心观察\n- 日均稳定。", final.text)
        assertEquals("内部推演步骤", final.reasoning)
        assertFalse(final.reasoningOnlyFallback)
    }

    @Test
    fun `strips xml tool_call blocks stray closing tags and unclosed tool tags cleanly`() {
        val raw = """
            本周核心结论如下。</think>
            <tool_call>{"name":"query_db","arguments":{"days":7}}</tool_call>
            <minimax:tool_call>
            <invoke name="search"><parameter name="q">screen</parameter></invoke>
            </minimax:tool_call>
            1. 微信占比较高。</invoke>
            <function_call>unclosed truncated call at end
        """.trimIndent()

        val result = AiResponseSanitizer.sanitize(raw)
        assertEquals("本周核心结论如下。\n\n1. 微信占比较高。", result.text)
        assertFalse(result.reasoningOnlyFallback)
        assertTrue(result.hadStrippedReasoning)
        assertFalse(result.hadUnclosedReasoning)
        assertEquals(null, result.reasoning)

        val toolOnly = AiResponseSanitizer.sanitize("<tool_call>{\"x\":1}</tool_call>正文结论。")
        assertEquals("正文结论。", toolOnly.text)
        assertFalse(toolOnly.hadStrippedReasoning)
        assertFalse(toolOnly.reasoningOnlyFallback)
    }

    @Test
    fun `stream accumulator holds split tool_call chunks without leaking xml tags`() {
        val acc = AiStreamAccumulator()
        val chunks = listOf(
            "结论：",
            "<tool_",
            "call>{\"x\":1}</tool_",
            "call>\n日均 3 小时。"
        )
        chunks.forEach { chunk ->
            acc.append(contentChunk = chunk)
            val snap = acc.snapshot()
            assertFalse("Split tag leaked: '${snap.visibleContent}'", snap.visibleContent.contains("<tool"))
            assertFalse("Payload leaked: '${snap.visibleContent}'", snap.visibleContent.contains("\"x\":1"))
        }
        val final = acc.finish()
        assertEquals("结论：\n日均 3 小时。", final.text)
    }
}
