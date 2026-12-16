package com.screentrace.app.data.ai

import com.screentrace.app.contract.AppCategory
import com.screentrace.app.contract.AppUsage
import com.screentrace.app.contract.CalendarLevel
import com.screentrace.app.contract.Coverage
import com.screentrace.app.contract.DateSelection
import com.screentrace.app.contract.DayQuality
import com.screentrace.app.contract.DailyPoint
import com.screentrace.app.contract.ExtremesInfo
import com.screentrace.app.contract.HourBucket
import com.screentrace.app.contract.MetricDetail
import com.screentrace.app.contract.MetricKind
import com.screentrace.app.contract.MetricPoint
import com.screentrace.app.contract.NotificationCounts
import com.screentrace.app.contract.PeriodSummaryCalculator
import com.screentrace.app.contract.PeriodType
import com.screentrace.app.contract.PullResult
import com.screentrace.app.contract.StreakInfo
import com.screentrace.app.contract.Summary
import com.screentrace.app.contract.UsageRepository
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeContextRepository(private val today: LocalDate) : UsageRepository {
    override suspend fun hasAnyData(): Boolean = true
    override suspend fun hasDataIn(selection: DateSelection): Boolean = !selection.startDate.isAfter(today)

    override suspend fun summary(selection: DateSelection): Summary = Summary(
        selection = selection,
        totalDays = selection.days,
        recordedDays = selection.days,
        hasAnyRecord = true,
        totalScreenUnlockMin = 220,
        averageScreenUnlockMin = if (selection is DateSelection.Day) null else 190,
        averageUnlocks = 35,
        longestSessionMin = 42,
        lastUpdatedAtMs = 1765849200123L
    )

    override suspend fun dailyTrend(selection: DateSelection): List<DailyPoint> = listOf(
        DailyPoint(today.minusDays(1), 180, recorded = true, dayQuality = DayQuality.EXACT),
        DailyPoint(today, 220, recorded = true, isToday = true)
    )

    override suspend fun appRanking(selection: DateSelection, limit: Int): List<AppUsage> = listOf(
        AppUsage(today, "com.tencent.mm.secretpkg", "秘密微信", 140, 18, AppCategory.SOCIAL),
        AppUsage(today, "com.video.secretpkg", "秘密视频", 80, 5, AppCategory.VIDEO)
    ).take(limit)

    override suspend fun hourlyDistribution(selection: DateSelection): List<HourBucket> =
        if ((selection as? DateSelection.Day)?.date == today) {
            listOf(HourBucket(23, 30), HourBucket(12, 50))
        } else {
            emptyList()
        }

    override suspend fun monthLevels(yearMonth: YearMonth): List<CalendarLevel> = emptyList()
    override suspend fun yearLevels(anchor: LocalDate, weeks: Int, lowThresholdMin: Int): List<CalendarLevel> = emptyList()
    override suspend fun streak(anchor: LocalDate): StreakInfo = StreakInfo(2, 5, today.minusDays(4))
    override suspend fun extremes(selection: DateSelection, lowThresholdMin: Int): ExtremesInfo =
        ExtremesInfo(today, 220, today.minusDays(1), 180, 0)

    override suspend fun metricDetail(metric: MetricKind, selection: DateSelection): MetricDetail =
        MetricDetail(
            metric = metric,
            selection = selection,
            hasEventSource = true,
            total = if (metric == MetricKind.UNLOCK) 40 else 88,
            dailyAverage = null,
            notification = if (metric == MetricKind.NOTIFICATION) NotificationCounts(88, 50) else null,
            points = listOf(MetricPoint(today, null, 40, Coverage.RECORDED)),
            appRanking = emptyList(),
            peakHour = 21,
            hourlyAverage = null,
            busiestDate = today
        )

    override suspend fun pullLatest(): PullResult = PullResult(true, "OK")
}

class AssistantContextBuilderTest {

    private val today = LocalDate.of(2026, 12, 16)

    @Test
    fun `anonymized snapshot hides app names packages and timestamps while keeping aggregate stats`() = runTest {
        val repo = FakeContextRepository(today)
        val snapshot = AssistantContextBuilder.buildSnapshot(
            repository = repo,
            today = today,
            dailyGoalMin = 240,
            includeAppNames = false
        )

        assertFalse(snapshot.includeAppNames)
        assertTrue(snapshot.contextText.contains("应用 #1"))
        assertTrue(snapshot.contextText.contains("今日亮屏"))
        assertTrue(snapshot.contextText.contains("近 7 天夜间"))
        assertFalse("Real app name leaked in anonymous mode", snapshot.contextText.contains("秘密微信"))
        assertFalse("Package name leaked", snapshot.contextText.contains("com.tencent.mm.secretpkg"))
        assertFalse("Epoch timestamp leaked", snapshot.contextText.contains("1765849200123"))

        val copyPrompt = AssistantContextBuilder.buildOfflineCopyPrompt(snapshot, "最近熬夜多吗？")
        assertTrue(copyPrompt.contains("最近熬夜多吗？"))
        assertFalse(copyPrompt.contains("秘密微信"))
    }

    @Test
    fun `named snapshot includes display names focus period and never leaks package ids`() = runTest {
        val repo = FakeContextRepository(today)
        val period = PeriodSummaryCalculator.build(
            type = PeriodType.WEEK,
            today = today,
            trend = repo.dailyTrend(DateSelection.lastDays(7, today)),
            previousSummary = null,
            apps = repo.appRanking(DateSelection.Day(today), 10),
            hours = emptyList()
        )
        val snapshot = AssistantContextBuilder.buildSnapshot(
            repository = repo,
            today = today,
            dailyGoalMin = 240,
            includeAppNames = true,
            focusPeriod = period,
            questionHint = "秘密微信"
        )

        assertTrue(snapshot.contextText.contains("秘密微信"))
        assertTrue(snapshot.contextText.contains("用户当前关注的周期：本周"))
        assertFalse("Package name must never leak even with includeAppNames=true", snapshot.contextText.contains("secretpkg"))

        val sysPrompt = AssistantContextBuilder.buildSystemPrompt(snapshot, customInstruction = "直接给可执行行动")
        assertTrue(sysPrompt.contains("直接给可执行行动"))
        assertTrue(sysPrompt.contains("<tool_call>"))
    }
}
