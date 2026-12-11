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
import kotlinx.coroutines.launch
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
 * 真实 ViewModel + DataStore + PeriodReminderWorker.runReminderWork + ReminderSyncCoordinator 全链路并发回归：
 * 1. Worker 暂停在统计查询期间，用户关闭提醒 -> 通知绝不发出、不写去重键、不复活排程；
 * 2. DataStore 写盘抛出 IOException -> 不提交排程、回滚 UI 开关并给出失败提示；
 * 3. 通知实际投递失败 -> 不写入去重键，保留后续补发机会；
 * 4. 周四开启周提醒 -> 原子预置上周去重键，周五冷启动 `allowCatchUp = true` 不会突兀补发上周总结。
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
        var pauseNextWrite: Boolean = false
        var failNextWrite: Boolean = false
        val writeEntered = CompletableDeferred<Unit>()
        val writeRelease = CompletableDeferred<Unit>()

        override val data: Flow<Preferences> get() = delegate.data

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            if (failNextWrite) {
                failNextWrite = false
                throw IOException("simulated disk full")
            }
            if (pauseNextWrite) {
                pauseNextWrite = false
                writeEntered.complete(Unit)
                writeRelease.await()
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
        val gatingStore = GatingDataStore(rawStore)
        val settings = SettingsStore(gatingStore)
        try {
            // 初始：每周提醒已持久化为开启
            settings.setReminderConfig(weeklyEnabled = true, monthlyEnabled = false, hour = 20, minute = 0)
            advanceUntilIdle()

            val appliedActions = mutableListOf<String>()
            val postedNotifications = mutableListOf<String>()
            val summaryEntered = CompletableDeferred<Unit>()
            val summaryRelease = CompletableDeferred<Unit>()
            val now = LocalDateTime.of(2026, 12, 7, 20, 5) // 周一 20:05，上周总结已到期

            val vm = AppViewModel(
                repository = EmptyUsageRepository(),
                settings = settings,
                onReminderConfigChanged = { cfg ->
                    // 与生产 AppNav 一致，走真实 PeriodReminderScheduler 的协调器语义
                    val delay = PeriodReminderPolicy.scheduleDelayMillis(
                        now = now,
                        config = cfg,
                        allowCatchUp = false
                    )
                    appliedActions += if (delay == null) "CANCEL" else "SCHEDULE:$delay"
                },
                todayProvider = { LocalDate.of(2026, 12, 7) }
            )
            advanceUntilIdle()
            assertTrue(vm.weeklyReminderEnabled.value)

            // 1. 启动真实 Worker 核心流程，并在 repository.summary() 阶段挂起
            val workerJob = async {
                PeriodReminderWorker.runReminderWork(
                    now = now,
                    captureToken = PeriodReminderScheduler::captureWorkerToken,
                    isTokenValid = PeriodReminderScheduler::isWorkerTokenValid,
                    readConfig = {
                        ReminderConfig(
                            weeklyEnabled = settings.weeklyReminderEnabled.first(),
                            monthlyEnabled = settings.monthlyReminderEnabled.first(),
                            hour = settings.reminderHour.first(),
                            minute = settings.reminderMinute.first()
                        )
                    },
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
                    },
                    reschedule = { _, _, observedToken ->
                        if (PeriodReminderScheduler.isWorkerTokenValid(observedToken)) {
                            appliedActions += "STALE_WORKER_RESCHEDULE"
                        }
                    }
                )
            }
            advanceUntilIdle()
            summaryEntered.await()

            // 2. 在 Worker 挂起查统计期间，用户在 UI 关闭每周提醒（即使 DataStore 写盘挂起也会立即使旧 Worker 失效）
            gatingStore.pauseNextWrite = true
            vm.setWeeklyReminderEnabled(false)
            advanceUntilIdle()
            gatingStore.writeEntered.await()

            // 3. 此时放行 Worker 统计查询：因 UI 已登记权威变更，Worker 必须立刻中止，不得发通知！
            summaryRelease.complete(Unit)
            workerJob.await()
            assertTrue("用户关闭提醒后旧 Worker 绝不能发送通知", postedNotifications.isEmpty())
            assertNull("未发通知不得写入去重键", settings.lastWeeklyReminderKey.first())

            // 4. 放行 DataStore 写入：最终配置为关闭且排程为 CANCEL
            gatingStore.writeRelease.complete(Unit)
            advanceUntilIdle()
            assertFalse(settings.weeklyReminderEnabled.first())
            assertEquals(listOf("CANCEL"), appliedActions)
        } finally {
            dsScope.cancel()
        }
    }

    @Test
    fun `DataStore 写入失败时不得提交新排程并回滚 UI 状态`() = runTest {
        val dsScope = CoroutineScope(SupervisorJob() + testDispatcher)
        val rawStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempFolder.root, "datastore_fail.preferences_pb") }
        )
        val gatingStore = GatingDataStore(rawStore)
        val settings = SettingsStore(gatingStore)
        try {
            settings.setReminderConfig(weeklyEnabled = true, monthlyEnabled = false, hour = 20, minute = 0)
            advanceUntilIdle()

            var scheduleCallbacks = 0
            val vm = AppViewModel(
                repository = EmptyUsageRepository(),
                settings = settings,
                onReminderConfigChanged = { scheduleCallbacks++ },
                todayProvider = { LocalDate.of(2026, 12, 10) }
            )
            advanceUntilIdle()
            assertTrue(vm.weeklyReminderEnabled.value)

            // 注入磁盘写入异常后尝试关闭提醒
            gatingStore.failNextWrite = true
            vm.setWeeklyReminderEnabled(false)
            advanceUntilIdle()

            assertEquals("DataStore 写入失败时绝不能调用排程回调", 0, scheduleCallbacks)
            assertTrue("写入失败后 UI 开关必须回滚为持久化真值 true", vm.weeklyReminderEnabled.value)
            assertTrue("DataStore 仍保持 true", settings.weeklyReminderEnabled.first())
            assertTrue(
                "写入失败应给出明确提示",
                vm.notice.value?.contains("失败") == true
            )
        } finally {
            dsScope.cancel()
        }
    }

    @Test
    fun `通知投递失败时不写入去重键以便后续补发`() = runTest {
        val dsScope = CoroutineScope(SupervisorJob() + testDispatcher)
        val rawStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempFolder.root, "delivery_fail.preferences_pb") }
        )
        val settings = SettingsStore(rawStore)
        try {
            settings.setReminderConfig(weeklyEnabled = true, monthlyEnabled = false, hour = 20, minute = 0)
            advanceUntilIdle()

            val coordinator = ReminderSyncCoordinator()
            val now = LocalDateTime.of(2026, 12, 7, 20, 5)
            PeriodReminderWorker.runReminderWork(
                now = now,
                captureToken = coordinator::currentToken,
                isTokenValid = coordinator::isWorkerTokenValid,
                readConfig = { ReminderConfig(weeklyEnabled = true, monthlyEnabled = false, hour = 20, minute = 0) },
                readSentKeys = { settings.lastWeeklyReminderKey.first() to settings.lastMonthlyReminderKey.first() },
                hasPermission = { true },
                ensureChannel = {},
                loadAvgMinutes = { 90 },
                postNotification = { _, _ -> false }, // 模拟系统通知投递失败
                markSentKey = { type, key ->
                    if (type == PeriodType.WEEK) settings.setLastWeeklyReminderKey(key)
                },
                reschedule = { _, _, _ -> }
            )

            assertNull("通知投递失败时不得写入已发送去重键", settings.lastWeeklyReminderKey.first())
        } finally {
            dsScope.cancel()
        }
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
            val thursday = LocalDate.of(2026, 12, 10) // 2026-12-10 为周四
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

            // 周五冷启动（allowCatchUp = true）评估到期提醒：不得再突兀补发上周总结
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
