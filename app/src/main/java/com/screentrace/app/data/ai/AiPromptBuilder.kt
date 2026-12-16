package com.screentrace.app.data.ai

import com.screentrace.app.contract.DayQuality
import com.screentrace.app.contract.PeriodSummary
import com.screentrace.app.contract.PeriodSummaryCalculator
import com.screentrace.app.contract.PeriodType
import com.screentrace.app.contract.UsageCalculator
import java.time.DayOfWeek
import java.time.format.DateTimeFormatter

data class AiPromptPayload(
    val systemPrompt: String,
    val userPrompt: String,
    val clipboardText: String
)

/**
 * AI 2.0：周期点评分析视角预设，用户可一键切换不同关注点。
 */
enum class AiAnalysisStyle(
    val id: String,
    val label: String,
    val focusPrompt: String
) {
    BALANCED(
        id = "balanced",
        label = "综合复盘",
        focusPrompt = "全面观察使用节奏、分类主因与 2–3 条低阻力调整建议。"
    ),
    SLEEP(
        id = "sleep",
        label = "作息熬夜",
        focusPrompt = "重点剖析夜间（22:00–06:00）占比、高波动日与睡前放下手机的可行动作。"
    ),
    FOCUS(
        id = "focus",
        label = "专注降噪",
        focusPrompt = "重点剖析碎片化解锁频率、高耗时分类与减少分心的具体边界。"
    ),
    STRICT(
        id = "strict",
        label = "直球教练",
        focusPrompt = "直白指出最大时间黑洞，给出带量化目标的硬性执行方案，不要客套寒暄。"
    );

    companion object {
        fun fromId(id: String?): AiAnalysisStyle =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: BALANCED
    }
}

/**
 * 批 14b / AI 2.0（§5.11 / §7-28）：从聚合的 [PeriodSummary] 生成结构化提示词。
 *
 * 隐私红线（纯函数，JVM 直接单测）：
 * - 绝不读取或输出包名（`app.pkg`）；
 * - 绝不包含逐条事件时间戳（`occurredAtMs`、`lastUpdatedAtMs` 等）或 dump 原文；
 * - [includeAppNames] 为 false（默认）时，Top 应用与本地结论中的应用名统一脱敏为 `应用 #1`、`应用 #2` 等。
 */
object AiPromptBuilder {

    private val MONTH_DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("M月d日")
    private val SHORT_DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("M/d")
    private val PERIOD_LABELS = listOf("06–12", "12–18", "18–22", "22–06")
    private const val MAX_CUSTOM_INSTRUCTION_LEN = 300

    fun buildPrompt(
        period: PeriodSummary,
        includeAppNames: Boolean = false,
        style: AiAnalysisStyle = AiAnalysisStyle.BALANCED,
        dailyGoalMin: Int? = null,
        customInstruction: String = ""
    ): AiPromptPayload {
        val topApps = period.topApps.take(5)
        val cleanCustom = customInstruction.trim().take(MAX_CUSTOM_INSTRUCTION_LEN)
        val systemPrompt = buildSystemPrompt(style, cleanCustom)

        val userPrompt = buildString {
            val statusSuffix = if (period.range.unfinished) "（未结束）" else ""
            appendLine("周期：${period.title}$statusSuffix · ${period.subtitle}")
            appendLine("分析视角：${style.label}")
            appendLine("总屏幕使用时长：${UsageCalculator.formatDuration(period.summary.totalScreenUnlockMin)}")
            val avgText = period.summary.averageScreenUnlockMin
                ?.let { UsageCalculator.formatDuration(it) }
                ?: "暂无完整日均值"
            appendLine("完整日日均：$avgText")
            appendLine("周期对比：${period.compare.text}")
            appendLine(
                "数据覆盖：有记录 ${period.summary.recordedDays} 天 / 共 ${period.summary.totalDays} 天" +
                    "（完整日 ${period.summary.completeDays} 天" +
                    (if (period.gapDays > 0) "，${period.gapDays} 天无数据" else "") +
                    "）"
            )

            if (dailyGoalMin != null && dailyGoalMin > 0) {
                val completePoints = period.trend.filter {
                    it.recorded && !it.isToday &&
                        (it.dayQuality == null || it.dayQuality == DayQuality.EXACT || it.dayQuality == DayQuality.LEGACY)
                }
                if (completePoints.isNotEmpty()) {
                    val withinGoal = completePoints.count { it.minutes <= dailyGoalMin }
                    val overGoal = completePoints.size - withinGoal
                    appendLine(
                        "每日目标：${UsageCalculator.formatDuration(dailyGoalMin)}" +
                            "（完整日中达标 $withinGoal 天、超时 $overGoal 天）"
                    )
                } else {
                    appendLine("每日目标：${UsageCalculator.formatDuration(dailyGoalMin)}")
                }
            }

            val intensityParts = buildList {
                if (period.summary.averageUnlocks > 0) {
                    add("日均解锁 ${period.summary.averageUnlocks} 次")
                }
                if (period.summary.longestSessionMin > 0) {
                    add("最长连续亮屏 ${UsageCalculator.formatDuration(period.summary.longestSessionMin)}")
                }
            }
            if (intensityParts.isNotEmpty()) {
                appendLine("使用节奏：${intensityParts.joinToString("，")}")
            }

            period.extremes.longestDate?.let { longestDate ->
                appendLine(
                    "最长的一天：${longestDate.format(MONTH_DAY)}（${PeriodSummaryCalculator.weekdayLabel(longestDate)}）" +
                        "，${UsageCalculator.formatDuration(period.extremes.longestMinutes)}"
                )
            }
            period.extremes.shortestDate?.let { shortestDate ->
                appendLine(
                    "最短的一天：${shortestDate.format(MONTH_DAY)}（${PeriodSummaryCalculator.weekdayLabel(shortestDate)}）" +
                        "，${UsageCalculator.formatDuration(period.extremes.shortestMinutes)}"
                )
            }

            appendTrendContext(this, period)

            val periodSum = period.periods.sum()
            if (periodSum > 0) {
                val bucketsText = PERIOD_LABELS.indices.joinToString("，") { index ->
                    val minutes = period.periods.getOrElse(index) { 0 }
                    val pct = minutes * 100 / periodSum
                    "${PERIOD_LABELS[index]} ${UsageCalculator.formatDuration(minutes)}（$pct%）"
                }
                appendLine("日均时段分布：$bucketsText（夜间 22:00–06:00 占比 ${period.nightPercent}%）")
            }

            if (topApps.isNotEmpty()) {
                val categoryTotals = LinkedHashMap<String, Int>()
                topApps.forEach { app ->
                    categoryTotals[app.categoryLabel] = (categoryTotals[app.categoryLabel] ?: 0) + app.minutes
                }
                val denom = period.appTotalMinutes.takeIf { it > 0 } ?: topApps.sumOf { it.minutes }
                if (denom > 0 && categoryTotals.isNotEmpty()) {
                    val catText = categoryTotals.entries
                        .sortedByDescending { it.value }
                        .joinToString("，") { (cat, mins) ->
                            "$cat ${UsageCalculator.formatDuration(mins)}（${mins * 100 / denom}%）"
                        }
                    appendLine("Top 应用分类构成：$catText")
                }

                val appsText = topApps.mapIndexed { index, app ->
                    val pct = if (period.appTotalMinutes <= 0) 0 else app.minutes * 100 / period.appTotalMinutes
                    val label = if (includeAppNames) app.name else "应用 #${index + 1}"
                    val launchPart = if (app.launches > 0) "，打开 ${app.launches} 次" else ""
                    "$label（${app.categoryLabel}）${UsageCalculator.formatDuration(app.minutes)}（占应用时长 $pct%$launchPart）"
                }.joinToString("；")
                appendLine("应用 Top${topApps.size}：$appsText")
            }

            if (!period.insufficient && period.insights.isNotEmpty()) {
                appendLine("本地统计事实摘要：")
                period.insights.forEach { rawLine ->
                    val line = if (includeAppNames) {
                        rawLine
                    } else {
                        maskAppNames(rawLine, period.topApps.map { it.name })
                    }
                    appendLine("- $line")
                }
            } else {
                appendLine("说明：本周期完整记录天数较少，建议先参考整体分布，暂不作长期趋势定论。")
            }

            if (cleanCustom.isNotEmpty()) {
                appendLine("用户补充关注：$cleanCustom")
            }
        }.trim()

        val clipboardText = buildString {
            appendLine("请帮我分析以下屏幕使用时间聚合报告（视角：${style.label}），用简洁 Markdown 给出客观观察和 2–3 条可落地的调整建议（请勿虚构数据，不做医疗诊断）：")
            appendLine()
            append(userPrompt)
        }.trim()

        return AiPromptPayload(
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            clipboardText = clipboardText
        )
    }

    private fun buildSystemPrompt(style: AiAnalysisStyle, customInstruction: String): String = buildString {
        append("你是用户的个人屏幕使用时间分析助手。请严格基于用户提供的聚合统计数据，用中文给出客观、克制、具体且可落地的观察与建议。")
        append("当前分析视角「${style.label}」：${style.focusPrompt}")
        append("请使用简洁清晰的 Markdown 输出（如 `### 核心观察` + 2–3 条要点，`### 调整建议` + 2–3 条具体动作，关键数字加粗），总字数控制在 220–450 字。")
        append("严禁编造未提供的数据，不要进行医疗、心理诊断或情绪批判，也不要输出 `<think>` 等思考过程标签。")
        if (customInstruction.isNotEmpty()) {
            append("用户额外偏好（在不违背事实与隐私边界前提下兼顾）：$customInstruction")
        }
    }

    private fun appendTrendContext(sb: StringBuilder, period: PeriodSummary) {
        when (period.type) {
            PeriodType.WEEK -> {
                val recorded = period.trend.filter { it.recorded }
                if (recorded.isNotEmpty()) {
                    val dailyText = recorded.joinToString("；") { pt ->
                        val tag = if (pt.isToday) "今日进行中" else PeriodSummaryCalculator.weekdayLabel(pt.date)
                        "${pt.date.format(SHORT_DAY)}($tag) ${UsageCalculator.formatDuration(pt.minutes)}"
                    }
                    sb.appendLine("本周逐日分布：$dailyText")
                }
            }
            PeriodType.MONTH -> {
                val complete = period.trend.filter {
                    it.recorded && !it.isToday &&
                        (it.dayQuality == null || it.dayQuality == DayQuality.EXACT || it.dayQuality == DayQuality.LEGACY)
                }
                if (complete.size >= 2) {
                    val (weekend, weekday) = complete.partition {
                        it.date.dayOfWeek == DayOfWeek.SATURDAY || it.date.dayOfWeek == DayOfWeek.SUNDAY
                    }
                    val parts = buildList {
                        if (weekday.isNotEmpty()) {
                            val avg = weekday.sumOf { it.minutes } / weekday.size
                            add("工作日日均 ${UsageCalculator.formatDuration(avg)}（${weekday.size} 天）")
                        }
                        if (weekend.isNotEmpty()) {
                            val avg = weekend.sumOf { it.minutes } / weekend.size
                            add("周末日均 ${UsageCalculator.formatDuration(avg)}（${weekend.size} 天）")
                        }
                    }
                    if (parts.isNotEmpty()) {
                        sb.appendLine("作息对比：${parts.joinToString(" vs ")}")
                    }
                }
            }
            PeriodType.YEAR -> {
                if (period.monthTrend.isNotEmpty()) {
                    val monthsText = period.monthTrend.joinToString("；") { m ->
                        val suffix = if (m.finished) "" else "未完"
                        "${m.month}月${suffix}日均 ${UsageCalculator.formatDuration(m.averageMinutes)}"
                    }
                    sb.appendLine("月度日均变化：$monthsText")
                }
            }
        }
    }

    private fun maskAppNames(line: String, appNames: List<String>): String {
        var result = line
        appNames
            .mapIndexed { index, name -> index to name }
            .filter { it.second.isNotEmpty() }
            .sortedByDescending { it.second.length }
            .forEach { (index, name) ->
                result = result.replace(name, "应用 #${index + 1}")
            }
        return result
    }
}
