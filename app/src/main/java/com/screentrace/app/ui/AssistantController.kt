package com.screentrace.app.ui

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import com.screentrace.app.contract.PeriodSummary
import com.screentrace.app.contract.UsageRepository
import com.screentrace.app.data.ai.AiChatMessage
import com.screentrace.app.data.ai.AiChatRole
import com.screentrace.app.data.ai.AiProvider
import com.screentrace.app.data.ai.AiResponseSanitizer
import com.screentrace.app.data.ai.AiResult
import com.screentrace.app.data.ai.AiStreamAccumulator
import com.screentrace.app.data.ai.AssistantAppChip
import com.screentrace.app.data.ai.AssistantContextBuilder
import com.screentrace.app.data.ai.AssistantDataSnapshot
import com.screentrace.app.data.ai.LocalAssistantEngine
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AssistantMsgRole {
    WELCOME,
    USER,
    ASSISTANT
}

data class AssistantChatMessage(
    val id: Long,
    val role: AssistantMsgRole,
    val text: String,
    val reasoning: String? = null,
    val isStreaming: Boolean = false,
    val isThinking: Boolean = false,
    val isError: Boolean = false,
    val isOfflineLocal: Boolean = false,
    val highlightedApps: List<AssistantAppChip> = emptyList(),
    val suggestOnlineAi: Boolean = false,
    val sourceQuestion: String? = null,
    val modelLabel: String? = null
)

data class AssistantDataScopePreview(
    val snapshot: AssistantDataSnapshot,
    val pendingQuestion: String? = null,
    val isFirstConsent: Boolean = false
)

/**
 * 屏迹助手会话编排器（双模式：离线本机问答 + 联网单次流式 BYOK）。
 *
 * 硬约束：
 * - 不做多轮 Tool-calling 循环，单次组装精简快照直出；
 * - 首次联网发包前必须弹一次数据外发说明与脱敏预览确认；
 * - 流式回调回到主/调用方调度器更新状态，避免跨线程读-改-写竞态。
 */
internal class AssistantController(
    private val scope: CoroutineScope,
    private val repository: UsageRepository,
    private val ai: AiAnalysisController,
    private val provider: AiProvider?,
    private val todayProvider: () -> LocalDate = { LocalDate.now() },
    private val dailyGoalMinProvider: () -> Int? = { null },
    private val appLanguageProvider: () -> com.screentrace.app.data.prefs.AppLanguage = {
        com.screentrace.app.data.prefs.AppLanguage.ZH_CN
    }
) {
    private val nextId = AtomicLong(1L)
    private val localEngine = LocalAssistantEngine(repository, todayProvider)

    private val _messages = mutableStateOf(listOf(createWelcomeMessage()))
    val messages: State<List<AssistantChatMessage>> = _messages

    private val _privacyPreview = mutableStateOf<AssistantDataScopePreview?>(null)
    val privacyPreview: State<AssistantDataScopePreview?> = _privacyPreview

    private val _busy = mutableStateOf(false)
    val busy: State<Boolean> = _busy

    private var streamJob: Job? = null
    private var previewJob: Job? = null
    private var pendingPeriodContext: PeriodSummary? = null

    fun isOnlineReady(): Boolean = ai.isOnlineReady() && provider != null

    fun modeSubtitle(): String {
        val en = appLanguageProvider().isEnglish()
        return if (isOnlineReady()) {
            val modelName = ai.model.value.trim().ifEmpty { ai.activePreset.value.defaultModel }
            if (en) "$modelName · Online" else "$modelName · 联网回答"
        } else {
            if (en) "On-device · Offline" else "本机问答 · 不联网"
        }
    }

    fun quickPrompts(): List<String> {
        val en = appLanguageProvider().isEnglish()
        return if (isOnlineReady()) {
            if (en) EN_ONLINE_QUICK_PROMPTS else ONLINE_QUICK_PROMPTS
        } else {
            if (en) EN_OFFLINE_QUICK_PROMPTS else OFFLINE_QUICK_PROMPTS
        }
    }

    fun hasUserConversation(): Boolean =
        _messages.value.any { it.role == AssistantMsgRole.USER }

    fun refreshWelcomeIfEmpty() {
        if (hasUserConversation() || _busy.value) return
        _messages.value = listOf(createWelcomeMessage())
    }

    fun setFocusPeriod(period: PeriodSummary?) {
        pendingPeriodContext = period
    }

    fun openWithPeriod(period: PeriodSummary) {
        if (_busy.value) {
            stopGenerating()
        }
        pendingPeriodContext = period
        val en = appLanguageProvider().isEnglish()
        val prompt = if (en) {
            "Summarize my usage for ${period.title} (${period.subtitle})"
        } else {
            "帮我解读一下${period.title}（${period.subtitle}）的使用情况"
        }
        sendMessage(prompt)
    }

    fun sendMessage(rawText: String) {
        val question = rawText.trim()
        if (question.isEmpty()) return
        if (_busy.value) return

        val config = if (isOnlineReady()) ai.buildActiveRequestConfig() else null
        if (config != null && provider != null) {
            if (!ai.privacyConfirmed.value) {
                openPreviewInternal(question = question, isFirstConsent = true)
                return
            }
            dispatchOnline(question, config, provider)
        } else {
            dispatchOffline(question)
        }
    }

    fun confirmPrivacyAndSend() {
        previewJob?.cancel()
        previewJob = null
        val preview = _privacyPreview.value ?: return
        _privacyPreview.value = null
        ai.setPrivacyConfirmed(true)
        val pending = preview.pendingQuestion ?: return
        val config = ai.buildActiveRequestConfig()
        val p = provider
        if (config != null && p != null) {
            dispatchOnline(pending, config, p)
        } else {
            dispatchOffline(pending)
        }
    }

    fun dismissPrivacyPreview() {
        previewJob?.cancel()
        previewJob = null
        _privacyPreview.value = null
    }

    fun openDataScopePreview() {
        openPreviewInternal(question = null, isFirstConsent = false)
    }

    fun setIncludeAppNamesInPreview(include: Boolean) {
        ai.setIncludeAppNames(include)
        val cur = _privacyPreview.value ?: return
        openPreviewInternal(
            question = cur.pendingQuestion,
            isFirstConsent = cur.isFirstConsent
        )
    }

    fun stopGenerating() {
        val active = streamJob
        streamJob = null
        active?.cancel()
        _busy.value = false
        _messages.value = _messages.value.mapNotNull { msg ->
            if (!msg.isStreaming) {
                msg
            } else if (msg.text.isBlank()) {
                // B-13：未输出任何内容时直接移除空占位气泡
                null
            } else {
                val stoppedTag = if (appLanguageProvider().isEnglish()) "\n\n(Stopped)" else "\n\n（已停止）"
                msg.copy(
                    text = msg.text + stoppedTag,
                    isStreaming = false,
                    isThinking = false
                )
            }
        }
    }

    fun clearConversation() {
        stopGenerating()
        previewJob?.cancel()
        previewJob = null
        pendingPeriodContext = null
        _privacyPreview.value = null
        _messages.value = listOf(createWelcomeMessage())
    }

    fun onDeviceScopeChanged() {
        clearConversation()
    }

    suspend fun buildOfflineCopyPrompt(question: String): String {
        val snapshot = AssistantContextBuilder.buildSnapshot(
            repository = repository,
            today = todayProvider(),
            dailyGoalMin = dailyGoalMinProvider(),
            includeAppNames = ai.includeAppNames.value,
            focusPeriod = pendingPeriodContext,
            questionHint = question
        )
        return AssistantContextBuilder.buildOfflineCopyPrompt(snapshot, question)
    }

    private fun openPreviewInternal(question: String?, isFirstConsent: Boolean) {
        previewJob?.cancel()
        var selfJob: Job? = null
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val snapshot = runCatching {
                    AssistantContextBuilder.buildSnapshot(
                        repository = repository,
                        today = todayProvider(),
                        dailyGoalMin = dailyGoalMinProvider(),
                        includeAppNames = ai.includeAppNames.value,
                        focusPeriod = pendingPeriodContext,
                        questionHint = question
                    )
                }.getOrNull() ?: return@launch
                if (previewJob === selfJob) {
                    _privacyPreview.value = AssistantDataScopePreview(
                        snapshot = snapshot,
                        pendingQuestion = question,
                        isFirstConsent = isFirstConsent
                    )
                }
            } finally {
                if (previewJob === selfJob) previewJob = null
            }
        }
        selfJob = job
        previewJob = job
        job.start()
    }

    private fun dispatchOffline(question: String) {
        val userMsg = AssistantChatMessage(
            id = nextId.getAndIncrement(),
            role = AssistantMsgRole.USER,
            text = question,
            isOfflineLocal = true
        )
        val placeholderId = nextId.getAndIncrement()
        val loadingMsg = AssistantChatMessage(
            id = placeholderId,
            role = AssistantMsgRole.ASSISTANT,
            text = "",
            isStreaming = true,
            isOfflineLocal = true
        )
        _messages.value = _messages.value + userMsg + loadingMsg
        _busy.value = true

        var selfJob: Job? = null
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val answer = runCatching {
                    localEngine.answer(question, dailyGoalMinProvider(), appLanguageProvider())
                }.getOrElse {
                    updateMessage(placeholderId) {
                        it.copy(
                            text = if (appLanguageProvider().isEnglish()) {
                                "Failed to read local data. Please try again."
                            } else {
                                "本地数据读取出错，请稍后重试。"
                            },
                            isStreaming = false,
                            isError = true
                        )
                    }
                    return@launch
                }
                pendingPeriodContext = null
                updateMessage(placeholderId) {
                    it.copy(
                        text = answer.text,
                        isStreaming = false,
                        isThinking = false,
                        highlightedApps = answer.highlightedApps,
                        suggestOnlineAi = answer.suggestOnlineAi,
                        sourceQuestion = question
                    )
                }
            } finally {
                if (streamJob === selfJob) {
                    _busy.value = false
                    streamJob = null
                }
            }
        }
        selfJob = job
        streamJob = job
        job.start()
    }

    private fun dispatchOnline(
        question: String,
        config: com.screentrace.app.data.ai.AiRequestConfig,
        activeProvider: AiProvider
    ) {
        val historySnapshot = buildHistoryMessages()
        val userMsg = AssistantChatMessage(
            id = nextId.getAndIncrement(),
            role = AssistantMsgRole.USER,
            text = question
        )
        val placeholderId = nextId.getAndIncrement()
        val placeholder = AssistantChatMessage(
            id = placeholderId,
            role = AssistantMsgRole.ASSISTANT,
            text = "",
            isStreaming = true,
            modelLabel = config.model
        )
        _messages.value = _messages.value + userMsg + placeholder
        _busy.value = true

        val focusPeriod = pendingPeriodContext
        var selfJob: Job? = null
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val uiDispatcher = currentCoroutineContext()[ContinuationInterceptor]
                ?: Dispatchers.Main.immediate
            val accumulator = AiStreamAccumulator()
            try {
                val snapshot = AssistantContextBuilder.buildSnapshot(
                    repository = repository,
                    today = todayProvider(),
                    dailyGoalMin = dailyGoalMinProvider(),
                    includeAppNames = ai.includeAppNames.value,
                    focusPeriod = focusPeriod,
                    questionHint = question
                )
                pendingPeriodContext = null
                updateMessage(placeholderId) {
                    it.copy(highlightedApps = snapshot.highlightedApps)
                }

                val systemPrompt = AssistantContextBuilder.buildSystemPrompt(
                    snapshot = snapshot,
                    customInstruction = ai.customInstruction.value
                )
                val allMessages = historySnapshot + AiChatMessage(AiChatRole.USER, question)

                var lastUiPublishNs = 0L
                var prevHadVisible = false
                var prevThinking = false
                when (val result = activeProvider.chatStream(
                    config = config,
                    systemPrompt = systemPrompt,
                    messages = allMessages
                ) { delta ->
                    withContext(uiDispatcher) {
                        accumulator.append(
                            contentChunk = delta.contentChunk,
                            reasoningChunk = delta.reasoningChunk
                        )
                        val snap = accumulator.snapshot()
                        val nowThinking = snap.inThinkingBlock ||
                            (snap.visibleContent.isBlank() && snap.reasoning.isNotBlank())
                        val nowHasVisible = snap.visibleContent.isNotEmpty()
                        val nowNs = System.nanoTime()
                        val immediate = (!prevHadVisible && nowHasVisible) || (nowThinking != prevThinking)
                        if (immediate || nowNs - lastUiPublishNs >= STREAM_UI_THROTTLE_NS) {
                            lastUiPublishNs = nowNs
                            prevHadVisible = nowHasVisible
                            prevThinking = nowThinking
                            updateMessage(placeholderId) { cur ->
                                cur.copy(
                                    text = snap.visibleContent,
                                    reasoning = snap.reasoning.ifBlank { null },
                                    isThinking = nowThinking
                                )
                            }
                        }
                    }
                }) {
                    is AiResult.Ok -> {
                        val cleaned = AiResponseSanitizer.sanitize(
                            rawContent = result.value.content,
                            rawReasoningContent = result.value.reasoning
                        )
                        val finalBody = if (cleaned.text.isNotEmpty()) {
                            cleaned.text
                        } else if (cleaned.reasoningOnlyFallback) {
                            AiResponseSanitizer.REASONING_ONLY_MESSAGE
                        } else {
                            if (appLanguageProvider().isEnglish()) {
                                "Model returned no visible content. Please try again."
                            } else {
                                "模型未返回有效正文内容，请稍后重试。"
                            }
                        }
                        updateMessage(placeholderId) { cur ->
                            cur.copy(
                                text = finalBody,
                                reasoning = cleaned.reasoning ?: cur.reasoning,
                                isStreaming = false,
                                isThinking = false,
                                isError = cleaned.text.isEmpty(),
                                sourceQuestion = question
                            )
                        }
                    }
                    is AiResult.Error -> {
                        val snap = accumulator.snapshot()
                        updateMessage(placeholderId) { cur ->
                            if (snap.visibleContent.isNotBlank()) {
                                val interrupted = if (appLanguageProvider().isEnglish()) {
                                    " (Connection interrupted: ${result.message})"
                                } else {
                                    "（连接中断：${result.message}）"
                                }
                                cur.copy(
                                    text = "${snap.visibleContent}\n\n$interrupted",
                                    reasoning = snap.reasoning.ifBlank { cur.reasoning },
                                    isStreaming = false,
                                    isThinking = false,
                                    isError = true,
                                    sourceQuestion = question
                                )
                            } else {
                                cur.copy(
                                    text = result.message,
                                    isStreaming = false,
                                    isThinking = false,
                                    isError = true,
                                    sourceQuestion = question
                                )
                            }
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                updateMessage(placeholderId) { cur ->
                    cur.copy(
                        text = t.message?.takeIf { it.isNotBlank() } ?: if (appLanguageProvider().isEnglish()) {
                            "Generation failed. Check your network or settings and try again."
                        } else {
                            "生成失败，请检查网络或配置后重试"
                        },
                        isStreaming = false,
                        isThinking = false,
                        isError = true,
                        sourceQuestion = question
                    )
                }
            } finally {
                if (streamJob === selfJob) {
                    _busy.value = false
                    streamJob = null
                }
            }
        }
        selfJob = job
        streamJob = job
        job.start()
    }

    private fun buildHistoryMessages(): List<AiChatMessage> {
        val includeNames = ai.includeAppNames.value
        return _messages.value
            .asSequence()
            .filter {
                it.role != AssistantMsgRole.WELCOME &&
                    !it.isStreaming &&
                    !it.isError &&
                    (includeNames || !it.isOfflineLocal) &&
                    it.text.isNotBlank()
            }
            .map { msg ->
                AiChatMessage(
                    role = if (msg.role == AssistantMsgRole.USER) AiChatRole.USER else AiChatRole.ASSISTANT,
                    content = msg.text.take(MAX_HISTORY_MSG_CHARS)
                )
            }
            .toList()
            .takeLast(MAX_HISTORY_MESSAGES)
    }

    private fun updateMessage(
        id: Long,
        transform: (AssistantChatMessage) -> AssistantChatMessage
    ) {
        _messages.value = _messages.value.map { msg ->
            if (msg.id == id) transform(msg) else msg
        }
    }

    private fun createWelcomeMessage(): AssistantChatMessage {
        val online = isOnlineReady()
        val en = appLanguageProvider().isEnglish()
        val modelName = ai.model.value.trim().ifEmpty { ai.activePreset.value.defaultModel }
        val text = if (en) {
            if (online) {
                "Hi, I'm **ScreenTrace Assistant**, connected to **$modelName** (Online).\n\n" +
                    "Each question includes a compact anonymized usage snapshot (inspectable in the top-right info icon). Try asking:\n" +
                    "- \"How does this week compare to last week?\"\n" +
                    "- \"Which night did I stay up latest?\"\n" +
                    "- \"How can I cut screen time tomorrow?\""
            } else {
                "Hi, I'm **ScreenTrace Assistant**, currently in **On-device · Offline** mode. All answers are queried locally with zero network requests.\n\n" +
                    "Tap a quick prompt below, or ask directly:\n" +
                    "- \"How much screen time today?\"\n" +
                    "- \"How much of my daily goal is left?\"\n" +
                    "- \"Where did my time go?\""
            }
        } else if (online) {
            "你好，我是**屏迹助手**，当前已接入 **$modelName**（联网回答）。\n\n" +
                "我会随问题自动附带一份精简脱敏的使用快照（可在右上角查看范围），你可以直接问：\n" +
                "- 「这周比上周多用了多少？」\n" +
                "- 「最近哪天熬夜最晚？」\n" +
                "- 「帮我看看时间怎么分布更合理」"
        } else {
            "你好，我是**屏迹助手**，当前处于 **本机问答 · 不联网** 模式，所有问题直接在本地数据中即时查询。\n\n" +
                "你可以试试点击下方快捷问题，或直接问：\n" +
                "- 「今天用了多久？」\n" +
                "- 「本周微信用了多久？」\n" +
                "- 「时间都花在哪了？」"
        }
        return AssistantChatMessage(
            id = nextId.getAndIncrement(),
            role = AssistantMsgRole.WELCOME,
            text = text,
            modelLabel = if (online) modelName else null
        )
    }

    companion object {
        private const val MAX_HISTORY_MESSAGES = 6
        private const val MAX_HISTORY_MSG_CHARS = 600
        private const val STREAM_UI_THROTTLE_NS = 40_000_000L

        internal val OFFLINE_QUICK_PROMPTS: List<String> = listOf(
            "今天用了多久？",
            "目标还剩多少？",
            "时间都花哪了？",
            "昨天用了多久？",
            "这周趋势怎么样？",
            "最近熬夜多吗？",
            "解锁和通知多吗？",
            "本月用了多久？",
            "上周用了多久？"
        )

        internal val ONLINE_QUICK_PROMPTS: List<String> = listOf(
            "这周比上周多用了多少？",
            "哪天熬夜最晚？",
            "帮我看看时间怎么省",
            "今天用了多久？",
            "目标还剩多少？",
            "时间都花哪了？",
            "解锁和通知多吗？",
            "给我一个明日减屏计划",
            "本月使用节奏怎么样？"
        )

        internal val EN_OFFLINE_QUICK_PROMPTS: List<String> = listOf(
            "How much today?",
            "Goal remaining?",
            "Where did my time go?",
            "How much yesterday?",
            "How's this week's trend?",
            "Much late-night usage?",
            "Unlocks & notifications?",
            "How much this month?",
            "How much last week?"
        )

        internal val EN_ONLINE_QUICK_PROMPTS: List<String> = listOf(
            "This week vs last week?",
            "Which night was latest?",
            "How can I save time?",
            "How much today?",
            "Goal remaining?",
            "Where did my time go?",
            "Unlocks & notifications?",
            "Plan to cut screen time",
            "How's my monthly pace?"
        )
    }
}
