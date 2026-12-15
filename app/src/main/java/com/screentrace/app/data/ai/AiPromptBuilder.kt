package com.screentrace.app.data.ai

import com.screentrace.app.contract.PeriodSummary
import com.screentrace.app.contract.PeriodSummaryCalculator
import com.screentrace.app.contract.UsageCalculator
import java.time.format.DateTimeFormatter

data class AiPromptPayload(
    val systemPrompt: String,
    val userPrompt: String,
    val clipboardText: String
)

/**
 * 批 14b（§5.11 / §7-28）：从聚合的 [PeriodSummary] 生成匿名或带应用展示名的 AI 提示词。
 *
 * 隐私红线（纯函数，JVM 直接单测）：
 * - 绝不读取或输出包名（`app.pkg`）；
 * - 绝不包含逐条事件时间戳（`occurredAtMs`、`lastUpdatedAtMs` 等）或 dump 原文；
 * - [includeAppNames] 为 false（默认）时，Top 应用与本地结论中的应用名统一脱敏为 `应用 #1`、`应用 #2` 等。
 */
object AiPromptBuilder {

    private val MONTH_DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("M月d日")
    private val PERIOD_LABELS = listOf("06–12", "12–18", "18–22", "22–06")

    private const val SYSTEM_PROMPT =
        "你是用户的个人屏幕使用时间分析助手。请严格基于用户提供的聚合统计数据，用中文给出 3–5 条客观、克制、有建设性的作息观察与轻量化使用建议。" +
            "不要编造未提供的数据，不要进行医疗、心理诊断或情绪批判，也不要输出思考过程标签，直接给出简洁清晰的正文。"

    fun buildPrompt(
        period: PeriodSummary,
        includeAppNames: Boolean = false
    ): AiPromptPayload {
        val topApps = period.topApps.take(5)
        val userPrompt = buildString {
            val statusSuffix = if (period.range.unfinished) "（未结束）" else ""
            appendLine("周期：${period.title}$statusSuffix · ${period.subtitle}")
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
                val appsText = topApps.mapIndexed { index, app ->
                    val pct = if (period.appTotalMinutes <= 0) 0 else app.minutes * 100 / period.appTotalMinutes
                    val label = if (includeAppNames) app.name else "应用 #${index + 1}"
                    "$label ${UsageCalculator.formatDuration(app.minutes)}（占应用时长 $pct%）"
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
        }.trim()

        val clipboardText = buildString {
            appendLine("请帮我分析以下屏幕使用时间聚合报告，并给出 3–5 条客观的作息观察和可落地的使用调整建议（请勿虚构数据，不做医疗诊断）：")
            appendLine()
            append(userPrompt)
        }.trim()

        return AiPromptPayload(
            systemPrompt = SYSTEM_PROMPT,
            userPrompt = userPrompt,
            clipboardText = clipboardText
        )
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
