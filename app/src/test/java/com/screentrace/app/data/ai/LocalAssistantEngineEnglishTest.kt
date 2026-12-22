package com.screentrace.app.data.ai

import com.screentrace.app.contract.AppCategory
import com.screentrace.app.contract.AppCategoryRow
import com.screentrace.app.contract.AppUsage
import com.screentrace.app.contract.CalendarLevel
import com.screentrace.app.contract.Coverage
import com.screentrace.app.contract.DailyPoint
import com.screentrace.app.contract.DateSelection
import com.screentrace.app.contract.DayQuality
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
import com.screentrace.app.data.prefs.AppLanguage
import com.screentrace.app.ui.AssistantController
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalAssistantEngineEnglishTest {

    private val today = LocalDate.of(2026, 12, 22)
    private val cjkRegex = Regex("[\\u4e00-\\u9fff]")

    private val fakeRepo = object : UsageRepository {
        private val sampleApps = listOf(
            AppUsage(today, "com.example.video", "VideoHub", 90, 12, AppCategory.VIDEO),
            AppUsage(today, "com.example.chat", "ChatApp", 75, 25, AppCategory.SOCIAL),
            AppUsage(today, "com.example.ai", "AssistantX", 45, 9, AppCategory.AI)
        )

        override suspend fun hasAnyData(): Boolean = true
        override suspend fun hasDataIn(selection: DateSelection): Boolean = true

        override suspend fun summary(selection: DateSelection): Summary {
            val single = selection is DateSelection.Day
            val total = if (single) 210 else 1470
            return Summary(
                selection = selection,
                totalDays = selection.days,
                recordedDays = selection.days,
                hasAnyRecord = true,
                totalScreenUnlockMin = total,
                averageScreenUnlockMin = if (single) null else 210,
                averageUnlocks = 48,
                longestSessionMin = 52,
                completeDays = if (single) 0 else (selection.days - 1).coerceAtLeast(0)
            )
        }

        override suspend fun dailyTrend(selection: DateSelection): List<DailyPoint> =
            (0 until selection.days.coerceAtMost(14)).map { i ->
                DailyPoint(
                    date = selection.startDate.plusDays(i.toLong()),
                    minutes = 160 + (i * 17) % 120,
                    recorded = true,
                    dayQuality = DayQuality.EXACT
                )
            }

        override suspend fun appRanking(selection: DateSelection, limit: Int): List<AppUsage> =
            sampleApps.take(limit)

        override suspend fun hourlyDistribution(selection: DateSelection): List<HourBucket> =
            listOf(HourBucket(10, 40), HourBucket(14, 60), HourBucket(21, 55), HourBucket(23, 35), HourBucket(0, 20))

        override suspend fun monthLevels(yearMonth: YearMonth): List<CalendarLevel> = emptyList()
        override suspend fun yearLevels(anchor: LocalDate, weeks: Int, lowThresholdMin: Int): List<CalendarLevel> = emptyList()
        override suspend fun streak(anchor: LocalDate): StreakInfo = StreakInfo(5, 10, today.minusDays(9))
        override suspend fun extremes(selection: DateSelection, lowThresholdMin: Int): ExtremesInfo =
            ExtremesInfo(today, 210, today.minusDays(3), 110, 1)

        override suspend fun metricDetail(metric: MetricKind, selection: DateSelection): MetricDetail =
            if (metric == MetricKind.UNLOCK) {
                MetricDetail(
                    metric = MetricKind.UNLOCK,
                    selection = selection,
                    hasEventSource = true,
                    total = 48,
                    dailyAverage = if (selection is DateSelection.Range) 44 else null,
                    notification = null,
                    points = listOf(MetricPoint(today, 14, 12, Coverage.RECORDED)),
                    appRanking = emptyList(),
                    peakHour = 14,
                    hourlyAverage = 3.5,
                    busiestDate = today
                )
            } else {
                MetricDetail(
                    metric = MetricKind.NOTIFICATION,
                    selection = selection,
                    hasEventSource = true,
                    total = 60,
                    dailyAverage = if (selection is DateSelection.Range) 55 else null,
                    notification = NotificationCounts(60, 30),
                    points = listOf(MetricPoint(today, 14, 15, Coverage.RECORDED)),
                    appRanking = listOf(MetricAppCount("com.example.chat", "ChatApp", 32, 18)),
                    peakHour = 14,
                    hourlyAverage = 4.2,
                    busiestDate = today
                )
            }

        override suspend fun appCategories(): List<AppCategoryRow> =
            sampleApps.map { AppCategoryRow(it.pkg, it.name, it.category) }

        override suspend fun pullLatest(): PullResult = PullResult(true, "OK")
    }

    @Test
    fun `every english offline quick prompt returns english output without cjk`() = runTest {
        val engine = LocalAssistantEngine(fakeRepo) { today }

        AssistantController.EN_OFFLINE_QUICK_PROMPTS.forEach { prompt ->
            val ans = engine.answer(prompt, dailyGoalMin = 240, language = AppLanguage.EN)
            assertFalse("Unexpected CJK in answer for '$prompt': ${ans.text}", cjkRegex.containsMatchIn(ans.text))
            assertTrue("Answer should not be blank for '$prompt'", ans.text.isNotBlank())
        }
    }

    @Test
    fun `english goal remaining and how much today report accurate goal math`() = runTest {
        val engine = LocalAssistantEngine(fakeRepo) { today }

        val goalAns = engine.answer("Goal remaining?", dailyGoalMin = 240, language = AppLanguage.EN)
        assertTrue(goalAns.text.contains("3h 30m"))
        assertTrue(goalAns.text.contains("30m"))
        assertTrue(goalAns.text.contains("remaining"))

        val todayAns = engine.answer("How much today?", dailyGoalMin = 240, language = AppLanguage.EN)
        assertTrue(todayAns.text.contains("Today screen time: 3h 30m"))
        assertTrue(todayAns.text.contains("Top apps: VideoHub"))
    }
}
