package com.screentrace.app.data.ai

import com.screentrace.app.contract.DateSelection
import com.screentrace.app.contract.MetricKind
import com.screentrace.app.contract.PeriodSummary
import com.screentrace.app.contract.PeriodSummaryCalculator
import com.screentrace.app.contract.UsageCalculator
import com.screentrace.app.contract.UsageRepository
import com.screentrace.app.uikit.AppBreakdownMath
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters

data class AssistantDataSnapshot(
    val contextText: String,
    val includeAppNames: Boolean,
    val dateRangeLabel: String,
    val highlightedApps: List<AssistantAppChip> = emptyList()
)

/**
 * 屏迹助手 · 联网模式上下文拼装器（单次精简请求，不做多轮 Tool-calling）。
 *
 * 隐私红线（纯 JVM 单测）：
 * - 绝不读取或输出包名（`app.pkg`）；
 * - 绝不包含逐条事件时间戳（`occurredAtMs`、`lastUpdatedAtMs` 等）或 dump 原文；
 * - [includeAppNames] 为 false 时，所有应用名统一脱敏为 `应用 #1（分类）` 等稳定编号。
 */
object AssistantContextBuilder {

    private val MONTH_DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("M月d日")
    private val SHORT_DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("M/d")
    private const val MAX_CUSTOM_LEN = 300

    suspend fun buildSnapshot(
        repository: UsageRepository,
        today: LocalDate,
        dailyGoalMin: Int?,
        includeAppNames: Boolean,
        focusPeriod: PeriodSummary? = null,
        questionHint: String? = null
    ): AssistantDataSnapshot {
        val todaySel = DateSelection.Day(today)
        val yesterdaySel = DateSelection.Day(today.minusDays(1))
        val last7Sel = DateSelection.Range(today.minusDays(6), today)
        val prev7Sel = DateSelection.Range(today.minusDays(13), today.minusDays(7))
        val weekStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val thisWeekSel = DateSelection.Range(weekStart, today)
        val lastWeekSel = DateSelection.Range(weekStart.minusWeeks(1), today.minusWeeks(1))

        val todaySummary = repository.summary(todaySel)
        val yesterdaySummary = if (repository.hasDataIn(yesterdaySel)) repository.summary(yesterdaySel) else null
        val last7Summary = repository.summary(last7Sel)
        val prev7Summary = if (repository.hasDataIn(prev7Sel)) repository.summary(prev7Sel) else null
        val last7Trend = repository.dailyTrend(last7Sel)
        val thisWeekSummary = if (repository.hasDataIn(thisWeekSel)) repository.summary(thisWeekSel) else null
        val lastWeekSummary = if (repository.hasDataIn(lastWeekSel)) repository.summary(lastWeekSel) else null

        val todayApps = AppBreakdownMath.reconcileToScreenCap(
            repository.appRanking(todaySel, limit = Int.MAX_VALUE),
            todaySummary.totalScreenUnlockMin
        ).take(8)
        val last7Apps = AppBreakdownMath.reconcileToScreenCap(
            repository.appRanking(last7Sel, limit = Int.MAX_VALUE),
            last7Summary.totalScreenUnlockMin
        ).take(10)
        val unlockToday = repository.metricDetail(MetricKind.UNLOCK, todaySel)
        val notifToday = repository.metricDetail(MetricKind.NOTIFICATION, todaySel)

        val aliasMap = LinkedHashMap<String, String>()
        val sourceList = (todayApps + last7Apps).distinctBy { it.pkg }
        sourceList.forEachIndexed { idx, app ->
            aliasMap[app.pkg] = if (includeAppNames) app.name else "应用 #${idx + 1}"
        }
        fun displayAppName(pkg: String, fallbackName: String, fallbackIdx: Int): String =
            aliasMap[pkg] ?: if (includeAppNames) fallbackName else "应用 #${fallbackIdx + 1}"

        // 近 7 天夜间（23:00–04:59）逐日统计
        var totalHourlyMin = 0
        var nightMinTotal = 0
        var nightDays = 0
        var peakNightDate: LocalDate? = null
        var peakNightMin = 0
        for (i in 6 downTo 0) {
            val d = today.minusDays(i.toLong())
            val buckets = repository.hourlyDistribution(DateSelection.Day(d))
            if (buckets.isEmpty()) continue
            totalHourlyMin += buckets.sumOf { it.minutes }
            val dNight = buckets.filter { (it.hour == 23 || it.hour in 0..4) && it.minutes > 0 }.sumOf { it.minutes }
            if (dNight > 0) {
                nightMinTotal += dNight
                nightDays++
                if (dNight > peakNightMin) {
                    peakNightMin = dNight
                    peakNightDate = d
                }
            }
        }

        val text = buildString {
            appendLine("参考日期：${today.format(MONTH_DAY)}（${PeriodSummaryCalculator.weekdayLabel(today)}）")
            if (dailyGoalMin != null && dailyGoalMin > 0) {
                appendLine("每日目标：${UsageCalculator.formatDuration(dailyGoalMin)}")
            }

            // 1. 今日与昨日对比
            val todayTotal = todaySummary.totalScreenUnlockMin
            val todayCompare = UsageCalculator.compare(todaySummary, yesterdaySummary, single = true).text
            appendLine("今日亮屏：${UsageCalculator.formatDuration(todayTotal)}（$todayCompare）")
            if (dailyGoalMin != null && dailyGoalMin > 0) {
                val delta = dailyGoalMin - todayTotal
                val goalDesc = if (delta >= 0) {
                    "距离目标还剩 ${UsageCalculator.formatDuration(delta)}"
                } else {
                    "超出目标 ${UsageCalculator.formatDuration(-delta)}"
                }
                appendLine("今日目标进度：$goalDesc")
            }

            // 今日互动事件
            val interactionParts = buildList {
                if (unlockToday.hasEventSource) {
                    add("今日解锁 ${unlockToday.total} 次")
                } else {
                    add("今日解锁事件未采集")
                }
                if (notifToday.hasEventSource) {
                    val seen = notifToday.notification?.seen
                    add(
                        if (seen != null) "通知打扰 ${notifToday.total} 次（已查看 $seen 次）"
                        else "通知打扰 ${notifToday.total} 次"
                    )
                } else {
                    add("今日通知事件未采集")
                }
            }
            appendLine("今日互动：${interactionParts.joinToString("，")}")

            // 2. 本周与近 7 天趋势
            if (thisWeekSummary != null) {
                val wkCompare = UsageCalculator.compare(thisWeekSummary, lastWeekSummary, single = false).text
                val wkAvg = thisWeekSummary.averageScreenUnlockMin?.let { "，完整日日均 ${UsageCalculator.formatDuration(it)}" }.orEmpty()
                appendLine("本周汇总：累计 ${UsageCalculator.formatDuration(thisWeekSummary.totalScreenUnlockMin)}$wkAvg（$wkCompare）")
            }
            if (last7Summary.hasAnyRecord) {
                val l7Compare = UsageCalculator.compare(last7Summary, prev7Summary, single = false).text
                val l7Avg = last7Summary.averageScreenUnlockMin?.let { "，完整日日均 ${UsageCalculator.formatDuration(it)}" }.orEmpty()
                appendLine("近 7 天汇总：累计 ${UsageCalculator.formatDuration(last7Summary.totalScreenUnlockMin)}（有记录 ${last7Summary.recordedDays}/7 天$l7Avg，$l7Compare）")
            }
            val recordedDays = last7Trend.filter { it.recorded }
            if (recordedDays.isNotEmpty()) {
                val pointsText = recordedDays.joinToString("、") { p ->
                    val tag = if (p.isToday) "(今)" else ""
                    "${p.date.format(SHORT_DAY)}$tag ${UsageCalculator.formatDuration(p.minutes)}"
                }
                appendLine("近 7 天逐日：$pointsText")
            }

            // 3. 夜间熬夜情况
            if (totalHourlyMin > 0) {
                val peakDesc = peakNightDate?.let { "，最高在 ${it.format(MONTH_DAY)}（${UsageCalculator.formatDuration(peakNightMin)}）" }.orEmpty()
                appendLine("近 7 天夜间（23:00–04:59）：共 $nightDays 天有夜间亮屏，累计 ${UsageCalculator.formatDuration(nightMinTotal)}$peakDesc")
            }

            // 4. 今日与近 7 天 Top 应用及分类
            if (todayApps.isNotEmpty()) {
                val denom = todayTotal.takeIf { it > 0 } ?: todayApps.sumOf { it.minutes }.coerceAtLeast(1)
                appendLine("今日 Top 应用：")
                todayApps.take(5).forEachIndexed { idx, app ->
                    val pct = (app.minutes * 100 / denom).coerceAtLeast(0)
                    val label = displayAppName(app.pkg, app.name, idx)
                    appendLine("- $label（${app.categoryLabel}）：${UsageCalculator.formatDuration(app.minutes)}（$pct%）")
                }
            }
            if (last7Apps.isNotEmpty()) {
                val denom = last7Summary.totalScreenUnlockMin.takeIf { it > 0 }
                    ?: last7Apps.sumOf { it.minutes }.coerceAtLeast(1)
                val catTotals = LinkedHashMap<String, Int>()
                last7Apps.forEach { app ->
                    catTotals[app.categoryLabel] = (catTotals[app.categoryLabel] ?: 0) + app.minutes
                }
                val catLine = catTotals.entries
                    .sortedByDescending { it.value }
                    .take(5)
                    .joinToString("，") { (cat, mins) ->
                        "$cat ${UsageCalculator.formatDuration(mins)}（${mins * 100 / denom}%）"
                    }
                if (catLine.isNotEmpty()) {
                    appendLine("近 7 天分类构成：$catLine")
                }
                appendLine("近 7 天 Top 应用：")
                last7Apps.take(6).forEachIndexed { idx, app ->
                    val pct = (app.minutes * 100 / denom).coerceAtLeast(0)
                    val label = displayAppName(app.pkg, app.name, idx)
                    val launchDesc = if (app.launches > 0) "，启动 ${app.launches} 次" else ""
                    appendLine("- $label（${app.categoryLabel}）：${UsageCalculator.formatDuration(app.minutes)}（$pct%$launchDesc）")
                }
            }

            // 5. 若从周期页直达，附带该周期核心摘要
            if (focusPeriod != null) {
                appendLine()
                appendLine("用户当前关注的周期：${focusPeriod.title}（${focusPeriod.subtitle}）")
                appendLine("- 同期总亮屏：${UsageCalculator.formatDuration(focusPeriod.summary.totalScreenUnlockMin)}，${focusPeriod.compare.text}")
                focusPeriod.summary.averageScreenUnlockMin?.let { avg ->
                    appendLine("- 完整日日均：${UsageCalculator.formatDuration(avg)}")
                }
                focusPeriod.extremes.longestDate?.let { d ->
                    appendLine("- 最久日：${d.format(MONTH_DAY)} ${UsageCalculator.formatDuration(focusPeriod.extremes.longestMinutes)}")
                }
                if (focusPeriod.nightPercent > 0) {
                    appendLine("- 夜间（22:00–06:00）占比：${focusPeriod.nightPercent}%")
                }
            }
        }.trim()

        val hintLower = questionHint.orEmpty().lowercase()
        val relevant = if (hintLower.isNotBlank()) {
            val hit = sourceList.filter { app ->
                val n = app.name.trim().lowercase()
                n.isNotEmpty() && hintLower.contains(n)
            }
            if (hit.isNotEmpty()) hit else todayApps.ifEmpty { last7Apps }
        } else {
            todayApps.ifEmpty { last7Apps }
        }.take(5).map { AssistantAppChip(it.pkg, it.name, it.minutes) }

        val dateRangeLabel = focusPeriod?.subtitle
            ?: "${today.minusDays(6).format(MONTH_DAY)} – ${today.format(MONTH_DAY)}"

        return AssistantDataSnapshot(
            contextText = text,
            includeAppNames = includeAppNames,
            dateRangeLabel = dateRangeLabel,
            highlightedApps = relevant
        )
    }

    fun buildSystemPrompt(
        snapshot: AssistantDataSnapshot,
        customInstruction: String = ""
    ): String {
        val cleanCustom = customInstruction.trim().take(MAX_CUSTOM_LEN)
        return buildString {
            appendLine("你是手机屏幕使用时间应用「屏迹」内置的数据分析助手。")
            appendLine("回答准则：")
            appendLine("1. 严格基于下方「用户屏幕数据快照」回答问题，只引用真实存在的数字，未知或未采集的数据如实说明，严禁编造数字或事件。")
            appendLine("2. 用简洁直观的中文作答，可使用精炼小标题与列表，重点给 1–3 条低阻力、可落地的建议，避免空洞说教。")
            appendLine("3. 不要输出任何工具调用标签、XML 控制标签（如 <tool_call>）或代码。")
            if (cleanCustom.isNotEmpty()) {
                appendLine()
                appendLine("用户补充偏好：$cleanCustom")
            }
            appendLine()
            appendLine("【用户屏幕数据快照（脱敏聚合）】")
            append(snapshot.contextText)
        }
    }

    fun buildOfflineCopyPrompt(
        snapshot: AssistantDataSnapshot,
        question: String
    ): String = buildString {
        appendLine("请根据以下手机屏幕使用时间统计数据，直接回答我的问题（给出具体、克制、可落地的观察与建议）：")
        appendLine()
        appendLine("问题：${question.trim()}")
        appendLine()
        appendLine("【屏幕使用数据（已脱敏）】")
        append(snapshot.contextText)
    }
}
