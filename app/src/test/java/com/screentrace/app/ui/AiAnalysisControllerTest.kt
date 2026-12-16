package com.screentrace.app.ui

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import com.screentrace.app.contract.AppCategory
import com.screentrace.app.contract.AppUsage
import com.screentrace.app.contract.DailyPoint
import com.screentrace.app.contract.DayQuality
import com.screentrace.app.contract.EmptyUsageRepository
import com.screentrace.app.contract.PeriodSummary
import com.screentrace.app.contract.PeriodSummaryCalculator
import com.screentrace.app.contract.PeriodType
import com.screentrace.app.data.ai.AiAnalysisStyle
import com.screentrace.app.data.ai.AiApiProtocol
import com.screentrace.app.data.ai.AiKeyStore
import com.screentrace.app.data.ai.AiPromptPayload
import com.screentrace.app.data.ai.AiProvider
import com.screentrace.app.data.ai.AiProviderPreset
import com.screentrace.app.data.ai.AiRequestConfig
import com.screentrace.app.data.ai.AiResult
import com.screentrace.app.data.ai.AiStreamDelta
import com.screentrace.app.data.ai.AiSummaryOutcome
import com.screentrace.app.data.ai.AiSummaryStore
import com.screentrace.app.data.ai.FileAiSummaryStore
import com.screentrace.app.data.prefs.SettingsStore
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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

private class FakeAiKeyStore(initialKey: String? = null) : AiKeyStore {
    private val scoped = LinkedHashMap<String, String>()
    override var apiKey: String? = initialKey

    override fun hasApiKey(): Boolean = !apiKey.isNullOrBlank() || scoped.isNotEmpty()
    override fun clear() {
        apiKey = null
        scoped.clear()
    }

    override fun getApiKey(profileId: String): String? =
        scoped[profileId] ?: if (profileId == AiProviderPreset.CUSTOM.id) apiKey else null

    override fun setApiKey(profileId: String, value: String?) {
        val clean = value?.trim()
        if (clean.isNullOrEmpty()) {
            scoped.remove(profileId)
            if (profileId == AiProviderPreset.CUSTOM.id) apiKey = null
        } else {
            scoped[profileId] = clean
        }
    }

    override fun hasApiKey(profileId: String): Boolean = !getApiKey(profileId).isNullOrBlank()

    override fun clear(profileId: String) {
        scoped.remove(profileId)
        if (profileId == AiProviderPreset.CUSTOM.id) apiKey = null
    }

    override fun savedProfileIds(): Set<String> {
        val ids = LinkedHashSet(scoped.keys)
        if (!apiKey.isNullOrBlank()) ids.add(AiProviderPreset.CUSTOM.id)
        return ids
    }

    override fun migrateLegacyKeyTo(profileId: String): Boolean {
        val legacy = apiKey?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val hadExisting = !scoped[profileId].isNullOrBlank()
        if (!hadExisting) {
            scoped[profileId] = legacy
        }
        apiKey = null
        return !hadExisting
    }
}

private class FakeAiProvider(
    var nextTestResult: AiResult<String> = AiResult.Ok("连接成功"),
    var nextSummarizeResult: AiResult<String> = AiResult.Ok("1. 作息规律。\n2. 夜间使用较少。"),
    var nextModelsResult: AiResult<List<String>> = AiResult.Ok(listOf("deepseek-chat", "deepseek-reasoner"))
) : AiProvider {
    var testCalls = 0
    var summarizeCalls = 0
    var fetchModelsCalls = 0
    var lastPrompt: AiPromptPayload? = null
    var lastConfig: AiRequestConfig? = null

    override suspend fun testConnection(config: AiRequestConfig): AiResult<String> {
        testCalls++
        lastConfig = config
        return nextTestResult
    }

    override suspend fun fetchModels(config: AiRequestConfig): AiResult<List<String>> {
        fetchModelsCalls++
        lastConfig = config
        return nextModelsResult
    }

    override suspend fun summarize(config: AiRequestConfig, prompt: AiPromptPayload): AiResult<String> {
        summarizeCalls++
        lastConfig = config
        lastPrompt = prompt
        return nextSummarizeResult
    }

    override suspend fun summarizeStream(
        config: AiRequestConfig,
        prompt: AiPromptPayload,
        onDelta: suspend (AiStreamDelta) -> Unit
    ): AiResult<AiSummaryOutcome> {
        summarizeCalls++
        lastConfig = config
        lastPrompt = prompt
        return when (val res = nextSummarizeResult) {
            is AiResult.Ok -> {
                onDelta(AiStreamDelta(contentChunk = res.value))
                AiResult.Ok(AiSummaryOutcome(content = res.value, reasoning = "思考摘要"))
            }
            is AiResult.Error -> res
        }
    }
}

/**
 * 批 14b / AI 2.0（§7-28）：验证 AI 分析默认关闭、多预设隔离切换、拉取模型列表、
 * 流式输出与本地缓存落盘重载、发送前必须经预览弹窗确认以及 HTTPS 校验。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AiAnalysisControllerTest {

    private fun samplePeriod(
        type: PeriodType = PeriodType.WEEK,
        today: LocalDate = LocalDate.of(2026, 12, 16)
    ): PeriodSummary = PeriodSummaryCalculator.build(
        type = type,
        today = today,
        trend = listOf(
            DailyPoint(today.minusDays(2), 130, recorded = true, dayQuality = DayQuality.EXACT),
            DailyPoint(today.minusDays(1), 170, recorded = true, dayQuality = DayQuality.EXACT)
        ),
        previousSummary = null,
        apps = listOf(AppUsage(today.minusDays(1), "com.sample.reader", "阅读器", 110, 4, AppCategory.TOOLS)),
        hours = emptyList()
    )

    private fun buildVm(
        store: SettingsStore?,
        keyStore: FakeAiKeyStore,
        provider: FakeAiProvider,
        summaryStore: AiSummaryStore? = null
    ): Pair<ViewModelStore, AppViewModel> {
        val vmStore = ViewModelStore()
        val owner = object : ViewModelStoreOwner {
            override val viewModelStore: ViewModelStore = vmStore
        }
        val factory = viewModelFactory {
            initializer {
                AppViewModel(
                    repository = EmptyUsageRepository(),
                    settings = store,
                    aiKeyStore = keyStore,
                    aiProvider = provider,
                    aiSummaryStore = summaryStore
                )
            }
        }
        val vm = ViewModelProvider(owner, factory)[AppViewModel::class.java]
        return vmStore to vm
    }

    @Test
    fun `ai is disabled by default and requires explicit enable config and preview confirm`() {
        val dispatcher = StandardTestDispatcher()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefsFile = File.createTempFile("ai-ctrl-", ".preferences_pb", context.cacheDir)
        Dispatchers.setMain(dispatcher)
        val store = SettingsStore(
            dataStore = PreferenceDataStoreFactory.create { prefsFile },
            defaultDeviceName = "TestPhone"
        )
        val keyStore = FakeAiKeyStore()
        val provider = FakeAiProvider()
        val (vmStore, vm) = buildVm(store, keyStore, provider)
        try {
            runTest(dispatcher) {
                advanceUntilIdle()
                val weekPeriod = samplePeriod(PeriodType.WEEK)

                assertFalse(vm.aiEnabled.value)
                assertFalse(vm.aiConfigured)
                assertFalse(vm.requestAiPreview(weekPeriod))
                assertNull(vm.aiPendingPreview.value)
                assertEquals(0, provider.summarizeCalls)

                vm.setAiEnabled(true)
                advanceUntilIdle()
                assertTrue(vm.aiEnabled.value)
                assertFalse(vm.requestAiPreview(weekPeriod))
                assertNotNull(vm.notice.value)
                assertEquals(0, provider.summarizeCalls)

                vm.saveAiConfig("https://api.example.com/v1", "gpt-4o-mini", "sk-12345")
                advanceUntilIdle()
                assertTrue(vm.aiApiKeySaved.value)
                assertTrue(vm.aiConfigured)
                vm.testAiConnection()
                advanceUntilIdle()
                assertEquals(1, provider.testCalls)
                assertEquals(true to "连接成功", vm.aiTestStatus.value)

                assertTrue(vm.requestAiPreview(weekPeriod))
                val preview = vm.aiPendingPreview.value
                assertNotNull(preview)
                assertFalse(preview!!.payload.userPrompt.contains("阅读器"))
                assertFalse(preview.payload.userPrompt.contains("com.sample.reader"))
                assertEquals(0, provider.summarizeCalls)

                vm.dismissAiPreview()
                assertNull(vm.aiPendingPreview.value)
                assertEquals(0, provider.summarizeCalls)

                assertTrue(vm.requestAiPreview(weekPeriod))
                vm.confirmAiSummarize()
                advanceUntilIdle()
                assertEquals(1, provider.summarizeCalls)
                assertEquals(
                    "1. 作息规律。\n2. 夜间使用较少。",
                    vm.aiPeriodStates.value[weekPeriod.range]?.content
                )

                val monthPeriod = samplePeriod(PeriodType.MONTH)
                assertNull(vm.aiPeriodStates.value[monthPeriod.range])

                provider.nextSummarizeResult = AiResult.Error("请求失败（HTTP 429），请稍后重试")
                assertTrue(vm.requestAiPreview(monthPeriod))
                vm.confirmAiSummarize()
                advanceUntilIdle()
                assertEquals(2, provider.summarizeCalls)
                assertEquals(
                    "请求失败（HTTP 429），请稍后重试",
                    vm.aiPeriodStates.value[monthPeriod.range]?.error
                )
                assertEquals(
                    "1. 作息规律。\n2. 夜间使用较少。",
                    vm.aiPeriodStates.value[weekPeriod.range]?.content
                )

                vm.clearAiApiKey()
                advanceUntilIdle()
                assertFalse(vm.aiApiKeySaved.value)
                assertFalse(vm.aiConfigured)
            }
        } finally {
            vmStore.clear()
            Dispatchers.resetMain()
            prefsFile.delete()
        }
    }

    @Test
    fun `preset switching isolates keys and protocols while summary cache persists across viewmodels`() {
        val dispatcher = StandardTestDispatcher()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefsFile = File.createTempFile("ai-preset-", ".preferences_pb", context.cacheDir)
        val cacheFile = File.createTempFile("ai-cache-", ".json", context.cacheDir).apply { delete() }
        Dispatchers.setMain(dispatcher)
        val store = SettingsStore(
            dataStore = PreferenceDataStoreFactory.create { prefsFile },
            defaultDeviceName = "TestPhone"
        )
        val keyStore = FakeAiKeyStore()
        val provider = FakeAiProvider()
        val summaryStore = FileAiSummaryStore(cacheFile, ioDispatcher = dispatcher)
        val (vmStore1, vm1) = buildVm(store, keyStore, provider, summaryStore)
        val period = samplePeriod(PeriodType.WEEK)
        try {
            runTest(dispatcher) {
                advanceUntilIdle()
                vm1.setAiEnabled(true)
                vm1.saveAiConfig(
                    baseUrl = "https://api.deepseek.com/v1",
                    model = "deepseek-chat",
                    apiKey = "sk-ds-111",
                    protocol = AiApiProtocol.OPENAI_COMPATIBLE,
                    customInstruction = "少用深夜刷视频"
                )
                advanceUntilIdle()

                // 切换到 Gemini 预设并配置独立密钥，不覆盖 DeepSeek
                vm1.selectAiPreset(AiProviderPreset.GEMINI)
                advanceUntilIdle()
                assertFalse(vm1.aiApiKeySaved.value)
                assertEquals(AiApiProtocol.GEMINI_NATIVE, vm1.aiProtocol.value)
                assertEquals("gemini-2.5-flash", vm1.aiModel.value)

                vm1.fetchAiModels(apiKey = "AIza-gem-222")
                advanceUntilIdle()
                assertEquals(1, provider.fetchModelsCalls)
                assertEquals(listOf("deepseek-chat", "deepseek-reasoner"), vm1.aiFetchedModels.value)

                vm1.saveAiConfig(
                    baseUrl = AiProviderPreset.GEMINI.defaultBaseUrl,
                    model = "gemini-2.5-flash",
                    apiKey = "AIza-gem-222",
                    protocol = AiApiProtocol.GEMINI_NATIVE,
                    customInstruction = null
                )
                advanceUntilIdle()
                assertEquals(setOf("deepseek", "gemini"), vm1.aiSavedPresetIds.value)

                // 切回 DeepSeek，配置与密钥原样保持
                vm1.selectAiPreset(AiProviderPreset.DEEPSEEK)
                advanceUntilIdle()
                assertTrue(vm1.aiApiKeySaved.value)
                assertEquals("deepseek-chat", vm1.aiModel.value)

                // 切换视角生成点评并验证落盘持久化
                vm1.setAiAnalysisStyle(AiAnalysisStyle.SLEEP)
                advanceUntilIdle()
                assertTrue(vm1.requestAiPreview(period))
                assertTrue(vm1.aiPendingPreview.value!!.payload.systemPrompt.contains("作息熬夜"))
                vm1.confirmAiSummarize()
                advanceUntilIdle()
                assertEquals("1. 作息规律。\n2. 夜间使用较少。", vm1.aiPeriodStates.value[period.range]?.content)
            }
        } finally {
            vmStore1.clear()
        }

        // 重建 ViewModel，验证历史点评从 FileAiSummaryStore 秒回填
        val (vmStore2, vm2) = buildVm(store, keyStore, provider, FileAiSummaryStore(cacheFile, ioDispatcher = dispatcher))
        try {
            runTest(dispatcher) {
                advanceUntilIdle()
                val restored = vm2.aiPeriodStates.value[period.range]
                assertNotNull(restored)
                assertEquals("1. 作息规律。\n2. 夜间使用较少。", restored?.content)
                assertEquals("deepseek-chat", restored?.model)
                assertEquals(AiAnalysisStyle.SLEEP.id, restored?.styleId)
            }
        } finally {
            vmStore2.clear()
            Dispatchers.resetMain()
            prefsFile.delete()
            cacheFile.delete()
        }
    }

    @Test
    fun `openAiSettings routes directly to settings AI category`() {
        val dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        val (vmStore, vm) = buildVm(null, FakeAiKeyStore(), FakeAiProvider())
        try {
            runTest(dispatcher) {
                vm.selectMain(AppPage.Stats)
                vm.openAiSettings()
                assertTrue(vm.page.value is AppPage.Settings)
                assertEquals(SettingsCategory.AI, vm.settingsCategory.value)

                vm.goBack()
                assertTrue(vm.page.value is AppPage.Settings)
                assertNull(vm.settingsCategory.value)
                vm.goBack()
                assertEquals(AppPage.Stats, vm.page.value)
            }
        } finally {
            vmStore.clear()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `confirmSummarize handles immediate dispatch safely and saveAiConfig rejects plaintext http`() {
        val dispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(dispatcher)
        val keyStore = FakeAiKeyStore().apply { setApiKey(AiProviderPreset.DEEPSEEK.id, "sk-valid") }
        val provider = FakeAiProvider()
        val (vmStore, vm) = buildVm(null, keyStore, provider)
        try {
            runTest(dispatcher) {
                vm.setAiEnabled(true)
                assertTrue(vm.saveAiConfig("https://api.example.com/v1", "gpt-4o-mini", null))
                assertTrue(vm.aiConfigured)

                assertFalse(vm.saveAiConfig("http://api.example.com/v1", "evil-model", "sk-bad"))
                assertEquals("https://api.example.com/v1", vm.aiBaseUrl.value)
                assertEquals("gpt-4o-mini", vm.aiModel.value)
                assertEquals("sk-valid", keyStore.getApiKey(vm.aiActivePreset.value.id))
                assertTrue(vm.aiTestStatus.value?.first == false)

                val period = samplePeriod(PeriodType.WEEK)
                assertTrue(vm.requestAiPreview(period))
                vm.confirmAiSummarize()
                assertEquals(1, provider.summarizeCalls)
                assertEquals("1. 作息规律。\n2. 夜间使用较少。", vm.aiPeriodStates.value[period.range]?.content)
                assertFalse(vm.aiPeriodStates.value[period.range]?.loading == true)

                assertTrue(vm.requestAiPreview(period))
                vm.confirmAiSummarize()
                assertEquals(2, provider.summarizeCalls)
            }
        } finally {
            vmStore.clear()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `legacy single key migrates deterministically and never leaks across presets or device scopes`() {
        val dispatcher = StandardTestDispatcher()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefsFile = File.createTempFile("ai-legacy-mig-", ".preferences_pb", context.cacheDir)
        val cacheFile = File.createTempFile("ai-device-cache-", ".json", context.cacheDir).apply { delete() }
        Dispatchers.setMain(dispatcher)
        val store = SettingsStore(
            dataStore = PreferenceDataStoreFactory.create { prefsFile },
            defaultDeviceName = "LocalPhone"
        )
        val keyStore = FakeAiKeyStore(initialKey = "sk-legacy-openai-only")
        val provider = FakeAiProvider()
        val summaryStore = FileAiSummaryStore(cacheFile)
        val period = samplePeriod(PeriodType.WEEK)

        // 先模拟 Phase 3 升级前仅写过旧版 URL + Model + 单密钥
        kotlinx.coroutines.runBlocking {
            store.setAiEnabled(true)
            store.setAiConfig("https://api.openai.com/v1", "gpt-4o-mini")
        }

        val (vmStore, vm) = buildVm(store, keyStore, provider, summaryStore)
        try {
            runTest(dispatcher) {
                advanceUntilIdle()
                // P1-1：自动归位到 OpenAI 并消费掉旧密钥，不再保留悬空旧键
                assertEquals(AiProviderPreset.OPENAI, vm.aiActivePreset.value)
                assertTrue(vm.aiApiKeySaved.value)
                assertNull(keyStore.apiKey)
                assertEquals("sk-legacy-openai-only", keyStore.getApiKey(AiProviderPreset.OPENAI.id))

                // 切到 DeepSeek / Gemini，绝不显示已保存也不发走 OpenAI 密钥
                vm.selectAiPreset(AiProviderPreset.DEEPSEEK)
                advanceUntilIdle()
                assertFalse(vm.aiApiKeySaved.value)
                assertFalse(vm.aiConfigured)
                vm.testAiConnection()
                advanceUntilIdle()
                assertEquals(0, provider.testCalls)

                vm.selectAiPreset(AiProviderPreset.OPENAI)
                advanceUntilIdle()
                assertTrue(vm.aiApiKeySaved.value)

                // P2-1：本机生成的点评在切换到远端设备后不得串台展示
                assertTrue(vm.requestAiPreview(period))
                vm.confirmAiSummarize()
                advanceUntilIdle()
                assertEquals("1. 作息规律。\n2. 夜间使用较少。", vm.aiPeriodStates.value[period.range]?.content)

                kotlinx.coroutines.runBlocking { store.setCurrentDeviceId("remote-device-99") }
                advanceUntilIdle()
                assertNull(vm.aiPeriodStates.value[period.range])

                // 切回本机，本机点评恢复展示
                kotlinx.coroutines.runBlocking { store.setCurrentDeviceId("") }
                advanceUntilIdle()
                assertEquals("1. 作息规律。\n2. 夜间使用较少。", vm.aiPeriodStates.value[period.range]?.content)
            }
        } finally {
            vmStore.clear()
            Dispatchers.resetMain()
            prefsFile.delete()
            cacheFile.delete()
        }
    }
}
