package com.screentrace.app.data.reminder

import com.screentrace.app.contract.PeriodType
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
