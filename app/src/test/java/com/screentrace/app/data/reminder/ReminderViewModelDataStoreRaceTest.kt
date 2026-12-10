package com.screentrace.app.data.reminder

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.screentrace.app.contract.EmptyUsageRepository
import com.screentrace.app.data.prefs.SettingsStore
import com.screentrace.app.ui.AppViewModel
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 真实 ViewModel + DataStore + ReminderSyncCoordinator 联动并发回归：
 * 验证用户关闭提醒且 DataStore 写盘挂起期间，旧 Worker 读到旧值后绝不能在写盘完成后复活排程。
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
        val writeEntered = CompletableDeferred<Unit>()
        val writeRelease = CompletableDeferred<Unit>()

        override val data: Flow<Preferences> get() = delegate.data

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            if (pauseNextWrite) {
                pauseNextWrite = false
                writeEntered.complete(Unit)
                writeRelease.await()
            }
            return delegate.updateData(transform)
        }
    }

    @Test
    fun `DataStore 写盘挂起期间启动的旧 Worker 在关闭提醒后不得复活排程`() = runTest {
        val dsScope = CoroutineScope(SupervisorJob() + testDispatcher)
        val rawStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempFolder.root, "reminder_race.preferences_pb") }
        )
        val gatingStore = GatingDataStore(rawStore)
        val settings = SettingsStore(gatingStore)
        try {
            // 初始状态：每周提醒已开启并已持久化到真实 DataStore
            settings.setWeeklyReminderEnabled(true)
            advanceUntilIdle()
            assertTrue(settings.weeklyReminderEnabled.first())

            val coordinator = ReminderSyncCoordinator()
            val appliedActions = mutableListOf<String>()
            val now = LocalDateTime.of(2026, 12, 7, 21, 0)

            val vm = AppViewModel(
                repository = EmptyUsageRepository(),
                settings = settings,
                onReminderConfigChanged = { cfg ->
                    val token = coordinator.nextToken()
                    dsScope.launch {
                        coordinator.submit(
                            token = token,
                            readKeys = { null to null },
                            applySchedule = { lastW, lastM ->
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
                },
                todayProvider = { LocalDate.of(2026, 12, 7) }
            )
            advanceUntilIdle()
            assertTrue("ViewModel 应已加载 DataStore 中的开启状态", vm.weeklyReminderEnabled.value)

            // 1. 暂停下一次 DataStore 写入，然后用户在 UI 关闭每周提醒
            gatingStore.pauseNextWrite = true
            vm.setWeeklyReminderEnabled(false)
            advanceUntilIdle()
            gatingStore.writeEntered.await()

            // DataStore 尚未落盘前，调度器不应提前提交并归零在途状态
            assertTrue("写盘完成前不得提前提交排程", appliedActions.isEmpty())

            // 2. 在 DataStore 写盘完成前，Worker 启动：抓取当前基线 token 并读到旧值 true
            val workerObservedToken = coordinator.currentToken()
            val workerReadWeekly = settings.weeklyReminderEnabled.first()
            assertTrue("DataStore 写入挂起时 Worker 读到旧值 true", workerReadWeekly)

            // 3. 放行 DataStore 写入：真实落盘 false 后触发 onReminderConfigChanged -> 签发新 token 并取消排程
            gatingStore.writeRelease.complete(Unit)
            advanceUntilIdle()
            assertFalse("DataStore 必须已持久化为关闭", settings.weeklyReminderEnabled.first())
            assertEquals(listOf("CANCEL"), appliedActions)

            // 4. 此时旧 Worker 试图用旧值 true 重排下一周：必须被协调器拦截，最终仍保持 CANCEL
            val workerApplied = coordinator.submitFromWorker(workerObservedToken) {
                appliedActions += "STALE_WORKER_RESCHEDULE"
            }
            assertFalse("写盘前启动的旧 Worker 不得复活已关闭的提醒", workerApplied)
            assertEquals(listOf("CANCEL"), appliedActions)
        } finally {
            dsScope.cancel()
        }
    }
}
