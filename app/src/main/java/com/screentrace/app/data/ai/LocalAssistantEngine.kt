package com.screentrace.app.data.ai

import com.screentrace.app.contract.AppUsage
import com.screentrace.app.contract.DateSelection
import com.screentrace.app.contract.MetricKind
import com.screentrace.app.contract.PeriodSummaryCalculator
import com.screentrace.app.contract.UsageCalculator
import com.screentrace.app.contract.UsageRepository
import com.screentrace.app.uikit.AppBreakdownMath
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters

data class AssistantAppChip(
    val pkg: String,
    val name: String,
    val minutes: Int
)

enum class LocalIntent {
    TOTAL_USAGE,
    GOAL_PROGRESS,
    APP_BREAKDOWN,
    SPECIFIC_APP,
    UNLOCK_AND_NOTIFICATION,
    NIGHT_USAGE,
    WEEK_TREND,
    UNSUPPORTED
}

data class LocalAnswer(
    val intent: LocalIntent,
    val text: String,
    val highlightedApps: List<AssistantAppChip> = emptyList(),
    val suggestOnlineAi: Boolean = false
)

/**
 * 屏迹助手 · 离线本机问答引擎（模式 1：零网络请求，直查 [UsageRepository]）。
 *
 * 覆盖高频查询与轻量关键词/时间窗口匹配；当问题超出本地规则（例如开放式建议、
 * 跨维度深挖或主观规划）时，明确提示原因并支持一键切换设置 AI 或复制脱敏数据 Prompt。
 */
class LocalAssistantEngine(
    private val repository: UsageRepository,
    private val todayProvider: () -> LocalDate = { LocalDate.now() }
) {

    private data class QueryWindow(
        val label: String,
        val selection: DateSelection,
        val previousSelection: DateSelection?,
        val explicitWindow: Boolean
    )

    private data class CandidateApp(
        val pkg: String,
        val name: String,
        val categoryLabel: String
    )

    suspend fun answer(question: String, dailyGoalMin: Int?): LocalAnswer {
        val normalized = question.trim()
        val today = todayProvider()
        if (normalized.isEmpty()) {
            return answerTotalUsage(
                window = parseWindow("", today, defaultRangeDays = null),
                dailyGoalMin = dailyGoalMin
            )
        }
        val lower = normalized.lowercase()

        return when {
            containsAny(lower, GOAL_KEYWORDS) -> {
                val window = parseWindow(lower, today, defaultRangeDays = null)
                answerGoalProgress(window, dailyGoalMin)
            }
            containsAny(lower, NIGHT_KEYWORDS) -> {
                val window = parseWindow(lower, today, defaultRangeDays = 7)
                answerNightUsage(window)
            }
            containsAny(lower, UNLOCK_NOTIF_KEYWORDS) -> {
                val window = parseWindow(lower, today, defaultRangeDays = null)
                answerUnlockAndNotification(window, lower)
            }
            else -> {
                val window = parseWindow(lower, today, defaultRangeDays = null)
                val specificApp = findMentionedApp(lower, window.selection)
                when {
                    specificApp != null && !containsAny(lower, BREAKDOWN_ONLY_KEYWORDS) ->
                        answerSpecificApp(window, specificApp)
                    containsAny(lower, BREAKDOWN_KEYWORDS) ->
                        answerAppBreakdown(window)
                    containsAny(lower, TREND_KEYWORDS) ->
                        answerWeekTrend(parseWindow(lower, today, defaultRangeDays = 7))
                    containsAny(lower, TOTAL_KEYWORDS) || (window.explicitWindow && normalized.length <= 12) ->
                        answerTotalUsage(window, dailyGoalMin)
                    else -> LocalAnswer(
                        intent = LocalIntent.UNSUPPORTED,
                        text = "当前为「本机问答 · 不联网」模式，主要支持查询使用时长、每日目标、Top 应用与分类、指定应用时长、解锁/通知次数以及夜间熬夜情况。\n\n" +
                            "这个问题需要结合语境做综合解读：你可以在设置中接入自己的 AI 接口开启联网回答，或先复制脱敏后的屏幕数据到常用 AI 查看。",
                        suggestOnlineAi = true
                    )
                }
            }
        }
    }

    private suspend fun answerTotalUsage(
        window: QueryWindow,
        dailyGoalMin: Int?
    ): LocalAnswer {
        if (!repository.hasDataIn(window.selection)) {
            return LocalAnswer(
                intent = LocalIntent.TOTAL_USAGE,
                text = "${window.label}暂无屏幕使用记录。"
            )
        }
        val summary = repository.summary(window.selection)
        val previous = window.previousSelection?.let { prevSel ->
            if (repository.hasDataIn(prevSel)) repository.summary(prevSel) else null
        }
        val apps = reconciledApps(window.selection, summary.totalScreenUnlockMin).take(3)
        val isSingleDay = window.selection is DateSelection.Day
        val compare = UsageCalculator.compare(summary, previous, single = isSingleDay)

        val sb = StringBuilder()
        sb.append("**${window.label}累计亮屏 ${UsageCalculator.formatDuration(summary.totalScreenUnlockMin)}**")
        if (!isSingleDay) {
            sb.append("（有记录 ${summary.recordedDays}/${summary.totalDays} 天")
            summary.averageScreenUnlockMin?.let { avg ->
                sb.append("，完整日日均 ${UsageCalculator.formatDuration(avg)}")
            }
            sb.append("）")
        }
        if (compare.text != "暂无上一周期数据") {
            sb.append("，${compare.text}")
        }
        sb.append("。")

        if (isSingleDay && window.selection.startDate == todayProvider() && dailyGoalMin != null && dailyGoalMin > 0) {
            val delta = dailyGoalMin - summary.totalScreenUnlockMin
            sb.append("\n\n")
            if (delta >= 0) {
                sb.append("距离今日目标（${UsageCalculator.formatDuration(dailyGoalMin)}）还剩 **${UsageCalculator.formatDuration(delta)}**。")
            } else {
                sb.append("已超出今日目标（${UsageCalculator.formatDuration(dailyGoalMin)}）**${UsageCalculator.formatDuration(-delta)}**。")
            }
        }

        if (apps.isNotEmpty()) {
            val topDesc = apps.joinToString("、") {
                "${it.name}（${UsageCalculator.formatDuration(it.minutes)}）"
            }
            sb.append("\n\n主要使用应用：$topDesc。")
        }

        return LocalAnswer(
            intent = LocalIntent.TOTAL_USAGE,
            text = sb.toString(),
            highlightedApps = apps.map { AssistantAppChip(it.pkg, it.name, it.minutes) }
        )
    }

    private suspend fun answerGoalProgress(
        window: QueryWindow,
        dailyGoalMin: Int?
    ): LocalAnswer {
        if (dailyGoalMin == null || dailyGoalMin <= 0) {
            return LocalAnswer(
                intent = LocalIntent.GOAL_PROGRESS,
                text = "你还没有设置有效的每日使用目标，可在「设置 → 目标与采集」中设定每日时长上限。"
            )
        }
        val today = todayProvider()
        val targetSelection = if (window.explicitWindow && window.selection is DateSelection.Day) {
            window.selection
        } else {
            DateSelection.Day(today)
        }
        val targetLabel = if (targetSelection.startDate == today) "今天" else window.label
        val summary = repository.summary(targetSelection)
        if (!summary.hasAnyRecord && !repository.hasDataIn(targetSelection)) {
            return LocalAnswer(
                intent = LocalIntent.GOAL_PROGRESS,
                text = "${targetLabel}暂无使用记录，每日目标为 **${UsageCalculator.formatDuration(dailyGoalMin)}**。"
            )
        }
        val used = summary.totalScreenUnlockMin
        val pct = (used * 100 / dailyGoalMin).coerceAtLeast(0)
        val delta = dailyGoalMin - used
        val statusText = if (delta >= 0) {
            "还剩 **${UsageCalculator.formatDuration(delta)}** 可用"
        } else {
            "已超出目标 **${UsageCalculator.formatDuration(-delta)}**"
        }
        return LocalAnswer(
            intent = LocalIntent.GOAL_PROGRESS,
            text = "${targetLabel}已使用 **${UsageCalculator.formatDuration(used)}**，占每日目标（${UsageCalculator.formatDuration(dailyGoalMin)}）的 **$pct%**，$statusText。"
        )
    }

    private suspend fun answerAppBreakdown(window: QueryWindow): LocalAnswer {
        if (!repository.hasDataIn(window.selection)) {
            return LocalAnswer(
                intent = LocalIntent.APP_BREAKDOWN,
                text = "${window.label}暂无应用使用明细记录。"
            )
        }
        val summary = repository.summary(window.selection)
        val ranking = reconciledApps(window.selection, summary.totalScreenUnlockMin)
        if (ranking.isEmpty()) {
            return LocalAnswer(
                intent = LocalIntent.APP_BREAKDOWN,
                text = "${window.label}有基础汇总（${UsageCalculator.formatDuration(summary.totalScreenUnlockMin)}），但暂无分应用使用排行。"
            )
        }
        val denom = summary.totalScreenUnlockMin.takeIf { it > 0 }
            ?: ranking.sumOf { it.minutes }.coerceAtLeast(1)

        val sb = StringBuilder()
        sb.append("**${window.label}时间分布（Top ${minOf(5, ranking.size)}）**\n")
        ranking.take(5).forEachIndexed { idx, app ->
            val pct = (app.minutes * 100 / denom).coerceAtLeast(0)
            sb.append("${idx + 1}. **${app.name}** · ${UsageCalculator.formatDuration(app.minutes)}（$pct%，${app.categoryLabel}）\n")
        }

        val catTotals = LinkedHashMap<String, Int>()
        ranking.forEach { app ->
            catTotals[app.categoryLabel] = (catTotals[app.categoryLabel] ?: 0) + app.minutes
        }
        val catLine = catTotals.entries
            .sortedByDescending { it.value }
            .take(3)
            .joinToString("、") { (cat, mins) -> "$cat ${UsageCalculator.formatDuration(mins)}" }
        if (catLine.isNotEmpty()) {
            sb.append("\n主要分类：$catLine。")
        }

        return LocalAnswer(
            intent = LocalIntent.APP_BREAKDOWN,
            text = sb.toString().trim(),
            highlightedApps = ranking.take(5).map { AssistantAppChip(it.pkg, it.name, it.minutes) }
        )
    }

    private suspend fun answerSpecificApp(
        window: QueryWindow,
        candidate: CandidateApp
    ): LocalAnswer {
        if (!repository.hasDataIn(window.selection)) {
            return LocalAnswer(
                intent = LocalIntent.SPECIFIC_APP,
                text = "${window.label}暂无使用记录。"
            )
        }
        val summary = repository.summary(window.selection)
        val ranking = reconciledApps(window.selection, summary.totalScreenUnlockMin)
        val matched = ranking.firstOrNull { it.pkg == candidate.pkg }
            ?: ranking.firstOrNull { it.name.equals(candidate.name, ignoreCase = true) }
        if (matched == null || matched.minutes <= 0) {
            return LocalAnswer(
                intent = LocalIntent.SPECIFIC_APP,
                text = "${window.label}没有记录到「${candidate.name}」的使用时长。",
                highlightedApps = listOf(AssistantAppChip(candidate.pkg, candidate.name, 0))
            )
        }
        val denom = summary.totalScreenUnlockMin.takeIf { it > 0 }
            ?: ranking.sumOf { it.minutes }.coerceAtLeast(1)
        val pct = (matched.minutes * 100 / denom).coerceAtLeast(0)
        val launchPart = if (matched.launches > 0) "，启动 **${matched.launches}** 次" else ""
        return LocalAnswer(
            intent = LocalIntent.SPECIFIC_APP,
            text = "${window.label}「**${matched.name}**」（${matched.categoryLabel}）累计使用 **${UsageCalculator.formatDuration(matched.minutes)}**，占同期总时长的 **$pct%**$launchPart。",
            highlightedApps = listOf(AssistantAppChip(matched.pkg, matched.name, matched.minutes))
        )
    }

    private suspend fun reconciledApps(selection: DateSelection, capMinutes: Int): List<AppUsage> {
        val raw = repository.appRanking(selection, limit = Int.MAX_VALUE)
        return AppBreakdownMath.reconcileToScreenCap(raw, capMinutes)
    }

    private suspend fun answerUnlockAndNotification(
        window: QueryWindow,
        lowerQuestion: String
    ): LocalAnswer {
        val askUnlock = containsAny(lowerQuestion, UNLOCK_ONLY_KEYWORDS)
        val askNotif = containsAny(lowerQuestion, NOTIF_ONLY_KEYWORDS)
        val showUnlock = askUnlock || !askNotif
        val showNotif = askNotif || !askUnlock

        val unlockDetail = if (showUnlock) repository.metricDetail(MetricKind.UNLOCK, window.selection) else null
        val notifDetail = if (showNotif) repository.metricDetail(MetricKind.NOTIFICATION, window.selection) else null

        val parts = mutableListOf<String>()
        val chips = mutableListOf<AssistantAppChip>()

        if (unlockDetail != null) {
            if (!unlockDetail.hasEventSource) {
                parts += "解锁次数：暂无解锁事件记录（当前数据源未记录锁屏/解锁事件）"
            } else {
                val extra = buildString {
                    unlockDetail.dailyAverage?.let { avg -> append("，日均 $avg 次") }
                    unlockDetail.peakHour?.let { hr ->
                        append("，高峰在 ${hr.toString().padStart(2, '0')}:00 档")
                    }
                }
                parts += "屏幕解锁共 **${unlockDetail.total}** 次$extra"
            }
        }

        if (notifDetail != null) {
            if (!notifDetail.hasEventSource) {
                parts += "通知打扰：暂无通知事件记录（当前数据源未记录系统通知事件）"
            } else {
                val counts = notifDetail.notification
                val seenText = if (counts != null) "（已查看 ${counts.seen} 次）" else ""
                val topNotifText = if (notifDetail.appRanking.isNotEmpty()) {
                    val topNames = notifDetail.appRanking.take(3).joinToString("、") {
                        "${it.name} ${it.interruptions}次"
                    }
                    "，主要来自 $topNames"
                } else {
                    ""
                }
                parts += "收到通知打扰 **${notifDetail.total}** 次$seenText$topNotifText"
                notifDetail.appRanking.take(3).forEach { item ->
                    chips += AssistantAppChip(item.pkg, item.name, 0)
                }
            }
        }

        val text = if (parts.isEmpty()) {
            "${window.label}暂无解锁与通知事件记录。"
        } else {
            "**${window.label}互动情况**\n" + parts.joinToString("\n") { "- $it" }
        }
        return LocalAnswer(
            intent = LocalIntent.UNLOCK_AND_NOTIFICATION,
            text = text,
            highlightedApps = chips
        )
    }

    private suspend fun answerNightUsage(window: QueryWindow): LocalAnswer {
        if (!repository.hasDataIn(window.selection)) {
            return LocalAnswer(
                intent = LocalIntent.NIGHT_USAGE,
                text = "${window.label}暂无使用记录，无法分析夜间熬夜情况。"
            )
        }
        val dates = enumerateDates(window.selection)
        var totalHourlyMinutes = 0
        var nightMinutes = 0
        var nightActiveDays = 0
        var peakNightDate: LocalDate? = null
        var peakNightMinutes = 0
        var latestNightDate: LocalDate? = null
        var latestNightHour: Int? = null
        var latestScore = -1

        dates.forEach { day ->
            val buckets = repository.hourlyDistribution(DateSelection.Day(day))
            if (buckets.isEmpty()) return@forEach
            totalHourlyMinutes += buckets.sumOf { it.minutes }
            val dayNightBuckets = buckets.filter { (it.hour == 23 || it.hour in 0..4) && it.minutes > 0 }
            val dayNightMin = dayNightBuckets.sumOf { it.minutes }
            if (dayNightMin > 0) {
                nightMinutes += dayNightMin
                nightActiveDays++
                if (dayNightMin > peakNightMinutes) {
                    peakNightMinutes = dayNightMin
                    peakNightDate = day
                }
                dayNightBuckets.forEach { b ->
                    val score = if (b.hour == 23) 0 else b.hour + 1
                    if (score > latestScore) {
                        latestScore = score
                        latestNightHour = b.hour
                        latestNightDate = day
                    }
                }
            }
        }

        if (totalHourlyMinutes == 0) {
            return LocalAnswer(
                intent = LocalIntent.NIGHT_USAGE,
                text = "${window.label}暂无逐小时分布记录，无法统计夜间（23:00–05:00）熬夜情况。"
            )
        }
        if (nightMinutes == 0) {
            return LocalAnswer(
                intent = LocalIntent.NIGHT_USAGE,
                text = "${window.label}在夜间（23:00–05:00）暂未记录到亮屏使用，整体作息很规律。"
            )
        }

        val sb = StringBuilder()
        sb.append("${window.label}夜间（23:00–05:00）共有 **$nightActiveDays** 天存在亮屏，累计 **${UsageCalculator.formatDuration(nightMinutes)}**。")
        peakNightDate?.let { d ->
            sb.append("\n- 夜间使用最久：${d.format(MONTH_DAY)}（${PeriodSummaryCalculator.weekdayLabel(d)}）${UsageCalculator.formatDuration(peakNightMinutes)}")
        }
        if (latestNightDate != null && latestNightHour != null) {
            val hStr = latestNightHour!!.toString().padStart(2, '0')
            sb.append("\n- 最晚活跃时段：${latestNightDate!!.format(MONTH_DAY)} $hStr:00 档")
        }
        return LocalAnswer(
            intent = LocalIntent.NIGHT_USAGE,
            text = sb.toString()
        )
    }

    private suspend fun answerWeekTrend(window: QueryWindow): LocalAnswer {
        if (!repository.hasDataIn(window.selection)) {
            return LocalAnswer(
                intent = LocalIntent.WEEK_TREND,
                text = "${window.label}暂无趋势数据。"
            )
        }
        val summary = repository.summary(window.selection)
        val previous = window.previousSelection?.let { prevSel ->
            if (repository.hasDataIn(prevSel)) repository.summary(prevSel) else null
        }
        val trend = repository.dailyTrend(window.selection).filter { it.recorded }
        val compare = UsageCalculator.compare(summary, previous, single = false)

        val sb = StringBuilder()
        sb.append("**${window.label}使用趋势**\n")
        sb.append("- 累计 **${UsageCalculator.formatDuration(summary.totalScreenUnlockMin)}**（有记录 ${summary.recordedDays}/${summary.totalDays} 天")
        summary.averageScreenUnlockMin?.let { avg ->
            sb.append("，完整日日均 ${UsageCalculator.formatDuration(avg)}")
        }
        sb.append("）")
        if (compare.text != "暂无上一周期数据") {
            sb.append("，${compare.text}")
        }
        if (trend.isNotEmpty()) {
            val maxDay = trend.maxByOrNull { it.minutes }
            val minDay = trend.minByOrNull { it.minutes }
            if (maxDay != null) {
                sb.append("\n- 最久一天：${maxDay.date.format(MONTH_DAY)}（${PeriodSummaryCalculator.weekdayLabel(maxDay.date)}）${UsageCalculator.formatDuration(maxDay.minutes)}")
            }
            if (minDay != null && minDay.date != maxDay?.date) {
                sb.append("\n- 最少一天：${minDay.date.format(MONTH_DAY)}（${PeriodSummaryCalculator.weekdayLabel(minDay.date)}）${UsageCalculator.formatDuration(minDay.minutes)}")
            }
        }
        return LocalAnswer(
            intent = LocalIntent.WEEK_TREND,
            text = sb.toString()
        )
    }

    private suspend fun findMentionedApp(
        lowerQuestion: String,
        selection: DateSelection
    ): CandidateApp? {
        val candidates = linkedMapOf<String, CandidateApp>()
        repository.appRanking(selection, limit = 100).forEach { app ->
            candidates[app.pkg] = CandidateApp(app.pkg, app.name, app.categoryLabel)
        }
        repository.appCategories().forEach { row ->
            candidates.putIfAbsent(row.pkg, CandidateApp(row.pkg, row.name, row.categoryLabel))
        }
        if (candidates.isEmpty()) return null

        val expandedTerms = linkedSetOf<String>()
        APP_ALIASES.forEach { (alias, canonical) ->
            if (lowerQuestion.contains(alias)) {
                expandedTerms += canonical.lowercase()
            }
        }

        val matches = candidates.values.mapNotNull { candidate ->
            val cleanName = candidate.name.trim().lowercase()
            if (cleanName.isEmpty()) return@mapNotNull null
            val directHit = lowerQuestion.contains(cleanName)
            val aliasHit = expandedTerms.any { term -> cleanName.contains(term) || term.contains(cleanName) }
            if (!directHit && !aliasHit) return@mapNotNull null
            val score = if (directHit) cleanName.length * 10 else cleanName.length
            candidate to score
        }
        return matches.maxByOrNull { it.second }?.first
    }

    private fun parseWindow(
        lowerQuestion: String,
        today: LocalDate,
        defaultRangeDays: Int?
    ): QueryWindow {
        return when {
            lowerQuestion.contains("前天") -> {
                val d = today.minusDays(2)
                QueryWindow("前天（${d.format(MONTH_DAY)}）", DateSelection.Day(d), DateSelection.Day(d.minusDays(1)), true)
            }
            lowerQuestion.contains("昨天") || lowerQuestion.contains("昨日") || lowerQuestion.contains("yesterday") -> {
                val d = today.minusDays(1)
                QueryWindow("昨天（${d.format(MONTH_DAY)}）", DateSelection.Day(d), DateSelection.Day(d.minusDays(1)), true)
            }
            lowerQuestion.contains("今天") || lowerQuestion.contains("今日") || lowerQuestion.contains("today") -> {
                QueryWindow("今天", DateSelection.Day(today), DateSelection.Day(today.minusDays(1)), true)
            }
            lowerQuestion.contains("上周") || lowerQuestion.contains("last week") -> {
                val mon = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks(1)
                val sun = mon.plusDays(6)
                QueryWindow("上周", DateSelection.Range(mon, sun), DateSelection.Range(mon.minusWeeks(1), sun.minusWeeks(1)), true)
            }
            lowerQuestion.contains("本周") || lowerQuestion.contains("这周") || lowerQuestion.contains("this week") -> {
                val mon = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                val prevMon = mon.minusWeeks(1)
                val prevEnd = today.minusWeeks(1)
                QueryWindow("本周", DateSelection.Range(mon, today), DateSelection.Range(prevMon, prevEnd), true)
            }
            containsAny(lowerQuestion, LAST_7_DAYS_KEYWORDS) -> {
                val start = today.minusDays(6)
                QueryWindow("近 7 天", DateSelection.Range(start, today), DateSelection.Range(start.minusDays(7), start.minusDays(1)), true)
            }
            lowerQuestion.contains("上月") || lowerQuestion.contains("上个月") || lowerQuestion.contains("last month") -> {
                val prevYm = YearMonth.from(today).minusMonths(1)
                val prevPrevYm = prevYm.minusMonths(1)
                QueryWindow(
                    "上月",
                    DateSelection.Range(prevYm.atDay(1), prevYm.atEndOfMonth()),
                    DateSelection.Range(prevPrevYm.atDay(1), prevPrevYm.atEndOfMonth()),
                    true
                )
            }
            lowerQuestion.contains("本月") || lowerQuestion.contains("这个月") || lowerQuestion.contains("this month") -> {
                val ym = YearMonth.from(today)
                val prevYm = ym.minusMonths(1)
                val daySpan = today.dayOfMonth
                val prevEndDay = minOf(daySpan, prevYm.lengthOfMonth())
                QueryWindow(
                    "本月",
                    DateSelection.Range(ym.atDay(1), today),
                    DateSelection.Range(prevYm.atDay(1), prevYm.atDay(prevEndDay)),
                    true
                )
            }
            lowerQuestion.contains("本年") || lowerQuestion.contains("今年") || lowerQuestion.contains("this year") -> {
                val yearStart = today.withDayOfYear(1)
                val prevStart = yearStart.minusYears(1)
                val prevEnd = minOf(today.minusYears(1), prevStart.withDayOfYear(prevStart.lengthOfYear()))
                QueryWindow(
                    "本年",
                    DateSelection.Range(yearStart, today),
                    DateSelection.Range(prevStart, prevEnd),
                    true
                )
            }
            containsAny(lowerQuestion, LAST_30_DAYS_KEYWORDS) -> {
                val start = today.minusDays(29)
                QueryWindow("近 30 天", DateSelection.Range(start, today), DateSelection.Range(start.minusDays(30), start.minusDays(1)), true)
            }
            defaultRangeDays != null && defaultRangeDays > 1 -> {
                val start = today.minusDays(defaultRangeDays.toLong() - 1)
                QueryWindow(
                    "近 $defaultRangeDays 天",
                    DateSelection.Range(start, today),
                    DateSelection.Range(start.minusDays(defaultRangeDays.toLong()), start.minusDays(1)),
                    false
                )
            }
            else -> QueryWindow("今天", DateSelection.Day(today), DateSelection.Day(today.minusDays(1)), false)
        }
    }

    private fun enumerateDates(selection: DateSelection): List<LocalDate> {
        val result = mutableListOf<LocalDate>()
        var cur = selection.startDate
        val maxEnd = selection.startDate.plusDays(30)
        val end = if (selection.endDate.isAfter(maxEnd)) maxEnd else selection.endDate
        while (!cur.isAfter(end)) {
            result += cur
            cur = cur.plusDays(1)
        }
        return result
    }

    private fun containsAny(text: String, keywords: List<String>): Boolean =
        keywords.any { text.contains(it) }

    companion object {
        private val MONTH_DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("M月d日")

        private val GOAL_KEYWORDS = listOf("目标", "限额", "还剩", "剩余", "超标", "达标", "goal", "limit", "remaining")
        private val NIGHT_KEYWORDS = listOf("熬夜", "夜间", "夜里", "半夜", "晚睡", "凌晨", "最晚", "几点睡", "late-night", "night", "sleep")
        private val UNLOCK_NOTIF_KEYWORDS = listOf("解锁", "亮屏次数", "拿起", "通知", "打扰", "消息提醒", "unlock", "notification", "notif")
        private val UNLOCK_ONLY_KEYWORDS = listOf("解锁", "亮屏次数", "拿起", "unlock")
        private val NOTIF_ONLY_KEYWORDS = listOf("通知", "打扰", "消息提醒", "notification", "notif")
        private val BREAKDOWN_KEYWORDS = listOf("花在哪", "花哪", "排行", "最多", "哪几个", "什么应用", "应用构成", "分类", "占比", "干嘛", "干了什么", "time go", "top apps", "breakdown", "category")
        private val BREAKDOWN_ONLY_KEYWORDS = listOf("排行", "前几", "哪几个", "应用构成", "分类占比", "top apps", "breakdown")
        private val TREND_KEYWORDS = listOf("趋势", "对比", "变化", "多用了", "少用了", "每天", "哪天最多", "哪天最久", "trend", "compare", "vs")
        private val TOTAL_KEYWORDS = listOf(
            "用了多久", "使用时间", "使用情况", "屏幕时间", "亮屏", "时长",
            "怎么样", "总结", "概览", "解读", "周报", "月报", "年报", "情况", "多少时间", "几小时", "多久",
            "how much", "screen time", "summary", "overview"
        )
        private val LAST_7_DAYS_KEYWORDS = listOf("近7天", "最近7天", "近七天", "最近七天", "近一周", "最近一周", "7天", "last 7", "past 7")
        private val LAST_30_DAYS_KEYWORDS = listOf("近30天", "最近30天", "近三十天", "最近三十天", "30天", "last 30", "past 30")

        private val APP_ALIASES = mapOf(
            "b站" to "哔哩哔哩",
            "bilibili" to "哔哩哔哩",
            "vx" to "微信",
            "wx" to "微信",
            "wechat" to "微信",
            "dy" to "抖音",
            "douyin" to "抖音",
            "xhs" to "小红书",
            "tb" to "淘宝",
            "pdd" to "拼多多"
        )
    }
}
