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
import com.screentrace.app.data.ai.AiKeyStore
import com.screentrace.app.data.ai.AiPromptPayload
import com.screentrace.app.data.ai.AiProvider
import com.screentrace.app.data.ai.AiRequestConfig
import com.screentrace.app.data.ai.AiResult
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
    override var apiKey: String? = initialKey
    override fun hasApiKey(): Boolean = !apiKey.isNullOrBlank()
    override fun clear() {
        apiKey = null
    }
}

private class FakeAiProvider(
    var nextTestResult: AiResult<String> = AiResult.Ok("连接成功"),
    var nextSummarizeResult: AiResult<String> = AiResult.Ok("1. 作息规律。\n2. 夜间使用较少。")
) : AiProvider {
    var testCalls = 0
    var summarizeCalls = 0
    var lastPrompt: AiPromptPayload? = null

    override suspend fun testConnection(config: AiRequestConfig): AiResult<String> {
        testCalls++
        return nextTestResult
    }

    override suspend fun summarize(config: AiRequestConfig, prompt: AiPromptPayload): AiResult<String> {
        summarizeCalls++
        lastPrompt = prompt
        return nextSummarizeResult
    }
}

/**
 * 批 14b（§7-28）：验证 AI 分析默认关闭、未配置拦截、发送前必须经预览弹窗确认、
 * 失败不影响本地 [PeriodSummary] 以及路由跳转设置子页。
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
        provider: FakeAiProvider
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
                    aiProvider = provider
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

                // 1. 默认关闭，不自动请求也不打开预览
                assertFalse(vm.aiEnabled.value)
                assertFalse(vm.aiConfigured)
                assertFalse(vm.requestAiPreview(weekPeriod))
                assertNull(vm.aiPendingPreview.value)
                assertEquals(0, provider.summarizeCalls)

                // 2. 开启但未配置时拦截请求并给提示
                vm.setAiEnabled(true)
                advanceUntilIdle()
                assertTrue(vm.aiEnabled.value)
                assertFalse(vm.requestAiPreview(weekPeriod))
                assertNotNull(vm.notice.value)
                assertEquals(0, provider.summarizeCalls)

                // 3. 保存完整 HTTPS 配置并测试连接
                vm.saveAiConfig("https://api.example.com/v1", "gpt-4o-mini", "sk-12345")
                advanceUntilIdle()
                assertTrue(vm.aiApiKeySaved.value)
                assertTrue(vm.aiConfigured)
                vm.testAiConnection()
                advanceUntilIdle()
                assertEquals(1, provider.testCalls)
                assertEquals(true to "连接成功", vm.aiTestStatus.value)

                // 4. 请求预览仅展示脱敏 payload，未确认不发网；取消后仍 0 次调用
                assertTrue(vm.requestAiPreview(weekPeriod))
                val preview = vm.aiPendingPreview.value
                assertNotNull(preview)
                assertFalse(preview!!.payload.userPrompt.contains("阅读器"))
                assertFalse(preview.payload.userPrompt.contains("com.sample.reader"))
                assertEquals(0, provider.summarizeCalls)

                vm.dismissAiPreview()
                assertNull(vm.aiPendingPreview.value)
                assertEquals(0, provider.summarizeCalls)

                // 5. 确认发送后才调用一次 provider，且结果按 PeriodRange 隔离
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

                // 6. 请求失败仅记录错误文案，不影响已有数据或其它周期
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

                // 7. 清除密钥后 aiConfigured 立即恢复 false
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
        val keyStore = FakeAiKeyStore("sk-valid")
        val provider = FakeAiProvider()
        val (vmStore, vm) = buildVm(null, keyStore, provider)
        try {
            runTest(dispatcher) {
                vm.setAiEnabled(true)
                assertTrue(vm.saveAiConfig("https://api.example.com/v1", "gpt-4o-mini", null))
                assertTrue(vm.aiConfigured)

                // P2-1：非法或 http 明文地址禁止写入状态与密钥库，且不覆写已有的 HTTPS 配置
                assertFalse(vm.saveAiConfig("http://api.example.com/v1", "evil-model", "sk-bad"))
                assertEquals("https://api.example.com/v1", vm.aiBaseUrl.value)
                assertEquals("gpt-4o-mini", vm.aiModel.value)
                assertEquals("sk-valid", keyStore.apiKey)
                assertTrue(vm.aiTestStatus.value?.first == false)

                // P1-1：UnconfinedTestDispatcher 下同步返回的 summarize 不抛 UninitializedPropertyAccessException
                val period = samplePeriod(PeriodType.WEEK)
                assertTrue(vm.requestAiPreview(period))
                vm.confirmAiSummarize()
                assertEquals(1, provider.summarizeCalls)
                assertEquals("1. 作息规律。\n2. 夜间使用较少。", vm.aiPeriodStates.value[period.range]?.content)
                assertFalse(vm.aiPeriodStates.value[period.range]?.loading == true)

                // 完成后立即允许同一周期再次发起请求（无残留已完成 Job）
                assertTrue(vm.requestAiPreview(period))
                vm.confirmAiSummarize()
                assertEquals(2, provider.summarizeCalls)
            }
        } finally {
            vmStore.clear()
            Dispatchers.resetMain()
        }
    }
}
