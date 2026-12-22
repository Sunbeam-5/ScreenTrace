package com.screentrace.app.ui

import com.screentrace.app.contract.AppUsage
import com.screentrace.app.contract.CalendarLevel
import com.screentrace.app.contract.DailyPoint
import com.screentrace.app.contract.DateSelection
import com.screentrace.app.contract.HourBucket
import com.screentrace.app.contract.MetricDetail
import com.screentrace.app.contract.MetricKind
import com.screentrace.app.contract.QualifiedHourlyDistribution
import com.screentrace.app.contract.Summary
import com.screentrace.app.contract.UsageCalculator
import com.screentrace.app.contract.UsageRepository
import com.screentrace.app.data.export.PngExportRange
import com.screentrace.app.data.export.PngPosterData
import com.screentrace.app.data.export.PngReportExporter
import com.screentrace.app.data.prefs.AppLanguage
import com.screentrace.app.data.prefs.AppLocale
import com.screentrace.app.uikit.AppBreakdownMath
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/**
 * TD-05：PNG 分享长图海报的数据快照组装器（从 [AppViewModel] 抽离）。
 */
internal class PosterDataBuilder(
    private val repository: UsageRepository,
    private val todayProvider: () -> LocalDate,
    private val dailyGoalMin: () -> Int,
    private val language: () -> AppLanguage = { AppLanguage.ZH_CN }
) {
    /**
     * 14a 余项（v4）：按预览页选中的周期（今日 / 近7天 / 近30天）一次性查齐同源数据快照。
     *
     * - 选「今日」时：时段分布展示今日累计（副标题「今日」），避免单日无完整日导致空态；
     *   每日趋势自动补取含今日在内的近 7 天数据，用户勾选趋势卡时直接展示完整 7 天柱图与日均。
     * - 选「近7天 / 近30天」时：时段分布严格走 D-07 合格日质量仲裁算「日均」。
     */
    suspend fun buildPngPosterData(
        range: PngExportRange,
        appVersion: String
    ): Pair<String, PngPosterData>? = withContext(Dispatchers.IO) {
        try {
            val today = todayProvider()
            val now = LocalDateTime.now()
            val selection = range.toDateSelection(today)
            val trendSelection = if (range == PngExportRange.TODAY) {
                DateSelection.Range(today.minusDays(6), today)
            } else {
                selection
            }
            val yearMonth = YearMonth.from(selection.endDate)

            // 全部独立查询切至 IO 并发执行，彻底消除 7 天 / 30 天串行查库卡顿
            val (
                summary,
                daily,
                apps,
                hours,
                unlock,
                notification,
                trendDaily,
                trendSummary,
                topAppsPerDay,
                monthLevels
            ) = coroutineScope {
                val summaryDef = async { repository.summary(selection) }
                val dailyDef = async { repository.dailyTrend(selection) }
                val appsDef = async { repository.appRanking(selection, limit = AppViewModel.REPORT_APP_LIMIT) }
                val hoursDef = async { repository.hourlyDistribution(selection) }
                val unlockDef = async { repository.metricDetail(MetricKind.UNLOCK, selection) }
                val notifDef = async { repository.metricDetail(MetricKind.NOTIFICATION, selection) }
                val trendDailyDef = if (trendSelection == selection) dailyDef else async { repository.dailyTrend(trendSelection) }
                val trendSummaryDef = if (trendSelection == selection) summaryDef else async { repository.summary(trendSelection) }
                val topAppsPerDayDef = async { repository.topAppsPerDay(trendSelection, limit = Int.MAX_VALUE) }
                val monthLevelsDef = async { repository.monthLevels(yearMonth) }

                PosterQueryBundle(
                    summary = summaryDef.await(),
                    daily = dailyDef.await(),
                    apps = appsDef.await(),
                    hours = hoursDef.await(),
                    unlock = unlockDef.await(),
                    notification = notifDef.await(),
                    trendDaily = trendDailyDef.await(),
                    trendSummary = trendSummaryDef.await(),
                    topAppsPerDay = topAppsPerDayDef.await(),
                    monthLevels = monthLevelsDef.await()
                )
            }
            val lang = language()
            val en = lang.isEnglish()
            val trendTitle = if (range == PngExportRange.TODAY) {
                if (en) "7-day avg screen time" else "近 7 天日均亮屏"
            } else {
                if (en) "Daily avg screen time" else "日均亮屏"
            }

            // 时段分布：今日看当日累计，多日看 D-07 合格完整日日均
            val (periods, periodSubtitle) = if (range == PngExportRange.TODAY) {
                UsageCalculator.periodBuckets(hours) to (if (en) "Today" else "今日")
            } else {
                val eligibleDates = daily
                    .filter { it.isEligibleForFullDayStats(today) }
                    .map { it.date }
                val qualifiedHourly = if (eligibleDates.isEmpty()) {
                    QualifiedHourlyDistribution(emptyList(), 0)
                } else {
                    repository.qualifiedHourlyDistribution(eligibleDates)
                }
                UsageCalculator.dailyAveragePeriods(
                    UsageCalculator.periodBuckets(qualifiedHourly.buckets),
                    qualifiedHourly.eligibleDays
                ) to (if (en) "Daily avg" else "日均")
            }

            val reconciledPosterApps = if (range == PngExportRange.TODAY) {
                AppBreakdownMath.reconcileToScreenCap(apps, summary.totalScreenUnlockMin)
            } else {
                apps
            }
            val reconciledPosterTopApps = AppBreakdownMath
                .reconcileTopAppsPerDay(topAppsPerDay, trendDaily, limit = 3)

            val data = PngPosterData(
                range = range,
                selection = selection,
                rangeLabel = reportRangeLabel(selection, lang),
                exportedAt = now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")),
                appVersion = appVersion,
                summary = summary,
                dailyGoalMin = dailyGoalMin(),
                trendDaily = trendDaily,
                trendTitle = trendTitle,
                trendAverageMin = trendSummary.averageScreenUnlockMin,
                apps = reconciledPosterApps,
                topAppsPerDay = reconciledPosterTopApps,
                hours = hours,
                periods = periods,
                periodSubtitle = periodSubtitle,
                unlock = unlock,
                notification = notification,
                yearMonth = yearMonth,
                monthLevels = monthLevels,
                today = today,
                modules = range.defaultModules()
            )
            PngReportExporter.fileName(now) to data
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    /** 报告标题里的区间文案（与页面副标题同一口径，单日不带「天」）。 */
    private fun reportRangeLabel(selection: DateSelection, lang: AppLanguage): String =
        if (lang.isEnglish()) {
            when (selection) {
                is DateSelection.Day -> "${AppLocale.formatMonthDay(selection.date, lang)} · 1 day"
                is DateSelection.Range ->
                    "${AppLocale.formatMonthDay(selection.start, lang)} – " +
                        "${AppLocale.formatMonthDay(selection.end, lang)} · ${selection.days} days"
            }
        } else {
            when (selection) {
                is DateSelection.Day -> "${selection.date.monthValue}月${selection.date.dayOfMonth}日 · 1天"
                is DateSelection.Range ->
                    "${selection.start.monthValue}月${selection.start.dayOfMonth}日 – " +
                        "${selection.end.monthValue}月${selection.end.dayOfMonth}日 · ${selection.days}天"
            }
        }
}

private data class PosterQueryBundle(
    val summary: Summary,
    val daily: List<DailyPoint>,
    val apps: List<AppUsage>,
    val hours: List<HourBucket>,
    val unlock: MetricDetail,
    val notification: MetricDetail,
    val trendDaily: List<DailyPoint>,
    val trendSummary: Summary,
    val topAppsPerDay: Map<LocalDate, List<AppUsage>>,
    val monthLevels: List<CalendarLevel>
)
