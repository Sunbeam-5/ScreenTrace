package com.screentrace.app.data.reminder

import com.screentrace.app.contract.PeriodType
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PeriodReminderPolicyTest {

    @Test
    fun `默认双开关关闭时不触发任何提醒也不排期`() {
        val monNight = LocalDateTime.of(2026, 12, 7, 20, 5)
        val config = ReminderConfig()
        assertTrue(PeriodReminderPolicy.evaluateDueReminders(monNight, config).isEmpty())
        assertNull(PeriodReminderPolicy.nextTriggerDelayMillis(monNight, config))
    }

    @Test
    fun `每周提醒在周一到点触发且延迟至周二周三可幂等补发`() {
        val config = ReminderConfig(weeklyEnabled = true, monthlyEnabled = false, hour = 20, minute = 0)

        // 周一 19:59 尚未到点
        val before = LocalDateTime.of(2026, 12, 7, 19, 59)
        assertTrue(PeriodReminderPolicy.evaluateDueReminders(before, config).isEmpty())

        // 周一 20:00 命中上一完整自然周（2026-11-30 ~ 2026-12-06）
        val exact = LocalDateTime.of(2026, 12, 7, 20, 0)
        val due = PeriodReminderPolicy.evaluateDueReminders(exact, config)
        assertEquals(1, due.size)
        assertEquals(PeriodType.WEEK, due.single().periodType)
        assertEquals(LocalDate.of(2026, 11, 30), due.single().startDate)
        assertEquals(LocalDate.of(2026, 12, 6), due.single().endDate)

        // 若 WorkManager 延迟到周二 09:00 或周三 10:00 才执行，且本周尚未发过，允许补发同一周
        val tuesday = LocalDateTime.of(2026, 12, 8, 9, 0)
        val catchUpTue = PeriodReminderPolicy.evaluateDueReminders(tuesday, config, lastWeeklyKey = null)
        assertEquals(1, catchUpTue.size)
        assertEquals(due.single().periodKey, catchUpTue.single().periodKey)

        val wednesday = LocalDateTime.of(2026, 12, 9, 10, 0)
        val catchUpWed = PeriodReminderPolicy.evaluateDueReminders(wednesday, config, lastWeeklyKey = "W:2026-11-16")
        assertEquals(1, catchUpWed.size)
        assertEquals(due.single().periodKey, catchUpWed.single().periodKey)

        // 同周 key 幂等去重（周二/周三都不重发）
        assertTrue(
            PeriodReminderPolicy.evaluateDueReminders(tuesday, config, lastWeeklyKey = due.single().periodKey).isEmpty()
        )
        assertTrue(
            PeriodReminderPolicy.evaluateDueReminders(wednesday, config, lastWeeklyKey = due.single().periodKey).isEmpty()
        )
    }

    @Test
    fun `每月提醒在 1 日到点触发且延迟至 2 日可幂等补发`() {
        val config = ReminderConfig(weeklyEnabled = false, monthlyEnabled = true, hour = 20, minute = 0)

        // 1 日 19:59 尚未到点
        val before = LocalDateTime.of(2026, 12, 1, 19, 59)
        assertTrue(PeriodReminderPolicy.evaluateDueReminders(before, config).isEmpty())

        val day1 = LocalDateTime.of(2026, 12, 1, 20, 0)
        val due = PeriodReminderPolicy.evaluateDueReminders(day1, config)
        assertEquals(1, due.size)
        assertEquals(PeriodType.MONTH, due.single().periodType)
        assertEquals(LocalDate.of(2026, 11, 1), due.single().startDate)
        assertEquals(LocalDate.of(2026, 11, 30), due.single().endDate)

        // 延迟到 2 日才唤醒：未发过则补发 11 月总结，已发过则跳过
        val day2 = LocalDateTime.of(2026, 12, 2, 8, 30)
        val catchUp = PeriodReminderPolicy.evaluateDueReminders(day2, config, lastMonthlyKey = null)
        assertEquals(1, catchUp.size)
        assertEquals(due.single().periodKey, catchUp.single().periodKey)

        assertTrue(
            PeriodReminderPolicy.evaluateDueReminders(day2, config, lastMonthlyKey = due.single().periodKey).isEmpty()
        )
    }

    @Test
    fun `nextTriggerDelayMillis 返回到下一个有效周一或 1 日的正延迟`() {
        val config = ReminderConfig(weeklyEnabled = true, monthlyEnabled = false, hour = 20, minute = 0)
        val monMorning = LocalDateTime.of(2026, 12, 7, 10, 0)
        val delay = PeriodReminderPolicy.nextTriggerDelayMillis(monMorning, config)
        assertEquals(10L * 3600 * 1000, delay)
    }

    @Test
    fun `自定义非整点提醒时间按分钟精确判定触发边界与延迟`() {
        val config = ReminderConfig(weeklyEnabled = true, monthlyEnabled = false, hour = 21, minute = 30)

        val before = LocalDateTime.of(2026, 12, 7, 21, 29)
        assertTrue(PeriodReminderPolicy.evaluateDueReminders(before, config).isEmpty())

        val exact = LocalDateTime.of(2026, 12, 7, 21, 30)
        val due = PeriodReminderPolicy.evaluateDueReminders(exact, config)
        assertEquals(1, due.size)
        assertEquals(PeriodType.WEEK, due.single().periodType)

        val monMorning = LocalDateTime.of(2026, 12, 7, 20, 0)
        val delay = PeriodReminderPolicy.nextTriggerDelayMillis(monMorning, config)
        assertEquals(90L * 60 * 1000, delay)
    }

    @Test
    fun `scheduleDelayMillis 在 App 启动重排时保留已到期未发提醒的补发机会`() {
        val weeklyCfg = ReminderConfig(weeklyEnabled = true, monthlyEnabled = false, hour = 20, minute = 0)

        // 场景：周一 20:00 的 Worker 被系统推迟，用户 21:00 打开 App 触发 sync
        val mon21 = LocalDateTime.of(2026, 12, 7, 21, 0)
        assertEquals(
            PeriodReminderPolicy.CATCH_UP_DELAY_MS,
            PeriodReminderPolicy.scheduleDelayMillis(mon21, weeklyCfg, lastWeeklyKey = null, allowCatchUp = true)
        )

        // 周二打开 App 且上周未发送，仍以短延迟补发
        val tue09 = LocalDateTime.of(2026, 12, 8, 9, 0)
        assertEquals(
            PeriodReminderPolicy.CATCH_UP_DELAY_MS,
            PeriodReminderPolicy.scheduleDelayMillis(tue09, weeklyCfg, lastWeeklyKey = null, allowCatchUp = true)
        )

        // 上周已发送（key 匹配）后，正常排到下周一 20:00
        val nextWeekDelay = PeriodReminderPolicy.nextTriggerDelayMillis(mon21, weeklyCfg)
        assertEquals(
            nextWeekDelay,
            PeriodReminderPolicy.scheduleDelayMillis(
                mon21,
                weeklyCfg,
                lastWeeklyKey = "W:2026-11-30",
                allowCatchUp = true
            )
        )

        // Worker 执行完后的重排（allowCatchUp = false）绝不陷入 5 秒死循环
        assertEquals(
            nextWeekDelay,
            PeriodReminderPolicy.scheduleDelayMillis(mon21, weeklyCfg, lastWeeklyKey = null, allowCatchUp = false)
        )

        // 每月提醒在 2 日打开 App 且上月未发送时同样触发短延迟补发
        val monthlyCfg = ReminderConfig(weeklyEnabled = false, monthlyEnabled = true, hour = 20, minute = 0)
        val day2 = LocalDateTime.of(2026, 12, 2, 10, 0)
        assertEquals(
            PeriodReminderPolicy.CATCH_UP_DELAY_MS,
            PeriodReminderPolicy.scheduleDelayMillis(day2, monthlyCfg, lastMonthlyKey = null, allowCatchUp = true)
        )
    }

    @Test
    fun `ReminderSyncCoordinator 旧关闭任务晚于新开启任务完成时不得取消新排程`() = runTest {
        val coordinator = ReminderSyncCoordinator()
        val appliedActions = mutableListOf<String>()
        val gateOldCancel = CompletableDeferred<Unit>()

        // 1. 用户先关闭全部提醒（任务 A 拿到旧 token=1，但在读 DataStore 阶段被挂起延迟）
        val tokenCancel = coordinator.nextToken()
        val jobCancel = async {
            coordinator.submit(
                token = tokenCancel,
                readKeys = {
                    gateOldCancel.await()
                    null to null
                },
                applySchedule = { _, _ -> appliedActions += "CANCEL" }
            )
        }
        advanceUntilIdle()

        // 2. 用户紧接着开启每月提醒（任务 B 拿到新 token=2，立即完成并排入新提醒）
        val tokenEnable = coordinator.nextToken()
        val enabledApplied = coordinator.submit(
            token = tokenEnable,
            readKeys = { null to null },
            applySchedule = { _, _ -> appliedActions += "SCHEDULE_MONTHLY" }
        )
        assertTrue("最新开启配置必须成功提交", enabledApplied)
        assertEquals(listOf("SCHEDULE_MONTHLY"), appliedActions)

        // 3. 放行延迟中的旧关闭任务 A：必须被版本号拦截丢弃，绝不能把新排程取消
        gateOldCancel.complete(Unit)
        val cancelApplied = jobCancel.await()
        assertFalse("过期的旧关闭任务不得提交取消操作", cancelApplied)
        assertEquals(listOf("SCHEDULE_MONTHLY"), appliedActions)
    }

    @Test
    fun `Worker 读取旧开启配置后用户关闭全部提醒时旧 Worker 不得复活排程`() = runTest {
        val coordinator = ReminderSyncCoordinator()
        val actions = mutableListOf<String>()

        // 1. Worker 启动读取旧配置（weekly=true）前抓取基线版本号
        val workerObservedToken = coordinator.currentToken()

        // 2. 执行期间用户在 UI 关闭全部提醒 -> 权威提交 CANCEL
        val disableToken = coordinator.nextToken()
        assertTrue(
            coordinator.submit(
                token = disableToken,
                readKeys = { null to null },
                applySchedule = { _, _ -> actions += "CANCEL" }
            )
        )

        // 3. 旧 Worker 延迟到最后尝试按旧配置重排下一周 -> 必须被协调器拦截
        val workerRescheduled = coordinator.submitFromWorker(workerObservedToken) {
            actions += "RESCHEDULE_OLD_WEEKLY"
        }
        assertFalse("用户关闭提醒后旧 Worker 不得重新创建排程", workerRescheduled)
        assertEquals(listOf("CANCEL"), actions)
    }

    @Test
    fun `Worker 读取旧时间后用户修改提醒时间时旧 Worker 不得回滚时间`() = runTest {
        val coordinator = ReminderSyncCoordinator()
        val scheduledTimes = mutableListOf<String>()

        // 1. Worker 启动时读到旧时间 20:00
        val workerObservedToken = coordinator.currentToken()

        // 2. 用户在设置中修改提醒时间为 21:30
        val updateTimeToken = coordinator.nextToken()
        assertTrue(
            coordinator.submit(
                token = updateTimeToken,
                readKeys = { null to null },
                applySchedule = { _, _ -> scheduledTimes += "21:30" }
            )
        )

        // 3. 旧 Worker 结束尝试按旧时间 20:00 重排 -> 必须被丢弃
        val workerRescheduled = coordinator.submitFromWorker(workerObservedToken) {
            scheduledTimes += "20:00"
        }
        assertFalse("旧 Worker 不得覆盖用户新设置的提醒时间", workerRescheduled)
        assertEquals(listOf("21:30"), scheduledTimes)
    }

    @Test
    fun `无并发配置变更时 Worker 正常完成下一次排程且在途 UI 变更期间拦截 Worker`() = runTest {
        val coordinator = ReminderSyncCoordinator()
        val actions = mutableListOf<String>()

        // 1. 无并发 UI 变更时，Worker 正常提交下一次排程
        val cleanToken = coordinator.currentToken()
        assertTrue(
            coordinator.submitFromWorker(cleanToken) {
                actions += "WORKER_NEXT_WEEK"
            }
        )
        assertEquals(listOf("WORKER_NEXT_WEEK"), actions)

        // 2. UI 变更已签发 token 但正在挂起读 DataStore，此时启动的 Worker 也不得抢先提交
        val uiGate = CompletableDeferred<Unit>()
        val uiToken = coordinator.nextToken()
        val uiJob = async {
            coordinator.submit(
                token = uiToken,
                readKeys = {
                    uiGate.await()
                    null to null
                },
                applySchedule = { _, _ -> actions += "UI_LATEST" }
            )
        }
        advanceUntilIdle()

        val workerDuringUiToken = coordinator.currentToken()
        assertFalse(
            "存在在途权威 UI 变更时 Worker 不得抢写排程",
            coordinator.submitFromWorker(workerDuringUiToken) {
                actions += "WORKER_STALE"
            }
        )

        uiGate.complete(Unit)
        assertTrue(uiJob.await())
        assertEquals(listOf("WORKER_NEXT_WEEK", "UI_LATEST"), actions)
    }
}
