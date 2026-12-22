package com.screentrace.app.ui

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.screentrace.app.contract.AppCategory
import com.screentrace.app.contract.AppUsage
import com.screentrace.app.contract.CalendarLevel
import com.screentrace.app.contract.DateSelection
import com.screentrace.app.contract.DayQuality
import com.screentrace.app.contract.DailyPoint
import com.screentrace.app.contract.ExtremesInfo
import com.screentrace.app.contract.HourBucket
import com.screentrace.app.contract.MetricDetail
import com.screentrace.app.contract.MetricKind
import com.screentrace.app.contract.PeriodSummaryCalculator
import com.screentrace.app.contract.PeriodType
import com.screentrace.app.contract.PullResult
import com.screentrace.app.contract.StreakInfo
import com.screentrace.app.contract.Summary
import com.screentrace.app.contract.UsageRepository
import com.screentrace.app.data.ai.AiApiProtocol
import com.screentrace.app.data.ai.AiChatMessage
import com.screentrace.app.data.ai.AiKeyStore
import com.screentrace.app.data.ai.AiPromptPayload
import com.screentrace.app.data.ai.AiProvider
import com.screentrace.app.data.ai.AiProviderPreset
import com.screentrace.app.data.ai.AiRequestConfig
import com.screentrace.app.data.ai.AiResult
import com.screentrace.app.data.ai.AiStreamDelta
import com.screentrace.app.data.ai.AiSummaryOutcome
import com.screentrace.app.data.prefs.SettingsStore
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private class AssistantTestKeyStore : AiKeyStore {
    private val map = linkedMapOf<String, String>()
    override var apiKey: String? = null
    override fun hasApiKey(): Boolean = map.isNotEmpty()
    override fun clear() { map.clear(); apiKey = null }
    override fun getApiKey(profileId: String): String? = map[profileId]
    override fun setApiKey(profileId: String, value: String?) {
        val c = value?.trim()
        if (c.isNullOrEmpty()) map.remove(profileId) else map[profileId] = c
    }
    override fun hasApiKey(profileId: String): Boolean = !map[profileId].isNullOrBlank()
    override fun clear(profileId: String) { map.remove(profileId) }
    override fun savedProfileIds(): Set<String> = map.keys.toSet()
    override fun migrateLegacyKeyTo(profileId: String): Boolean = false
}

private class FakeChatAiProvider : AiProvider {
    var chatCalls = 0
    val seenHistories = mutableListOf<List<AiChatMessage>>()
    var blockUntil: CompletableDeferred<Unit>? = null
    var nextReply = "联网分析：**本周均值稳定**。"

    override suspend fun testConnection(config: AiRequestConfig): AiResult<String> = AiResult.Ok("OK")
    override suspend fun summarize(config: AiRequestConfig, prompt: AiPromptPayload): AiResult<String> = AiResult.Ok(nextReply)

    override suspend fun chatStream(
        config: AiRequestConfig,
        systemPrompt: String,
        messages: List<AiChatMessage>,
        onDelta: suspend (AiStreamDelta) -> Unit
    ): AiResult<AiSummaryOutcome> {
        chatCalls++
        seenHistories += messages
        onDelta(AiStreamDelta(reasoningChunk = "推理摘要"))
        blockUntil?.await()
        onDelta(AiStreamDelta(contentChunk = nextReply))
        return AiResult.Ok(AiSummaryOutcome(content = nextReply, reasoning = "推理摘要"))
    }
}

private class FakeChatRepository(private val today: LocalDate) : UsageRepository {
    var summaryGate: CompletableDeferred<Unit>? = null
    override suspend fun hasAnyData(): Boolean = true
    override suspend fun hasDataIn(selection: DateSelection): Boolean = true
    override suspend fun summary(selection: DateSelection): Summary {
        summaryGate?.await()
        return Summary(
            selection = selection,
            totalDays = selection.days,
            recordedDays = selection.days,
            hasAnyRecord = true,
            totalScreenUnlockMin = 150,
            averageScreenUnlockMin = 150,
            averageUnlocks = 25,
            longestSessionMin = 40
        )
    }
    override suspend fun dailyTrend(selection: DateSelection): List<DailyPoint> = listOf(
        DailyPoint(today, 150, recorded = true, dayQuality = DayQuality.EXACT, isToday = true)
    )
    override suspend fun appRanking(selection: DateSelection, limit: Int): List<AppUsage> = listOf(
        AppUsage(today, "com.tencent.mm", "微信", 90, 12, AppCategory.SOCIAL)
    )
    override suspend fun hourlyDistribution(selection: DateSelection): List<HourBucket> = emptyList()
    override suspend fun monthLevels(yearMonth: YearMonth): List<CalendarLevel> = emptyList()
    override suspend fun yearLevels(anchor: LocalDate, weeks: Int, lowThresholdMin: Int): List<CalendarLevel> = emptyList()
    override suspend fun streak(anchor: LocalDate): StreakInfo = StreakInfo(1, 2, today)
    override suspend fun extremes(selection: DateSelection, lowThresholdMin: Int): ExtremesInfo =
        ExtremesInfo(today, 150, today, 150, 0)
    override suspend fun metricDetail(metric: MetricKind, selection: DateSelection): MetricDetail =
        MetricDetail(metric, selection, hasEventSource = true, total = 20, dailyAverage = null, notification = null, points = emptyList(), appRanking = emptyList(), peakHour = 20, hourlyAverage = null, busiestDate = today)
    override suspend fun pullLatest(): PullResult = PullResult(true, "OK")
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AssistantControllerTest {

    private val today = LocalDate.of(2026, 12, 16)

    @Test
    fun `offline mode answers immediately with zero network requests`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val context: Context = ApplicationProvider.getApplicationContext()
            val prefsFile = File(context.filesDir, "asst_offline_${System.nanoTime()}.preferences_pb")
            val store = SettingsStore(PreferenceDataStoreFactory.create(scope = backgroundScope) { prefsFile })
            val aiScope = TestScope(dispatcher + SupervisorJob())
            val keyStore = AssistantTestKeyStore()
            val provider = FakeChatAiProvider()
            val ai = AiAnalysisController(aiScope, store, keyStore, provider, onNotice = {})
            ai.observeSettings(store)
            val controller = AssistantController(aiScope, FakeChatRepository(today), ai, provider, { today }, { 240 })

            assertFalse(controller.isOnlineReady())
            assertEquals("本机问答 · 不联网", controller.modeSubtitle())

            controller.sendMessage("今天用了多久？")
            advanceUntilIdle()

            assertEquals(0, provider.chatCalls)
            val msgs = controller.messages.value
            assertEquals(3, msgs.size)
            assertTrue(msgs.last().text.contains("2小时30分钟"))
            assertFalse(msgs.last().isStreaming)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `first online send requires privacy consent once then subsequent turns send history directly`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val context: Context = ApplicationProvider.getApplicationContext()
            val prefsFile = File(context.filesDir, "asst_online_${System.nanoTime()}.preferences_pb")
            val store = SettingsStore(PreferenceDataStoreFactory.create(scope = backgroundScope) { prefsFile })
            val aiScope = TestScope(dispatcher + SupervisorJob())
            val keyStore = AssistantTestKeyStore()
            val provider = FakeChatAiProvider()
            val ai = AiAnalysisController(aiScope, store, keyStore, provider, onNotice = {})
            ai.observeSettings(store)
            advanceUntilIdle()

            ai.setEnabled(true)
            ai.selectPreset(AiProviderPreset.DEEPSEEK)
            ai.saveConfig("https://api.deepseek.com/v1", "deepseek-chat", "sk-test-online", AiApiProtocol.OPENAI_COMPATIBLE, null)
            advanceUntilIdle()

            val controller = AssistantController(aiScope, FakeChatRepository(today), ai, provider, { today }, { 240 })
            controller.refreshWelcomeIfEmpty()
            assertTrue(controller.isOnlineReady())
            assertTrue(controller.modeSubtitle().contains("deepseek-chat"))

            // 第 1 次联网发送：必须先弹出数据外发隐私确认，零发包
            controller.sendMessage("这周趋势怎么样？")
            advanceUntilIdle()
            assertEquals(0, provider.chatCalls)
            val preview = controller.privacyPreview.value
            assertNotNull(preview)
            assertTrue(preview!!.isFirstConsent)
            assertEquals("这周趋势怎么样？", preview.pendingQuestion)
            assertTrue(preview.snapshot.contextText.contains("应用 #1"))
            assertFalse(preview.snapshot.contextText.contains("微信"))

            // 在预览中开启「包含应用展示名」应实时刷新脱敏预览
            controller.setIncludeAppNamesInPreview(true)
            advanceUntilIdle()
            assertTrue(controller.privacyPreview.value!!.snapshot.contextText.contains("微信"))

            // 确认后自动发出首条提问并记录已确认状态
            controller.confirmPrivacyAndSend()
            advanceUntilIdle()
            assertNull(controller.privacyPreview.value)
            assertTrue(ai.privacyConfirmed.value)
            assertEquals(1, provider.chatCalls)
            assertTrue(controller.messages.value.last().text.contains("本周均值稳定"))

            // 第 2 次追问：不再弹窗打断，直接携带上轮对话历史单次发出
            provider.nextReply = "重点建议：睡前 30 分钟放下手机。"
            controller.sendMessage("怎么改进？")
            advanceUntilIdle()
            assertNull(controller.privacyPreview.value)
            assertEquals(2, provider.chatCalls)
            assertEquals(3, provider.seenHistories.last().size) // user1, assistant1, user2
            assertTrue(controller.messages.value.last().text.contains("睡前 30 分钟"))

            // 切换设备后重置对话流并保留欢迎气泡
            controller.onDeviceScopeChanged()
            assertEquals(1, controller.messages.value.size)
            assertEquals(AssistantMsgRole.WELCOME, controller.messages.value.single().role)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `stopGenerating aborts active online stream cleanly`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val context: Context = ApplicationProvider.getApplicationContext()
            val prefsFile = File(context.filesDir, "asst_stop_${System.nanoTime()}.preferences_pb")
            val store = SettingsStore(PreferenceDataStoreFactory.create(scope = backgroundScope) { prefsFile })
            val aiScope = TestScope(dispatcher + SupervisorJob())
            val keyStore = AssistantTestKeyStore()
            val provider = FakeChatAiProvider().apply {
                blockUntil = CompletableDeferred()
            }
            val ai = AiAnalysisController(aiScope, store, keyStore, provider, onNotice = {})
            ai.observeSettings(store)
            advanceUntilIdle()
            ai.setEnabled(true)
            ai.setPrivacyConfirmed(true)
            ai.saveConfig("https://api.deepseek.com/v1", "deepseek-chat", "sk-test-stop", AiApiProtocol.OPENAI_COMPATIBLE, null)
            advanceUntilIdle()

            val controller = AssistantController(aiScope, FakeChatRepository(today), ai, provider, { today }, { 240 })
            controller.sendMessage("分析一下")
            dispatcher.scheduler.runCurrent()
            assertTrue(controller.busy.value)

            controller.stopGenerating()
            advanceUntilIdle()
            assertFalse(controller.busy.value)
            assertFalse(controller.messages.value.last().isStreaming)
            // B-13: empty streaming placeholder bubble is removed rather than left blank
            assertEquals(AssistantMsgRole.USER, controller.messages.value.last().role)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `offline history with app names is omitted from online history when includeAppNames is false`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val context: Context = ApplicationProvider.getApplicationContext()
            val prefsFile = File(context.filesDir, "asst_leak_${System.nanoTime()}.preferences_pb")
            val store = SettingsStore(PreferenceDataStoreFactory.create(scope = backgroundScope) { prefsFile })
            val aiScope = TestScope(dispatcher + SupervisorJob())
            val keyStore = AssistantTestKeyStore()
            val provider = FakeChatAiProvider()
            val ai = AiAnalysisController(aiScope, store, keyStore, provider, onNotice = {})
            ai.observeSettings(store)
            advanceUntilIdle()

            val controller = AssistantController(aiScope, FakeChatRepository(today), ai, provider, { today }, { 240 })
            controller.sendMessage("今天时间都花哪了？")
            advanceUntilIdle()
            assertTrue(controller.messages.value.last().text.contains("微信"))

            // 开启联网 AI，但保持 includeAppNames = false
            ai.setEnabled(true)
            ai.setPrivacyConfirmed(true)
            ai.saveConfig("https://api.deepseek.com/v1", "deepseek-chat", "sk-test-redact", AiApiProtocol.OPENAI_COMPATIBLE, null)
            advanceUntilIdle()

            controller.sendMessage("帮我分析趋势")
            advanceUntilIdle()
            assertEquals(1, provider.chatCalls)
            val sent = provider.seenHistories.single()
            assertEquals(1, sent.size)
            assertFalse("Offline reply leaked real app name!", sent.any { it.content.contains("微信") })
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `dismissing preview cancels pending snapshot job and openWithPeriod interrupts active stream`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val context: Context = ApplicationProvider.getApplicationContext()
            val prefsFile = File(context.filesDir, "asst_race_${System.nanoTime()}.preferences_pb")
            val store = SettingsStore(PreferenceDataStoreFactory.create(scope = backgroundScope) { prefsFile })
            val aiScope = TestScope(dispatcher + SupervisorJob())
            val keyStore = AssistantTestKeyStore()
            val provider = FakeChatAiProvider().apply {
                blockUntil = CompletableDeferred()
            }
            val ai = AiAnalysisController(aiScope, store, keyStore, provider, onNotice = {})
            ai.observeSettings(store)
            advanceUntilIdle()

            val gate = CompletableDeferred<Unit>()
            val repo = FakeChatRepository(today).apply { summaryGate = gate }
            val controller = AssistantController(aiScope, repo, ai, provider, { today }, { 240 })

            controller.openDataScopePreview()
            dispatcher.scheduler.runCurrent()
            controller.dismissPrivacyPreview()
            gate.complete(Unit)
            advanceUntilIdle()
            assertNull("Cancelled preview job reopened dialog!", controller.privacyPreview.value)

            repo.summaryGate = null
            ai.setEnabled(true)
            ai.setPrivacyConfirmed(true)
            ai.saveConfig("https://api.deepseek.com/v1", "deepseek-chat", "sk-test-race", AiApiProtocol.OPENAI_COMPATIBLE, null)
            advanceUntilIdle()

            controller.sendMessage("先问一个问题")
            dispatcher.scheduler.runCurrent()
            assertTrue(controller.busy.value)

            provider.blockUntil = null
            val period = PeriodSummaryCalculator.build(
                type = PeriodType.WEEK,
                today = today,
                trend = listOf(DailyPoint(today, 150, recorded = true, dayQuality = DayQuality.EXACT)),
                previousSummary = null,
                apps = emptyList(),
                hours = emptyList()
            )
            controller.openWithPeriod(period)
            advanceUntilIdle()
            assertEquals(2, provider.chatCalls)
            assertTrue(controller.messages.value.any { it.text.contains("本周") && it.role == AssistantMsgRole.USER })
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `quickPrompts exposes curated scrollable sets for both offline and online modes`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val context: Context = ApplicationProvider.getApplicationContext()
            val prefsFile = File(context.filesDir, "asst_prompts_${System.nanoTime()}.preferences_pb")
            val store = SettingsStore(PreferenceDataStoreFactory.create(scope = backgroundScope) { prefsFile })
            val aiScope = TestScope(dispatcher + SupervisorJob())
            val keyStore = AssistantTestKeyStore()
            val provider = FakeChatAiProvider()
            val ai = AiAnalysisController(aiScope, store, keyStore, provider, onNotice = {})
            ai.observeSettings(store)
            advanceUntilIdle()

            val controller = AssistantController(aiScope, FakeChatRepository(today), ai, provider, { today }, { 240 })

            val offline = controller.quickPrompts()
            assertEquals(AssistantController.OFFLINE_QUICK_PROMPTS, offline)
            assertEquals(9, offline.size)
            assertEquals(offline.distinct().size, offline.size)

            ai.setEnabled(true)
            ai.selectPreset(AiProviderPreset.DEEPSEEK)
            ai.saveConfig("https://api.deepseek.com/v1", "deepseek-chat", "sk-test-prompts", AiApiProtocol.OPENAI_COMPATIBLE, null)
            advanceUntilIdle()

            val online = controller.quickPrompts()
            assertEquals(AssistantController.ONLINE_QUICK_PROMPTS, online)
            assertEquals(9, online.size)
            assertEquals(online.distinct().size, online.size)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
