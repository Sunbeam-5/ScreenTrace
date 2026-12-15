package com.screentrace.app.data.ai

data class AiSanitizeResult(
    val text: String,
    val reasoningOnlyFallback: Boolean,
    val hadStrippedReasoning: Boolean,
    val hadUnclosedReasoning: Boolean
)

/**
 * 批 14b（A4 + P2-4）：AI 响应清洗纯函数。
 *
 * 覆盖场景：
 * - `<think>` / `<thinking>` / `<thought>` / `<reasoning>` / `<analysis>` 大小写不敏感、多段、嵌套标签；
 * - `max_tokens` 截断等导致的未闭合推理块（从开标签到结尾安全剥离，不泄露半截思维链）；
 * - 孤立闭合标签及常见模型控制符（`<|im_end|>`、`<|endoftext|>`、`<|eot_id|>`、`<｜end▁of▁sentence｜>` 等）；
 * - 当模型仅返回 `reasoning_content`（或正文全是未闭合/闭合推理块）导致可读正文为空时，标明 [reasoningOnlyFallback]。
 */
object AiResponseSanitizer {

    const val REASONING_ONLY_MESSAGE =
        "模型仅返回了思考过程，未输出正文，请适当调大输出上限或更换模型后重试"

    private val REASONING_TAG_PATTERN = Regex(
        """(?i)<(/?)(think|thinking|thought|reasoning|analysis)(?:\s[^>]*)?>"""
    )

    private val CONTROL_TOKEN_PATTERN = Regex(
        """(?i)<\|start_header_id\|>\s*(?:assistant|user|system)\s*<\|end_header_id\|>\s*|<\|im_start\|>(?:(?:assistant|user|system)\b[^\S\n]*\n?)?|<\|(?:im_end|endoftext|eot_id|start_header_id|end_header_id|end|assistant|user|system)\|>|<｜[^｜]{1,40}｜>"""
    )

    private val EXCESS_NEWLINES_PATTERN = Regex("""\n{3,}""")

    fun sanitize(rawContent: String?, rawReasoningContent: String? = null): AiSanitizeResult {
        val input = rawContent.orEmpty()
        val out = StringBuilder(input.length)
        val stack = ArrayDeque<String>()
        var cursor = 0
        var hadStrippedReasoning = false

        for (match in REASONING_TAG_PATTERN.findAll(input)) {
            if (stack.isEmpty() && match.range.first > cursor) {
                out.append(input, cursor, match.range.first)
            }
            val isClosing = match.groupValues[1] == "/"
            val tagName = match.groupValues[2].lowercase()
            hadStrippedReasoning = true
            if (!isClosing) {
                stack.addLast(tagName)
            } else {
                val matchIndex = stack.indexOfLast { it == tagName }
                if (matchIndex >= 0) {
                    while (stack.size > matchIndex) {
                        stack.removeLast()
                    }
                }
            }
            cursor = match.range.last + 1
        }

        val hadUnclosedReasoning = stack.isNotEmpty()
        if (!hadUnclosedReasoning && cursor < input.length) {
            out.append(input, cursor, input.length)
        }

        val stripped = out.toString()
            .replace("\r\n", "\n")
            .replace("\r", "\n")
            .replace(CONTROL_TOKEN_PATTERN, "")
            .replace(EXCESS_NEWLINES_PATTERN, "\n\n")
            .trim()

        if (stripped.isNotEmpty()) {
            return AiSanitizeResult(
                text = stripped,
                reasoningOnlyFallback = false,
                hadStrippedReasoning = hadStrippedReasoning,
                hadUnclosedReasoning = hadUnclosedReasoning
            )
        }

        val hasReasoningOnly = !rawReasoningContent.isNullOrBlank() ||
            hadStrippedReasoning ||
            hadUnclosedReasoning
        return AiSanitizeResult(
            text = "",
            reasoningOnlyFallback = hasReasoningOnly,
            hadStrippedReasoning = hadStrippedReasoning,
            hadUnclosedReasoning = hadUnclosedReasoning
        )
    }
}
