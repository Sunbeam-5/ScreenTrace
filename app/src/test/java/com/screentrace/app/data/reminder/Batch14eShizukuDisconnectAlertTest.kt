package com.screentrace.app.data.reminder

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.screentrace.app.contract.EmptyUsageRepository
import com.screentrace.app.data.backup.BackupCodec
import com.screentrace.app.data.backup.BackupRepository
import com.screentrace.app.data.db.PullLogEntity
import com.screentrace.app.data.db.ScreenTraceDatabase
import com.screentrace.app.data.prefs.SettingsStore
import com.screentrace.app.data.pull.ProviderStatus
import com.screentrace.app.data.pull.PullChannel
import com.screentrace.app.ui.AppPage
import com.screentrace.app.ui.AppViewModel
import com.screentrace.app.ui.SettingsCategory
import java.io.File
import java.time.LocalDateTime
import java.time.LocalTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 批 14e（1A/2A/3A）：Shizuku 掉线 / 重启主动提醒策略与存储回归测试（M-14E1 ~ M-14E5）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class Batch14eShizukuDisconnectAlertTest {

    private lateinit var appContext: Context
    private lateinit var db: ScreenTraceDatabase
    private lateinit var storeScope: CoroutineScope
    private lateinit var storeFile: File
    private lateinit var settings: SettingsStore

    private val hourMs = 3600L * 1000L
    private val baseMs = 1_796_000_000_000L

    @Before
    fun setUp() {
        appContext = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(
            appContext,
            ScreenTraceDatabase::class.java
        )
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        storeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        storeFile = File.createTempFile("b14e_settings_", ".preferences_pb")
        storeFile.delete()
        val ds = PreferenceDataStoreFactory.create(scope = storeScope) { storeFile }
        settings = SettingsStore(ds, defaultDeviceName = "RedmiTest")
    }

    @After
    fun tearDown() {
        db.close()
        storeScope.cancel()
        storeFile.delete()
    }

    @Test
    fun `M-14E1 策略核心门禁_开关与历史Shizuku与状态与24h阈值`() {
        val daytime = LocalTime.of(10, 30)
        val now = baseMs + 25 * hourMs

        // 1) 关闭状态绝不触发
        assertEquals(
            ShizukuDisconnectAlertDecision.Skip(SkipReason.DISABLED),
            ShizukuDisconnectAlertPolicy.evaluate(
                enabled = false,
                shizukuStatus = ProviderStatus.TEMPORARILY_UNAVAILABLE,
                lastShizukuOkMs = baseMs,
                lastAlertSentMs = null,
                nowMs = now,
                nowLocalTime = daytime
            )
        )
        // 2) 从未成功使用过 Shizuku（纯降级通道用户）绝不打扰
        assertEquals(
            ShizukuDisconnectAlertDecision.Skip(SkipReason.NEVER_USED_SHIZUKU),
            ShizukuDisconnectAlertPolicy.evaluate(
                enabled = true,
                shizukuStatus = ProviderStatus.NOT_INSTALLED,
                lastShizukuOkMs = null,
                lastAlertSentMs = null,
                nowMs = now,
                nowLocalTime = daytime
            )
        )
        // 3) 当前 Shizuku 可用时不触发
        assertEquals(
            ShizukuDisconnectAlertDecision.Skip(SkipReason.SHIZUKU_AVAILABLE),
            ShizukuDisconnectAlertPolicy.evaluate(
                enabled = true,
                shizukuStatus = ProviderStatus.AVAILABLE,
                lastShizukuOkMs = baseMs,
                lastAlertSentMs = null,
                nowMs = now,
                nowLocalTime = daytime
            )
        )
        // 4) 断连未满 24 小时（23h59m）不触发
        assertEquals(
            ShizukuDisconnectAlertDecision.Skip(SkipReason.WITHIN_THRESHOLD),
            ShizukuDisconnectAlertPolicy.evaluate(
                enabled = true,
                shizukuStatus = ProviderStatus.PERMISSION_DENIED,
                lastShizukuOkMs = baseMs,
                lastAlertSentMs = null,
                nowMs = baseMs + 24 * hourMs - 60_000L,
                nowLocalTime = daytime
            )
        )
        // 5) 满足全部门禁（>= 24h 且不可用且白天）-> 触发提醒
        assertEquals(
            ShizukuDisconnectAlertDecision.ShouldNotify(hoursSinceLastOk = 25L),
            ShizukuDisconnectAlertPolicy.evaluate(
                enabled = true,
                shizukuStatus = ProviderStatus.TEMPORARILY_UNAVAILABLE,
                lastShizukuOkMs = baseMs,
                lastAlertSentMs = null,
                nowMs = now,
                nowLocalTime = daytime
            )
        )
    }

    @Test
    fun `M-14E2 夜间免打扰边界_22点至07点59跳过_08点与21点59放行`() {
        val now = baseMs + 30 * hourMs
        for (quietTime in listOf(LocalTime.of(22, 0), LocalTime.of(23, 30), LocalTime.of(0, 0), LocalTime.of(7, 59))) {
            assertEquals(
                "夜间 $quietTime 必须跳过通知",
                ShizukuDisconnectAlertDecision.Skip(SkipReason.QUIET_HOURS),
                ShizukuDisconnectAlertPolicy.evaluate(
                    enabled = true,
                    shizukuStatus = ProviderStatus.TEMPORARILY_UNAVAILABLE,
                    lastShizukuOkMs = baseMs,
                    lastAlertSentMs = null,
                    nowMs = now,
                    nowLocalTime = quietTime
                )
            )
        }
        for (activeTime in listOf(LocalTime.of(8, 0), LocalTime.of(12, 0), LocalTime.of(21, 59))) {
            assertEquals(
                "白天 $activeTime 应允许提醒",
                ShizukuDisconnectAlertDecision.ShouldNotify(hoursSinceLastOk = 30L),
                ShizukuDisconnectAlertPolicy.evaluate(
                    enabled = true,
                    shizukuStatus = ProviderStatus.TEMPORARILY_UNAVAILABLE,
                    lastShizukuOkMs = baseMs,
                    lastAlertSentMs = null,
                    nowMs = now,
                    nowLocalTime = activeTime
                )
            )
        }
    }

    @Test
    fun `M-14E3 24h冷却去重与冷却到期后再次提醒`() {
        val daytime = LocalTime.of(14, 0)
        val firstAlertAt = baseMs + 25 * hourMs

        // 冷却未满 24h（23h59m 后）跳过
        assertEquals(
            ShizukuDisconnectAlertDecision.Skip(SkipReason.COOLDOWN_ACTIVE),
            ShizukuDisconnectAlertPolicy.evaluate(
                enabled = true,
                shizukuStatus = ProviderStatus.TEMPORARILY_UNAVAILABLE,
                lastShizukuOkMs = baseMs,
                lastAlertSentMs = firstAlertAt,
                nowMs = firstAlertAt + 24 * hourMs - 60_000L,
                nowLocalTime = daytime
            )
        )
        // 满 24h 后允许再次提醒
        assertEquals(
            ShizukuDisconnectAlertDecision.ShouldNotify(hoursSinceLastOk = 49L),
            ShizukuDisconnectAlertPolicy.evaluate(
                enabled = true,
                shizukuStatus = ProviderStatus.TEMPORARILY_UNAVAILABLE,
                lastShizukuOkMs = baseMs,
                lastAlertSentMs = firstAlertAt,
                nowMs = firstAlertAt + 24 * hourMs,
                nowLocalTime = daytime
            )
        )
    }

    @Test
    fun `M-14E4 DataStore持久化与PullLog按设备隔离且3A不随备份导出恢复`() = runBlocking {
        // 默认关闭
        assertFalse(settings.shizukuDisconnectAlertEnabled.first())
        assertNull(settings.lastShizukuDisconnectAlertMs.first())

        settings.setShizukuDisconnectAlertEnabled(true)
        settings.setLastShizukuDisconnectAlertMs(baseMs + 25 * hourMs)
        assertTrue(settings.shizukuDisconnectAlertEnabled.first())
        assertEquals(baseMs + 25 * hourMs, settings.lastShizukuDisconnectAlertMs.first())

        // 3A：备份导出与恢复绝不覆盖本机 shizukuDisconnectAlertEnabled
        val backupRepo = BackupRepository(db = db, settings = settings)
        val exported = backupRepo.buildFile("1.0")
        val json = BackupCodec.encode(exported)
        assertFalse("3A 备份 JSON 不应包含 shizukuDisconnectAlertEnabled 字段", json.contains("shizukuDisconnectAlert"))

        settings.setShizukuDisconnectAlertEnabled(false)
        val decoded = BackupCodec.decode(json) as BackupCodec.DecodeResult.Ok
        backupRepo.restore(decoded.file, strategy = BackupRepository.Strategy.MERGE, importSettings = true)
        assertFalse("恢复备份不得改写本机 Shizuku 掉线提醒开关", settings.shizukuDisconnectAlertEnabled.first())

        // PullLogDao.latestOkShizukuPulledAtForDevice 严格隔离 source='shizuku' 与 sourceDeviceId
        db.pullLogDao().insert(PullLogEntity(pulledAt = 1_000L, source = "shizuku", ok = true, note = null, sourceDeviceId = "dev-a"))
        db.pullLogDao().insert(PullLogEntity(pulledAt = 2_000L, source = "usage_stats", ok = true, note = null, sourceDeviceId = "dev-a"))
        db.pullLogDao().insert(PullLogEntity(pulledAt = 3_000L, source = "shizuku", ok = false, note = "fail", sourceDeviceId = "dev-a"))
        db.pullLogDao().insert(PullLogEntity(pulledAt = 4_000L, source = "shizuku", ok = true, note = null, sourceDeviceId = "dev-b"))

        assertEquals(1_000L, db.pullLogDao().latestOkShizukuPulledAtForDevice("dev-a"))
        assertEquals(4_000L, db.pullLogDao().latestOkShizukuPulledAtForDevice("dev-b"))
        assertNull(db.pullLogDao().latestOkShizukuPulledAtForDevice("dev-none"))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `M-14E5 仅Shizuku主通道成功拉取才清冷却且点击通知直达诊断页`() = runBlocking {
        // 1) 通道隔离：降级 USAGE_STATS 拉取成功绝不得清掉断连告警冷却；仅 SHIZUKU 成功才清
        val sentAt = baseMs + 25 * hourMs
        settings.setLastShizukuDisconnectAlertMs(sentAt)
        ShizukuDisconnectAlertNotifier.onPullSuccess(appContext, settings, PullChannel.USAGE_STATS)
        assertEquals(
            "降级通道拉取成功不得误清 Shizuku 断连告警冷却时间戳",
            sentAt,
            settings.lastShizukuDisconnectAlertMs.first()
        )
        ShizukuDisconnectAlertNotifier.onPullSuccess(appContext, settings, PullChannel.SHIZUKU)
        assertNull(
            "Shizuku 主通道拉取成功后必须清除断连告警冷却时间戳",
            settings.lastShizukuDisconnectAlertMs.first()
        )

        // 2) ViewModel 导航与分组入口：点击通知直达「设置 → 关于与诊断」，分级返回先回分类首页再回主页面
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            val vm = AppViewModel(repository = EmptyUsageRepository(), settings = settings)
            assertEquals("通知与提醒", SettingsCategory.REMINDERS.title)
            assertFalse(vm.shizukuAlertEnabled.value)

            vm.setShizukuAlertEnabled(true)
            assertTrue(vm.shizukuAlertEnabled.value)
            vm.setShizukuAlertEnabled(false)
            assertFalse(vm.shizukuAlertEnabled.value)

            vm.openDiagnosticsFromAlert()
            assertEquals(AppPage.Settings(returnTo = AppPage.Today), vm.page.value)
            assertEquals(SettingsCategory.ABOUT, vm.settingsCategory.value)

            vm.goBack()
            assertNull(vm.settingsCategory.value)
            vm.goBack()
            assertEquals(AppPage.Today, vm.page.value)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `M-14E6 夜间免打扰自动排入次日08点补评估_关闭开关与Shizuku恢复均取消挂起任务`() = runBlocking {
        // 1) 纯函数计算次日 08:00 顺延延迟
        val night23 = LocalDateTime.of(2026, 12, 7, 23, 0)
        assertEquals(9L * hourMs, ShizukuDisconnectAlertPolicy.delayToNextDaytimeMs(night23))
        val dawn05 = LocalDateTime.of(2026, 12, 8, 5, 30)
        assertEquals(2L * hourMs + 30L * 60_000L, ShizukuDisconnectAlertPolicy.delayToNextDaytimeMs(dawn05))
        assertEquals(0L, ShizukuDisconnectAlertPolicy.delayToNextDaytimeMs(LocalDateTime.of(2026, 12, 8, 9, 0)))

        // 2) 冷却期内遇夜间不得误排 08:00 顺延任务（COOLDOWN_ACTIVE 优先于 QUIET_HOURS）
        val cooldownAtNight = ShizukuDisconnectAlertPolicy.evaluate(
            enabled = true,
            shizukuStatus = ProviderStatus.TEMPORARILY_UNAVAILABLE,
            lastShizukuOkMs = baseMs,
            lastAlertSentMs = baseMs + 25 * hourMs,
            nowMs = baseMs + 27 * hourMs,
            nowLocalTime = LocalTime.of(23, 0)
        )
        assertEquals(ShizukuDisconnectAlertDecision.Skip(SkipReason.COOLDOWN_ACTIVE), cooldownAtNight)

        // 3) 注入测试调度器验证：夜间 QUIET_HOURS 排入唯一补评估（重复调用 REPLACE 去重）、关闭开关与 SHIZUKU 恢复取消、USAGE_STATS 不误取消
        val scheduledDelays = mutableListOf<Long>()
        var cancelCalls = 0
        val original = ShizukuDisconnectAlertNotifier.deferredScheduler
        ShizukuDisconnectAlertNotifier.deferredScheduler = object : ShizukuDeferredScheduler {
            override fun scheduleAtDelay(context: android.content.Context, delayMs: Long) {
                scheduledDelays.add(delayMs)
            }
            override fun cancel(context: android.content.Context) {
                cancelCalls++
            }
        }
        try {
            val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
            ShizukuDisconnectAlertNotifier.handleDecision(
                context = ctx,
                settings = settings,
                decision = ShizukuDisconnectAlertDecision.Skip(SkipReason.QUIET_HOURS),
                nowMs = baseMs + 25 * hourMs,
                nowDateTime = night23
            )
            assertEquals(listOf(9L * hourMs), scheduledDelays)

            // 降级通道 USAGE_STATS 拉取成功不得取消挂起的 Shizuku 补评估
            ShizukuDisconnectAlertNotifier.onPullSuccess(
                ctx, settings, com.screentrace.app.data.pull.PullChannel.USAGE_STATS
            )
            assertEquals("降级通道成功不得取消 Shizuku 补评估任务", 0, cancelCalls)

            // 主通道 SHIZUKU 恢复成功 -> 必须取消通知与挂起的补评估任务
            ShizukuDisconnectAlertNotifier.onPullSuccess(
                ctx, settings, com.screentrace.app.data.pull.PullChannel.SHIZUKU
            )
            assertEquals("Shizuku 主通道恢复必须取消挂起补评估任务", 1, cancelCalls)

            // 关闭开关（cancelNotification）-> 同样必须取消挂起补评估任务
            ShizukuDisconnectAlertNotifier.cancelNotification(ctx)
            assertEquals("关闭提醒开关必须取消挂起补评估任务", 2, cancelCalls)
        } finally {
            ShizukuDisconnectAlertNotifier.deferredScheduler = original
        }
    }
}
