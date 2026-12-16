package com.screentrace.app.data.ai

data class AiSanitizeResult(
    val text: String,
    val reasoningOnlyFallback: Boolean,
    val hadStrippedReasoning: Boolean,
    val hadUnclosedReasoning: Boolean,
    val reasoning: String? = null
)

data class AiStreamSnapshot(
    val visibleContent: String,
    val reasoning: String,
    val inThinkingBlock: Boolean
)

/**
 * 批 14b / AI 2.0：AI 响应清洗与流式增量分离器。
 *
 * 覆盖场景：
 * - `<think>` / `<thinking>` / `<thought>` / `<reasoning>` / `<analysis>` 大小写不敏感、多段、嵌套标签；
 * - 提取标签内思考过程与外置 `reasoning_content` 合并到 [AiSanitizeResult.reasoning]（供界面折叠查看），正文保持完全干净；
 * - `max_tokens` 截断等导致的未闭合推理块安全剥离；
 * - 模型控制符清除；
 * - [AiStreamAccumulator] 在 SSE 流式场景下同步分离正文与思考流，并对跨 chunk 拆断的开闭标签做尾部暂存，
 *   确保实时 UI 绝不闪现半截 `<think>` 标签。
 */
object AiResponseSanitizer {

    const val REASONING_ONLY_MESSAGE =
        "模型仅返回了思考过程，未输出正文，请适当调大输出上限或更换模型后重试"

    private enum class BlockKind { REASONING, TOOL_CONTROL }

    private data class StackFrame(val kind: BlockKind, val tagName: String)

    private val TOOL_CONTROL_TAG_NAMES = setOf(
        "tool_call", "tool_calls", "function_call", "function_calls",
        "invoke", "tool_response", "tool_result", "parameter", "minimax:tool_call"
    )

    private val BLOCK_TAG_PATTERN = Regex(
        """(?i)<(/?)(think|thinking|thought|reasoning|analysis|tool_call|tool_calls|function_call|function_calls|invoke|tool_response|tool_result|parameter|minimax:tool_call)(?:\s[^>]*)?>"""
    )

    private val CONTROL_TOKEN_PATTERN = Regex(
        """(?i)<\|start_header_id\|>\s*(?:assistant|user|system)\s*<\|end_header_id\|>\s*|<\|im_start\|>(?:(?:assistant|user|system)\b[^\S\n]*\n?)?|<\|(?:im_end|endoftext|eot_id|start_header_id|end_header_id|end|assistant|user|system)\|>|<｜[^｜]{1,40}｜>"""
    )

    private val EXCESS_NEWLINES_PATTERN = Regex("""\n{3,}""")

    private val PARTIAL_TAG_PREFIXES = listOf(
        "<think", "<thinking", "<thought", "<reasoning", "<analysis",
        "</think", "</thinking", "</thought", "</reasoning", "</analysis",
        "<tool_call", "</tool_call", "<tool_calls", "</tool_calls",
        "<function_call", "</function_call", "<function_calls", "</function_calls",
        "<invoke", "</invoke", "<tool_response", "</tool_response",
        "<tool_result", "</tool_result", "<parameter", "</parameter",
        "<minimax:tool_call", "</minimax:tool_call",
        "<|", "<｜"
    )

    fun sanitize(rawContent: String?, rawReasoningContent: String? = null): AiSanitizeResult {
        val input = rawContent.orEmpty()
        val parsed = parseStructured(input, holdTrailingPartialTag = false)
        val stripped = cleanBodyText(parsed.body)
        val inlineReasoning = cleanBodyText(parsed.inlineReasoning)
        val externalReasoning = cleanBodyText(rawReasoningContent.orEmpty())
        val mergedReasoning = mergeReasoning(externalReasoning, inlineReasoning).ifEmpty { null }

        if (stripped.isNotEmpty()) {
            return AiSanitizeResult(
                text = stripped,
                reasoningOnlyFallback = false,
                hadStrippedReasoning = parsed.hadStrippedReasoning,
                hadUnclosedReasoning = parsed.inThinkingBlock,
                reasoning = mergedReasoning
            )
        }

        val hasReasoningOnly = !rawReasoningContent.isNullOrBlank() ||
            parsed.hadStrippedReasoning ||
            parsed.inThinkingBlock
        return AiSanitizeResult(
            text = "",
            reasoningOnlyFallback = hasReasoningOnly,
            hadStrippedReasoning = parsed.hadStrippedReasoning,
            hadUnclosedReasoning = parsed.inThinkingBlock,
            reasoning = mergedReasoning
        )
    }

    internal fun parseStreamingSnapshot(
        rawContent: String,
        rawReasoningContent: String
    ): AiStreamSnapshot {
        val parsed = parseStructured(rawContent, holdTrailingPartialTag = true)
        val visible = cleanStreamVisible(parsed.body)
        val inlineReasoning = cleanStreamVisible(parsed.inlineReasoning)
        val externalReasoning = cleanStreamVisible(rawReasoningContent)
        val merged = mergeReasoning(externalReasoning, inlineReasoning)
        return AiStreamSnapshot(
            visibleContent = visible,
            reasoning = merged,
            inThinkingBlock = parsed.inThinkingBlock
        )
    }

    private data class ParsedContent(
        val body: String,
        val inlineReasoning: String,
        val hadStrippedReasoning: Boolean,
        val inThinkingBlock: Boolean
    )

    private fun parseStructured(input: String, holdTrailingPartialTag: Boolean): ParsedContent {
        val effectiveInput = if (holdTrailingPartialTag) {
            trimTrailingPartialTag(input)
        } else {
            input
        }

        val bodyOut = StringBuilder(effectiveInput.length)
        val reasoningOut = StringBuilder()
        val stack = ArrayDeque<StackFrame>()
        var cursor = 0
        var hadStrippedReasoning = false

        for (match in BLOCK_TAG_PATTERN.findAll(effectiveInput)) {
            if (match.range.first > cursor) {
                val topKind = stack.lastOrNull()?.kind
                when {
                    stack.any { it.kind == BlockKind.TOOL_CONTROL } -> Unit
                    topKind == BlockKind.REASONING -> reasoningOut.append(effectiveInput, cursor, match.range.first)
                    else -> bodyOut.append(effectiveInput, cursor, match.range.first)
                }
            }
            val isClosing = match.groupValues[1] == "/"
            val tagName = match.groupValues[2].lowercase()
            val kind = if (tagName in TOOL_CONTROL_TAG_NAMES) {
                BlockKind.TOOL_CONTROL
            } else {
                BlockKind.REASONING
            }
            val isSelfClosing = !isClosing && match.value.endsWith("/>")
            if (kind == BlockKind.REASONING && !isSelfClosing) {
                hadStrippedReasoning = true
            }
            if (!isClosing) {
                if (!isSelfClosing) {
                    stack.addLast(StackFrame(kind, tagName))
                }
            } else {
                val matchIndex = stack.indexOfLast { it.tagName == tagName && it.kind == kind }
                if (matchIndex >= 0) {
                    while (stack.size > matchIndex) {
                        stack.removeLast()
                    }
                    if (stack.isEmpty() && kind == BlockKind.REASONING && reasoningOut.isNotEmpty()) {
                        reasoningOut.append('\n')
                    }
                }
            }
            cursor = match.range.last + 1
        }

        val inThinkingBlock = stack.any { it.kind == BlockKind.REASONING } &&
            stack.none { it.kind == BlockKind.TOOL_CONTROL }
        if (cursor < effectiveInput.length) {
            when {
                stack.any { it.kind == BlockKind.TOOL_CONTROL } -> Unit
                stack.any { it.kind == BlockKind.REASONING } -> {
                    reasoningOut.append(effectiveInput, cursor, effectiveInput.length)
                }
                else -> bodyOut.append(effectiveInput, cursor, effectiveInput.length)
            }
        }

        return ParsedContent(
            body = bodyOut.toString(),
            inlineReasoning = reasoningOut.toString(),
            hadStrippedReasoning = hadStrippedReasoning,
            inThinkingBlock = inThinkingBlock
        )
    }

    private fun trimTrailingPartialTag(input: String): String {
        val lastLt = input.lastIndexOf('<')
        if (lastLt < 0) return input
        val tail = input.substring(lastLt)
        if ('>' in tail || '\n' in tail || tail.length > 48) return input
        val lowerTail = tail.lowercase()
        val looksLikeTagPrefix = lowerTail == "<" ||
            lowerTail == "</" ||
            PARTIAL_TAG_PREFIXES.any { prefix ->
                prefix.startsWith(lowerTail) || lowerTail.startsWith(prefix)
            }
        return if (looksLikeTagPrefix) input.substring(0, lastLt) else input
    }

    private fun cleanBodyText(raw: String): String = raw
        .replace("\r\n", "\n")
        .replace("\r", "\n")
        .replace(CONTROL_TOKEN_PATTERN, "")
        .replace(EXCESS_NEWLINES_PATTERN, "\n\n")
        .trim()

    private fun cleanStreamVisible(raw: String): String = raw
        .replace("\r\n", "\n")
        .replace("\r", "\n")
        .replace(CONTROL_TOKEN_PATTERN, "")
        .replace(EXCESS_NEWLINES_PATTERN, "\n\n")
        .trimStart()

    private fun mergeReasoning(external: String, inline: String): String = when {
        external.isEmpty() -> inline
        inline.isEmpty() -> external
        external == inline -> external
        else -> "$external\n\n$inline"
    }
}

/**
 * 流式 SSE 增量累积器：实时分离正文与思考过程，安全缓冲跨 chunk 拆断的 `<think>`/`</think>` 标签。
 */
class AiStreamAccumulator {
    private val contentBuffer = StringBuilder()
    private val reasoningBuffer = StringBuilder()

    fun append(contentChunk: String = "", reasoningChunk: String = "") {
        if (contentChunk.isNotEmpty()) contentBuffer.append(contentChunk)
        if (reasoningChunk.isNotEmpty()) reasoningBuffer.append(reasoningChunk)
    }

    fun snapshot(): AiStreamSnapshot = AiResponseSanitizer.parseStreamingSnapshot(
        rawContent = contentBuffer.toString(),
        rawReasoningContent = reasoningBuffer.toString()
    )

    fun finish(): AiSanitizeResult = AiResponseSanitizer.sanitize(
        rawContent = contentBuffer.toString(),
        rawReasoningContent = reasoningBuffer.toString()
    )
}
