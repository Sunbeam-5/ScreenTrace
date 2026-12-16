package com.screentrace.app.data.ai

import com.screentrace.app.contract.AppCategory
import com.screentrace.app.contract.AppCategoryRow
import com.screentrace.app.contract.AppUsage
import com.screentrace.app.contract.CalendarLevel
import com.screentrace.app.contract.Coverage
import com.screentrace.app.contract.DateSelection
import com.screentrace.app.contract.DayQuality
import com.screentrace.app.contract.DailyPoint
import com.screentrace.app.contract.ExtremesInfo
import com.screentrace.app.contract.HourBucket
import com.screentrace.app.contract.MetricAppCount
import com.screentrace.app.contract.MetricDetail
import com.screentrace.app.contract.MetricKind
import com.screentrace.app.contract.MetricPoint
import com.screentrace.app.contract.NotificationCounts
import com.screentrace.app.contract.PullResult
import com.screentrace.app.contract.StreakInfo
import com.screentrace.app.contract.Summary
import com.screentrace.app.contract.UsageRepository
import com.screentrace.app.ui.AssistantController
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeLocalAssistantRepository(
    private val today: LocalDate,
    var hasUnlockSource: Boolean = true,
    var hasNotificationSource: Boolean = true,
    var includeNightHours: Boolean = true
) : UsageRepository {

    private val yesterday = today.minusDays(1)

    private val allApps = listOf(
        AppUsage(today, "com.tencent.mm", "微信", 95, 22, AppCategory.SOCIAL),
        AppUsage(today, "com.tencent.wework", "企业微信", 40, 8, AppCategory.TOOLS),
        AppUsage(today, "tv.danmaku.bili", "哔哩哔哩", 55, 6, AppCategory.VIDEO),
        AppUsage(today, "com.android.chrome", "Chrome", 20, 4, AppCategory.TOOLS),
        AppUsage(yesterday, "com.tencent.mm", "微信", 60, 15, AppCategory.SOCIAL),
        AppUsage(yesterday, "tv.danmaku.bili", "哔哩哔哩", 90, 9, AppCategory.VIDEO)
    )

    override suspend fun hasAnyData(): Boolean = true

    override suspend fun hasDataIn(selection: DateSelection): Boolean =
        !selection.startDate.isAfter(today)

    override suspend fun summary(selection: DateSelection): Summary {
        val isTodayOnly = selection is DateSelection.Day && selection.date == today
        val isYesterdayOnly = selection is DateSelection.Day && selection.date == yesterday
        val total = when {
            isTodayOnly -> 210
            isYesterdayOnly -> 150
            else -> 640
        }
        val recorded = if (selection is DateSelection.Day) 1 else minOf(selection.days, 5)
        return Summary(
            selection = selection,
            totalDays = selection.days,
            recordedDays = recorded,
            hasAnyRecord = true,
            totalScreenUnlockMin = total,
            averageScreenUnlockMin = if (isTodayOnly) null else 155,
            averageUnlocks = 42,
            longestSessionMin = 50,
            completeDays = if (isTodayOnly) 0 else recorded
        )
    }

    override suspend fun dailyTrend(selection: DateSelection): List<DailyPoint> = listOf(
        DailyPoint(today.minusDays(3), 110, recorded = true, dayQuality = DayQuality.EXACT),
        DailyPoint(today.minusDays(2), 170, recorded = true, dayQuality = DayQuality.EXACT),
        DailyPoint(yesterday, 150, recorded = true, dayQuality = DayQuality.EXACT),
        DailyPoint(today, 210, recorded = true, isToday = true)
    ).filter { !it.date.isBefore(selection.startDate) && !it.date.isAfter(selection.endDate) }

    override suspend fun appRanking(selection: DateSelection, limit: Int): List<AppUsage> =
        allApps
            .filter { !it.date.isBefore(selection.startDate) && !it.date.isAfter(selection.endDate) }
            .groupBy { it.pkg }
            .values
            .map { group ->
                val head = group.first()
                head.copy(
                    minutes = group.sumOf { it.minutes },
                    launches = group.sumOf { it.launches }
                )
            }
            .sortedByDescending { it.minutes }
            .take(limit)

    override suspend fun hourlyDistribution(selection: DateSelection): List<HourBucket> {
        val day = (selection as? DateSelection.Day)?.date
        if (day == yesterday) {
            return buildList {
                add(HourBucket(14, 45))
                if (includeNightHours) {
                    add(HourBucket(23, 35))
                    add(HourBucket(1, 25))
                }
            }
        }
        return if (day == today) listOf(HourBucket(10, 60), HourBucket(16, 40)) else emptyList()
    }

    override suspend fun monthLevels(yearMonth: YearMonth): List<CalendarLevel> = emptyList()
    override suspend fun yearLevels(anchor: LocalDate, weeks: Int, lowThresholdMin: Int): List<CalendarLevel> = emptyList()
    override suspend fun streak(anchor: LocalDate): StreakInfo = StreakInfo(3, 5, today.minusDays(4))
    override suspend fun extremes(selection: DateSelection, lowThresholdMin: Int): ExtremesInfo =
        ExtremesInfo(today, 210, today.minusDays(3), 110, 1)

    override suspend fun metricDetail(metric: MetricKind, selection: DateSelection): MetricDetail {
        return if (metric == MetricKind.UNLOCK) {
            MetricDetail(
                metric = MetricKind.UNLOCK,
                selection = selection,
                hasEventSource = hasUnlockSource,
                total = if (hasUnlockSource) 48 else 0,
                dailyAverage = if (selection is DateSelection.Range && hasUnlockSource) 44 else null,
                notification = null,
                points = emptyList(),
                appRanking = emptyList(),
                peakHour = if (hasUnlockSource) 21 else null,
                hourlyAverage = null,
                busiestDate = today
            )
        } else {
            MetricDetail(
                metric = MetricKind.NOTIFICATION,
                selection = selection,
                hasEventSource = hasNotificationSource,
                total = if (hasNotificationSource) 116 else 0,
                dailyAverage = null,
                notification = if (hasNotificationSource) NotificationCounts(116, 62) else null,
                points = listOf(MetricPoint(today, null, 116, Coverage.RECORDED)),
                appRanking = if (hasNotificationSource) {
                    listOf(MetricAppCount("com.tencent.mm", "微信", 74, 45))
                } else {
                    emptyList()
                },
                peakHour = null,
                hourlyAverage = null,
                busiestDate = null
            )
        }
    }

    override suspend fun appCategories(): List<AppCategoryRow> = listOf(
        AppCategoryRow("com.tencent.mm", "微信", AppCategory.SOCIAL),
        AppCategoryRow("com.tencent.wework", "企业微信", AppCategory.TOOLS),
        AppCategoryRow("tv.danmaku.bili", "哔哩哔哩", AppCategory.VIDEO)
    )

    override suspend fun pullLatest(): PullResult = PullResult(true, "OK")
}

class LocalAssistantEngineTest {

    private val today = LocalDate.of(2026, 12, 16)

    @Test
    fun `answers total usage and goal progress accurately`() = runTest {
        val repo = FakeLocalAssistantRepository(today)
        val engine = LocalAssistantEngine(repo) { today }

        val totalAns = engine.answer("今天用了多久？", dailyGoalMin = 240)
        assertEquals(LocalIntent.TOTAL_USAGE, totalAns.intent)
        assertTrue(totalAns.text.contains("3小时30分钟"))
        assertTrue(totalAns.text.contains("还剩 **30分钟**"))
        assertEquals(3, totalAns.highlightedApps.size)

        val goalAns = engine.answer("目标还剩多少？", dailyGoalMin = 180)
        assertEquals(LocalIntent.GOAL_PROGRESS, goalAns.intent)
        assertTrue(goalAns.text.contains("已超出目标 **30分钟**"))
    }

    @Test
    fun `answers app breakdown and prefers longest specific app match plus aliases`() = runTest {
        val repo = FakeLocalAssistantRepository(today)
        val engine = LocalAssistantEngine(repo) { today }

        val breakdown = engine.answer("今天时间都花哪了？", dailyGoalMin = 240)
        assertEquals(LocalIntent.APP_BREAKDOWN, breakdown.intent)
        assertTrue(breakdown.text.contains("微信"))
        assertTrue(breakdown.text.contains("主要分类"))
        assertEquals("com.tencent.mm", breakdown.highlightedApps.first().pkg)

        // 「企业微信」包含「微信」子串，必须命中「企业微信」而不是误命中「微信」
        val weworkAns = engine.answer("今天企业微信用了多久", dailyGoalMin = 240)
        assertEquals(LocalIntent.SPECIFIC_APP, weworkAns.intent)
        assertTrue(weworkAns.text.contains("企业微信"))
        assertTrue(weworkAns.text.contains("40分钟"))
        assertEquals("com.tencent.wework", weworkAns.highlightedApps.single().pkg)

        val biliAns = engine.answer("本周B站用了多久？", dailyGoalMin = 240)
        assertEquals(LocalIntent.SPECIFIC_APP, biliAns.intent)
        assertTrue(biliAns.text.contains("哔哩哔哩"))
        assertTrue(biliAns.text.contains("2小时25分钟"))
    }

    @Test
    fun `unlock and notification respects hasEventSource redline and never prints fake zero`() = runTest {
        val repo = FakeLocalAssistantRepository(
            today = today,
            hasUnlockSource = false,
            hasNotificationSource = false
        )
        val engine = LocalAssistantEngine(repo) { today }

        val noSourceAns = engine.answer("今天解锁和通知打扰多吗？", dailyGoalMin = 240)
        assertEquals(LocalIntent.UNLOCK_AND_NOTIFICATION, noSourceAns.intent)
        assertTrue(noSourceAns.text.contains("暂无解锁事件记录"))
        assertTrue(noSourceAns.text.contains("暂无通知事件记录"))
        assertFalse(noSourceAns.text.contains("0 次"))

        repo.hasUnlockSource = true
        repo.hasNotificationSource = true
        val okAns = engine.answer("今天解锁和通知打扰多吗？", dailyGoalMin = 240)
        assertTrue(okAns.text.contains("**48** 次"))
        assertTrue(okAns.text.contains("**116** 次"))
        assertEquals("com.tencent.mm", okAns.highlightedApps.single().pkg)
    }

    @Test
    fun `answers night usage and weekly trend`() = runTest {
        val repo = FakeLocalAssistantRepository(today, includeNightHours = true)
        val engine = LocalAssistantEngine(repo) { today }

        val nightAns = engine.answer("最近熬夜多吗？", dailyGoalMin = 240)
        assertEquals(LocalIntent.NIGHT_USAGE, nightAns.intent)
        assertTrue(nightAns.text.contains("1小时"))
        assertTrue(nightAns.text.contains("01:00 档"))

        val trendAns = engine.answer("这周趋势怎么样？", dailyGoalMin = 240)
        assertEquals(LocalIntent.WEEK_TREND, trendAns.intent)
        assertTrue(trendAns.text.contains("最久一天"))
        assertTrue(trendAns.text.contains("12月16日"))
    }

    @Test
    fun `unsupported question guides user cleanly without crashing`() = runTest {
        val repo = FakeLocalAssistantRepository(today)
        val engine = LocalAssistantEngine(repo) { today }

        val unsupported = engine.answer("你觉得我该如何平衡工作与生活中的心理内耗？", dailyGoalMin = 240)
        assertEquals(LocalIntent.UNSUPPORTED, unsupported.intent)
        assertTrue(unsupported.suggestOnlineAi)
        assertTrue(unsupported.text.contains("本机问答 · 不联网"))
    }

    @Test
    fun `reconciles raw fallback app durations to match TodayScreen screen cap`() = runTest {
        val cappedRepo = object : UsageRepository {
            override suspend fun hasAnyData() = true
            override suspend fun hasDataIn(selection: DateSelection) = true
            override suspend fun summary(selection: DateSelection) = Summary(
                selection = selection,
                totalDays = 1,
                recordedDays = 1,
                hasAnyRecord = true,
                totalScreenUnlockMin = 150,
                averageScreenUnlockMin = null,
                averageUnlocks = 0,
                longestSessionMin = 15
            )
            override suspend fun dailyTrend(selection: DateSelection) = emptyList<DailyPoint>()
            override suspend fun appRanking(selection: DateSelection, limit: Int) = listOf(
                AppUsage(today, "pkg.a", "应用A", 150, 5, AppCategory.VIDEO),
                AppUsage(today, "pkg.b", "应用B", 150, 5, AppCategory.TOOLS)
            ).take(limit)
            override suspend fun hourlyDistribution(selection: DateSelection) = emptyList<HourBucket>()
            override suspend fun monthLevels(yearMonth: YearMonth) = emptyList<CalendarLevel>()
            override suspend fun yearLevels(anchor: LocalDate, weeks: Int, lowThresholdMin: Int) = emptyList<CalendarLevel>()
            override suspend fun streak(anchor: LocalDate) = StreakInfo(1, 1, today)
            override suspend fun extremes(selection: DateSelection, lowThresholdMin: Int) = ExtremesInfo(today, 150, today, 150, 0)
            override suspend fun metricDetail(metric: MetricKind, selection: DateSelection) = MetricDetail(metric, selection, false, 0, null, null, emptyList(), emptyList(), null, null, null)
            override suspend fun pullLatest() = PullResult(true, "OK")
        }
        val engine = LocalAssistantEngine(cappedRepo) { today }

        val ans = engine.answer("今天时间都花哪了？", dailyGoalMin = 240)
        assertTrue(ans.text.contains("1小时15分钟"))
        assertFalse(ans.text.contains("2小时30分钟"))
        assertEquals(75, ans.highlightedApps.first().minutes)
    }

    @Test
    fun `answers period handoff prompts locally for week and year`() = runTest {
        val repo = FakeLocalAssistantRepository(today)
        val engine = LocalAssistantEngine(repo) { today }

        val weekHandoff = engine.answer("帮我解读一下本周（12月14日–12月20日 · 未结束（截至 12月16日））的使用情况", dailyGoalMin = 240)
        assertEquals(LocalIntent.TOTAL_USAGE, weekHandoff.intent)
        assertTrue(weekHandoff.text.contains("本周累计亮屏"))

        val yearHandoff = engine.answer("帮我解读一下本年的使用情况", dailyGoalMin = 240)
        assertEquals(LocalIntent.TOTAL_USAGE, yearHandoff.intent)
        assertTrue(yearHandoff.text.contains("本年累计亮屏"))
    }

    @Test
    fun `all offline quick prompts route to supported local intents`() = runTest {
        val repo = FakeLocalAssistantRepository(today)
        val engine = LocalAssistantEngine(repo) { today }

        assertTrue(AssistantController.OFFLINE_QUICK_PROMPTS.size >= 8)
        AssistantController.OFFLINE_QUICK_PROMPTS.forEach { prompt ->
            val ans = engine.answer(prompt, dailyGoalMin = 240)
            assertTrue("Prompt '$prompt' routed to UNSUPPORTED", ans.intent != LocalIntent.UNSUPPORTED)
            assertFalse("Prompt '$prompt' should not suggest online fallback", ans.suggestOnlineAi)
            assertTrue("Prompt '$prompt' produced blank answer", ans.text.isNotBlank())
        }
    }
}
