package com.screentrace.app.ui

import com.screentrace.app.contract.Coverage
import com.screentrace.app.contract.DailyPoint
import com.screentrace.app.contract.MetricKind
import com.screentrace.app.contract.UsageCalculator
import com.screentrace.app.data.prefs.AppLanguage
import com.screentrace.app.data.prefs.AppLocale
import com.screentrace.app.ui.detail.MetricTable
import com.screentrace.app.ui.detail.MetricTableRow
import com.screentrace.app.uikit.AppBreakdownMath
import com.screentrace.app.uikit.BreakdownRow

/**
 * CR-30 阶段 E（§7-68）：TalkBack 读屏语义纯函数集合（无 Android 依赖，可直接 JVM 单测）。
 *
 * 所有图表摘要与数据表行播报均守住核心红线：
 * - **无记录 / 采集缺口**绝不播报为「0 次」或「0 分钟」；
 * - **日夜占比**缺分母（`null`）时绝不播报为「日间 0%，夜间 100%」。
 */
object AccessibilityDescriptions {

    private val PERIOD_LABELS = listOf("6点到12点", "12点到18点", "18点到22点", "22点到6点")
    private val PERIOD_LABELS_EN = listOf("6am–12pm", "12pm–6pm", "6pm–10pm", "10pm–6am")

    fun trendChartSummary(
        points: List<DailyPoint>,
        averageMinutes: Int?,
        language: AppLanguage = AppLanguage.ZH_CN
    ): String {
        val recorded = points.filter { it.recorded }
        if (language.isEnglish()) {
            if (recorded.isEmpty()) return "Screen time trend chart, no usage records in this range"
            val peak = recorded.maxByOrNull { it.minutes }
            val avgText = averageMinutes?.let { ", daily average ${AppLocale.formatDuration(it, language)}" }.orEmpty()
            val peakText = peak?.let {
                ", peak ${AppLocale.formatMonthDay(it.date, language)} ${AppLocale.formatDuration(it.minutes, language)}"
            }.orEmpty()
            val dayLabel = if (recorded.size == 1) "1 day recorded" else "${recorded.size} days recorded"
            return "Screen time trend chart, $dayLabel$avgText$peakText"
        }
        if (recorded.isEmpty()) return "亮屏趋势图，当前区间暂无使用记录"
        val peak = recorded.maxByOrNull { it.minutes }
        val avgText = averageMinutes?.let { "，日均 ${UsageCalculator.formatDuration(it)}" }.orEmpty()
        val peakText = peak?.let {
            "，最高 ${it.date.monthValue}月${it.date.dayOfMonth}日 ${UsageCalculator.formatDuration(it.minutes)}"
        }.orEmpty()
        return "亮屏趋势图，共 ${recorded.size} 天有记录$avgText$peakText"
    }

    fun periodDistributionSummary(
        periods: List<Int>,
        percents: List<Int>,
        language: AppLanguage = AppLanguage.ZH_CN
    ): String {
        val total = periods.sumOf { it.coerceAtLeast(0) }
        if (language.isEnglish()) {
            if (total <= 0) return "Time of day distribution, no data yet"
            val parts = (0 until 4).map { idx ->
                val mins = periods.getOrElse(idx) { 0 }.coerceAtLeast(0)
                val pct = percents.getOrElse(idx) { 0 }.coerceAtLeast(0)
                "${PERIOD_LABELS_EN[idx]} ${AppLocale.formatDuration(mins, language)} ($pct%)"
            }
            return "Time of day distribution: ${parts.joinToString(", ")}"
        }
        if (total <= 0) return "时段分布图，暂无时段数据"
        val parts = (0 until 4).map { idx ->
            val mins = periods.getOrElse(idx) { 0 }.coerceAtLeast(0)
            val pct = percents.getOrElse(idx) { 0 }.coerceAtLeast(0)
            "${PERIOD_LABELS[idx]} ${UsageCalculator.formatDuration(mins)} 占 $pct%"
        }
        return "时段分布：${parts.joinToString("，")}"
    }

    fun dayNightBarSummary(
        dayPercent: Int?,
        language: AppLanguage = AppLanguage.ZH_CN
    ): String {
        val split = AppBreakdownMath.dayNightSplit(dayPercent)
            ?: return if (language.isEnglish()) {
                "Day and night distribution, no data yet"
            } else {
                "日间与夜间分布暂无数据"
            }
        return if (language.isEnglish()) {
            "Daytime ${split.dayPercent}%, nighttime ${split.nightPercent}%"
        } else {
            "日间占比 ${split.dayPercent}%，夜间占比 ${split.nightPercent}%"
        }
    }

    fun appBreakdownSummary(
        rows: List<BreakdownRow>,
        language: AppLanguage = AppLanguage.ZH_CN
    ): String {
        if (language.isEnglish()) {
            if (rows.isEmpty()) return "App breakdown, no app data"
            val topText = rows.take(3).joinToString(", ") {
                val name = if (it.pkg == "_other_") "Other" else it.name
                "$name ${it.percent}%"
            }
            return "App breakdown bar, top: $topText"
        }
        if (rows.isEmpty()) return "应用构成，暂无应用数据"
        val topText = rows.take(3).joinToString("，") {
            "${it.name} ${it.percent}%"
        }
        return "应用构成色带，主要包含 $topText"
    }

    fun metricTableRowSummary(
        row: MetricTableRow,
        metric: MetricKind,
        singleDay: Boolean
    ): String {
        val unitLabel = when (metric) {
            MetricKind.UNLOCK -> "解锁"
            MetricKind.NOTIFICATION -> "通知"
        }
        if (!row.hasRecord || row.count == null) {
            val emptyDesc = when (row.coverage) {
                Coverage.GAP -> "拉取缺口"
                Coverage.NO_RECORD, Coverage.RECORDED -> MetricTable.emptyLabel(row.coverage, singleDay)
            }
            return "${row.label}，$emptyDesc"
        }
        val pctPart = if (row.percentText == "—") "" else "，占比 ${row.percentText}"
        return "${row.label}，$unitLabel ${row.count} 次$pctPart"
    }

    fun notificationAppRowSummary(name: String, interruptions: Int, seen: Int): String =
        "$name，打扰 $interruptions 次，已查看 $seen 次"
}
