package com.screentrace.app.data.reminder

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.screentrace.app.contract.EmptyUsageRepository
import com.screentrace.app.contract.PeriodType
import com.screentrace.app.data.prefs.SettingsStore
import com.screentrace.app.ui.AppViewModel
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 真实 ViewModel + DataStore + PeriodReminderWorker.runReminderWork + ReminderReconciler 全链路回归：
 * 1. Worker 暂停在统计查询期间，用户关闭提醒 -> 通知绝不发出、不写去重键、最终排程保持 CANCEL；
 * 2. Worker 执行期间用户关闭提醒但 DataStore 写盘失败 -> UI 回滚、旧 Worker 仍正常完成并恢复持久化旧排程（不丢任务）；
 * 3. 通知投递失败 -> 不写去重键并返回重试（Result.retry），达到重试上限后转为下周期排程避免死循环；
 * 4. 周四开启周提醒 -> 原子预置上周去重键，周五冷启动 `allowCatchUp = true` 不突兀补发上周总结；
 * 5. 通知投递成功但去重键写盘失败 -> 不崩溃、正常按真源重算下周期。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReminderViewModelDataStoreRaceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class GatingDataStore(
        private val delegate: DataStore<Preferences>
    ) : DataStore<Preferences> {
        var failNextWrite: Boolean = false

        override val data: Flow<Preferences> get() = delegate.data

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            if (failNextWrite) {
                failNextWrite = false
                throw IOException("simulated disk full")
            }
            return delegate.updateData(transform)
        }
    }

    @Test
    fun `Worker 暂停在统计查询期间用户关闭提醒时不得发送过期通知也不得复活排程`() = runTest {
        val dsScope = CoroutineScope(SupervisorJob() + testDispatcher)
        val rawStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempFolder.root, "worker_summary_race.preferences_pb") }
        )
        val settings = SettingsStore(rawStore)
        try {
            settings.setReminderConfig(weeklyEnabled = true, monthlyEnabled = false, hour = 20, minute = 0)
            advanceUntilIdle()

            val reconciler = ReminderReconciler()
            val appliedActions = mutableListOf<String>()
            val postedNotifications = mutableListOf<String>()
            val summaryEntered = CompletableDeferred<Unit>()
            val summaryRelease = CompletableDeferred<Unit>()
            val now = LocalDateTime.of(2026, 12, 7, 20, 5) // 周一 20:05

            suspend fun runReconcile() {
                reconciler.reconcile(
                    readState = {
                        Triple(
                            settings.readReminderConfig(),
                            settings.lastWeeklyReminderKey.first(),
                            settings.lastMonthlyReminderKey.first()
                        )
                    },
                    applySchedule = { cfg, lastW, lastM ->
                        val delay = PeriodReminderPolicy.scheduleDelayMillis(
                            now = now,
                            config = cfg,
                            lastWeeklyKey = lastW,
                            lastMonthlyKey = lastM,
                            allowCatchUp = false
                        )
                        appliedActions += if (delay == null) "CANCEL" else "SCHEDULE:$delay"
                    }
                )
            }

            val vm = AppViewModel(
                repository = EmptyUsageRepository(),
                settings = settings,
                onReminderConfigChanged = { cfg ->
                    val delay = PeriodReminderPolicy.scheduleDelayMillis(now, cfg, allowCatchUp = false)
                    appliedActions += if (delay == null) "CANCEL" else "SCHEDULE:$delay"
                },
                todayProvider = { LocalDate.of(2026, 12, 7) }
            )
            advanceUntilIdle()
            assertTrue(vm.weeklyReminderEnabled.value)

            // 1. Worker 启动并在统计查询处挂起
            val workerJob = async {
                PeriodReminderWorker.runReminderWork(
                    now = now,
                    readConfig = { settings.readReminderConfig() },
                    readSentKeys = {
                        settings.lastWeeklyReminderKey.first() to settings.lastMonthlyReminderKey.first()
                    },
                    hasPermission = { true },
                    ensureChannel = {},
                    loadAvgMinutes = {
                        summaryEntered.complete(Unit)
                        summaryRelease.await()
                        120
                    },
                    postNotification = { due, _ ->
                        postedNotifications += due.periodKey
                        true
                    },
                    markSentKey = { type, key ->
                        if (type == PeriodType.WEEK) settings.setLastWeeklyReminderKey(key)
                        true
                    },
                    reconcileNext = { runReconcile() }
                )
            }
            advanceUntilIdle()
            summaryEntered.await()

            // 2. 查询期间用户关闭每周提醒，DataStore 落盘 false 并取消排程
            vm.setWeeklyReminderEnabled(false)
            advanceUntilIdle()
            assertFalse(settings.weeklyReminderEnabled.first())

            // 3. 放行 Worker：发通知前复核 DataStore 为 false，绝不发通知；结尾重算仍保持 CANCEL
            summaryRelease.complete(Unit)
            val shouldRetry = workerJob.await()
            assertFalse(shouldRetry)
            assertTrue("用户关闭提醒后旧 Worker 绝不能发送通知", postedNotifications.isEmpty())
            assertNull("未发通知不得写入去重键", settings.lastWeeklyReminderKey.first())
            assertEquals("最终排程必须保持 CANCEL", "CANCEL", appliedActions.last())
        } finally {
            dsScope.cancel()
        }
    }

    @Test
    fun `DataStore 写入失败时回滚 UI 状态并恢复持久化旧排程且不中断在途 Worker`() = runTest {
        val dsScope = CoroutineScope(SupervisorJob() + testDispatcher)
        val rawStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempFolder.root, "datastore_fail_with_worker.preferences_pb") }
        )
        val gatingStore = GatingDataStore(rawStore)
        val settings = SettingsStore(gatingStore)
        try {
            settings.setReminderConfig(weeklyEnabled = true, monthlyEnabled = false, hour = 20, minute = 0)
            advanceUntilIdle()

            val scheduledConfigs = mutableListOf<ReminderConfig>()
            val summaryEntered = CompletableDeferred<Unit>()
            val summaryRelease = CompletableDeferred<Unit>()
            val now = LocalDateTime.of(2026, 12, 7, 20, 5)

            val vm = AppViewModel(
                repository = EmptyUsageRepository(),
                settings = settings,
                onReminderConfigChanged = { cfg -> scheduledConfigs += cfg },
                todayProvider = { LocalDate.of(2026, 12, 7) }
            )
            advanceUntilIdle()
            assertTrue(vm.weeklyReminderEnabled.value)

            // 1. Worker 正在执行统计查询
            val workerJob = async {
                PeriodReminderWorker.runReminderWork(
                    now = now,
                    readConfig = { settings.readReminderConfig() },
                    readSentKeys = {
                        settings.lastWeeklyReminderKey.first() to settings.lastMonthlyReminderKey.first()
                    },
                    hasPermission = { true },
                    ensureChannel = {},
                    loadAvgMinutes = {
                        summaryEntered.complete(Unit)
                        summaryRelease.await()
                        95
                    },
                    postNotification = { _, _ -> true },
                    markSentKey = { type, key ->
                        if (type == PeriodType.WEEK) settings.setLastWeeklyReminderKey(key)
                        true
                    },
                    reconcileNext = {
                        scheduledConfigs += settings.readReminderConfig()
                    }
                )
            }
            advanceUntilIdle()
            summaryEntered.await()

            // 2. 用户尝试关闭提醒，但 DataStore 写盘抛出 IOException
            gatingStore.failNextWrite = true
            vm.setWeeklyReminderEnabled(false)
            advanceUntilIdle()

            assertTrue("写入失败后 UI 开关必须回滚为持久化真值 true", vm.weeklyReminderEnabled.value)
            assertTrue("DataStore 仍保持 true", settings.weeklyReminderEnabled.first())
            assertTrue("写入失败应给出明确提示", vm.notice.value?.contains("失败") == true)
            assertTrue(
                "写入失败后应基于持久化旧配置恢复排程，绝不取消",
                scheduledConfigs.isNotEmpty() && scheduledConfigs.last().weeklyEnabled
            )

            // 3. 放行在途 Worker：真源仍为开启，正常完成并排入下一次任务（不丢后继任务）
            summaryRelease.complete(Unit)
            assertFalse(workerJob.await())
            assertTrue("Worker 结束后必须保留开启状态的后继排程", scheduledConfigs.last().weeklyEnabled)
        } finally {
            dsScope.cancel()
        }
    }

    @Test
    fun `通知投递失败时不写去重键并返回重试且超过上限后转为下周期排程`() = runTest {
        val dsScope = CoroutineScope(SupervisorJob() + testDispatcher)
        val rawStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempFolder.root, "delivery_fail_retry.preferences_pb") }
        )
        val settings = SettingsStore(rawStore)
        try {
            settings.setReminderConfig(weeklyEnabled = true, monthlyEnabled = false, hour = 20, minute = 0)
            advanceUntilIdle()

            val now = LocalDateTime.of(2026, 12, 7, 20, 5)
            var reconcileCount = 0

            // 第 1 次尝试（runAttemptCount = 0 < MAX_RETRY_ATTEMPTS）：通知投递失败 -> 返回 true（Result.retry）
            val shouldRetryFirst = PeriodReminderWorker.runReminderWork(
                now = now,
                runAttemptCount = 0,
                readConfig = { settings.readReminderConfig() },
                readSentKeys = { settings.lastWeeklyReminderKey.first() to settings.lastMonthlyReminderKey.first() },
                hasPermission = { true },
                ensureChannel = {},
                loadAvgMinutes = { 90 },
                postNotification = { _, _ -> false },
                markSentKey = { type, key ->
                    if (type == PeriodType.WEEK) settings.setLastWeeklyReminderKey(key)
                    true
                },
                reconcileNext = { reconcileCount++ }
            )
            assertTrue("首次投递失败应请求 WorkManager 重试当前周期", shouldRetryFirst)
            assertEquals("重试时不应急于跳过本周期", 0, reconcileCount)
            assertNull("通知投递失败时不得写入已发送去重键", settings.lastWeeklyReminderKey.first())

            // 达到重试上限（runAttemptCount = MAX_RETRY_ATTEMPTS）：停止重试并排入下周期，避免死循环
            val shouldRetryExhausted = PeriodReminderWorker.runReminderWork(
                now = now,
                runAttemptCount = PeriodReminderWorker.MAX_RETRY_ATTEMPTS,
                readConfig = { settings.readReminderConfig() },
                readSentKeys = { settings.lastWeeklyReminderKey.first() to settings.lastMonthlyReminderKey.first() },
                hasPermission = { true },
                ensureChannel = {},
                loadAvgMinutes = { 90 },
                postNotification = { _, _ -> false },
                markSentKey = { _, _ -> true },
                reconcileNext = { reconcileCount++ }
            )
            assertFalse("超过重试上限后必须停止重试避免无限循环", shouldRetryExhausted)
            assertEquals("超过重试上限后应正常排入下周期", 1, reconcileCount)
        } finally {
            dsScope.cancel()
        }
    }

    @Test
    fun `通知成功但去重键写盘失败时不崩溃且正常排入下周期`() = runTest {
        val now = LocalDateTime.of(2026, 12, 7, 20, 5)
        var reconciled = false
        val shouldRetry = PeriodReminderWorker.runReminderWork(
            now = now,
            readConfig = { ReminderConfig(weeklyEnabled = true, monthlyEnabled = false, hour = 20, minute = 0) },
            readSentKeys = { null to null },
            hasPermission = { true },
            ensureChannel = {},
            loadAvgMinutes = { 80 },
            postNotification = { _, _ -> true },
            markSentKey = { _, _ -> false }, // 模拟写盘失败
            reconcileNext = { reconciled = true }
        )
        assertFalse("通知已发但写键失败时不应反复重发通知", shouldRetry)
        assertTrue("写键失败后仍应正常重算下周期排程", reconciled)
    }

    @Test
    fun `周四新开启周提醒时预置上周去重键避免次日冷启动突兀补发`() = runTest {
        val dsScope = CoroutineScope(SupervisorJob() + testDispatcher)
        val rawStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempFolder.root, "seed_key.preferences_pb") }
        )
        val settings = SettingsStore(rawStore)
        try {
            val thursday = LocalDate.of(2026, 12, 10)
            val vm = AppViewModel(
                repository = EmptyUsageRepository(),
                settings = settings,
                todayProvider = { thursday }
            )
            advanceUntilIdle()

            vm.setWeeklyReminderEnabled(true)
            advanceUntilIdle()

            val seededKey = settings.lastWeeklyReminderKey.first()
            assertNotNull("周四新开启周提醒应预置当前已到期上周的去重键", seededKey)
            assertEquals("W:2026-11-30", seededKey)

            val fridayMorning = LocalDateTime.of(2026, 12, 11, 9, 0)
            val cfg = ReminderConfig(weeklyEnabled = true, monthlyEnabled = false, hour = 20, minute = 0)
            val delay = PeriodReminderPolicy.scheduleDelayMillis(
                now = fridayMorning,
                config = cfg,
                lastWeeklyKey = seededKey,
                allowCatchUp = true
            )
            assertEquals(
                "预置去重键后次日冷启动应正常排到下周一而非 5 秒补发",
                PeriodReminderPolicy.nextTriggerDelayMillis(fridayMorning, cfg),
                delay
            )
        } finally {
            dsScope.cancel()
        }
    }
}
