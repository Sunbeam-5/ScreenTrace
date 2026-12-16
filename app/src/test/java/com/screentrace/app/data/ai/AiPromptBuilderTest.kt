package com.screentrace.app.data.ai

import com.screentrace.app.contract.AppCategory
import com.screentrace.app.contract.AppUsage
import com.screentrace.app.contract.DailyPoint
import com.screentrace.app.contract.DayQuality
import com.screentrace.app.contract.HourBucket
import com.screentrace.app.contract.PeriodSummaryCalculator
import com.screentrace.app.contract.PeriodType
import java.time.LocalDate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 批 14b（§7-28）：验证 [AiPromptBuilder] 只发送聚合统计，绝不泄露包名或逐条事件时间戳，
 * 且默认关闭应用名称时严格脱敏为 `应用 #N`。
 */
class AiPromptBuilderTest {

    private fun samplePeriod() = PeriodSummaryCalculator.build(
        type = PeriodType.WEEK,
        today = LocalDate.of(2026, 12, 16),
        trend = listOf(
            DailyPoint(LocalDate.of(2026, 12, 14), 180, recorded = true, dayQuality = DayQuality.EXACT),
            DailyPoint(LocalDate.of(2026, 12, 15), 240, recorded = true, dayQuality = DayQuality.EXACT),
            DailyPoint(LocalDate.of(2026, 12, 16), 95, recorded = true, dayQuality = DayQuality.PARTIAL, isToday = true)
        ),
        previousSummary = null,
        apps = listOf(
            AppUsage(LocalDate.of(2026, 12, 15), "com.tencent.mm", "微信", 180, 22, AppCategory.SOCIAL),
            AppUsage(LocalDate.of(2026, 12, 15), "tv.danmaku.bili", "哔哩哔哩", 120, 8, AppCategory.VIDEO),
            AppUsage(LocalDate.of(2026, 12, 15), "com.openai.chatgpt", "ChatGPT", 60, 5, AppCategory.AI)
        ),
        hours = listOf(
            HourBucket(9, 120),
            HourBucket(15, 160),
            HourBucket(20, 140),
            HourBucket(23, 95)
        ),
        lastUpdatedAtMs = 1_797_400_123_456L,
        hourEligibleDays = 2
    )

    @Test
    fun `default includeAppNames false masks app names and omits package names and timestamps`() {
        val period = samplePeriod()
        val payload = AiPromptBuilder.buildPrompt(period, includeAppNames = false)
        val combined = "${payload.systemPrompt}\n${payload.userPrompt}\n${payload.clipboardText}"

        // 匿名编号替代真实应用名（包括本地结论里的 Top1 应用名）
        assertTrue(payload.userPrompt.contains("应用 #1"))
        assertTrue(payload.userPrompt.contains("应用 #2"))
        assertFalse(combined.contains("微信"))
        assertFalse(combined.contains("哔哩哔哩"))
        assertFalse(combined.contains("ChatGPT"))

        // 绝不包含任何包名
        assertFalse(combined.contains("com.tencent.mm"))
        assertFalse(combined.contains("tv.danmaku.bili"))
        assertFalse(combined.contains("com.openai.chatgpt"))

        // 绝不包含 13 位毫秒级事件/更新时间戳
        assertFalse(combined.contains("1797400123456"))
        assertFalse(Regex("""\b\d{13}\b""").containsMatchIn(combined))

        // 离线模式 A 剪贴板文案与聚合正文一致
        assertTrue(payload.clipboardText.contains(payload.userPrompt))
    }

    @Test
    fun `includeAppNames true preserves display names while still omitting package names and timestamps`() {
        val period = samplePeriod()
        val payload = AiPromptBuilder.buildPrompt(period, includeAppNames = true)
        val combined = "${payload.systemPrompt}\n${payload.userPrompt}\n${payload.clipboardText}"

        assertTrue(payload.userPrompt.contains("微信"))
        assertTrue(payload.userPrompt.contains("哔哩哔哩"))
        assertTrue(payload.userPrompt.contains("ChatGPT"))
        assertFalse(payload.userPrompt.contains("应用 #1"))

        // 即使开启展示名，包名与毫秒时间戳仍严格禁止出现
        assertFalse(combined.contains("com.tencent.mm"))
        assertFalse(combined.contains("tv.danmaku.bili"))
        assertFalse(combined.contains("com.openai.chatgpt"))
        assertFalse(combined.contains("1797400123456"))
        assertFalse(Regex("""\b\d{13}\b""").containsMatchIn(combined))
    }

    @Test
    fun `gapDays coverage line is parenthesized and masks longer overlapping app names first`() {
        val base = PeriodSummaryCalculator.build(
            type = PeriodType.WEEK,
            today = LocalDate.of(2026, 12, 16),
            trend = listOf(
                DailyPoint(LocalDate.of(2026, 12, 14), 100, recorded = true, dayQuality = DayQuality.EXACT),
                DailyPoint(LocalDate.of(2026, 12, 16), 80, recorded = true, dayQuality = DayQuality.PARTIAL, isToday = true)
            ),
            previousSummary = null,
            apps = listOf(
                AppUsage(LocalDate.of(2026, 12, 14), "com.tencent.mm", "微信", 180, 10, AppCategory.SOCIAL),
                AppUsage(LocalDate.of(2026, 12, 14), "com.tencent.wework", "企业微信", 90, 5, AppCategory.TOOLS)
            ),
            hours = emptyList()
        )
        // gapDays = 1（12月15日无数据），同时验证洞察里同时出现「微信」和「企业微信」时的长名优先脱敏
        val period = base.copy(
            insights = base.insights + "协作主力为 企业微信，与 微信 共同使用"
        )
        val payload = AiPromptBuilder.buildPrompt(period, includeAppNames = false)

        val coverageLine = payload.userPrompt.lines().first { it.startsWith("数据覆盖：") }
        assertTrue("Expected gapDays clause in '$coverageLine'", coverageLine.contains("天无数据"))
        assertTrue("Expected closed parenthesis at end of '$coverageLine'", coverageLine.endsWith("）"))

        assertFalse(payload.userPrompt.contains("企业应用 #1"))
        assertFalse(payload.userPrompt.contains("微信"))
        assertTrue(payload.userPrompt.contains("应用 #2"))
    }

    @Test
    fun `includes structured category mix daily breakdown goal and style focus while staying privacy safe`() {
        val period = samplePeriod()
        val payload = AiPromptBuilder.buildPrompt(
            period = period,
            includeAppNames = false,
            style = AiAnalysisStyle.SLEEP,
            dailyGoalMin = 180,
            customInstruction = "重点观察睡前半小时"
        )

        assertTrue(payload.systemPrompt.contains("作息熬夜"))
        assertTrue(payload.systemPrompt.contains("重点观察睡前半小时"))
        assertTrue(payload.userPrompt.contains("Top 应用分类构成："))
        assertTrue(payload.userPrompt.contains("社交沟通"))
        assertTrue(payload.userPrompt.contains("每日目标：3小时"))
        assertTrue(payload.userPrompt.contains("本周逐日分布："))
        assertTrue(payload.userPrompt.contains("打开 22 次"))
        assertFalse(payload.userPrompt.contains("微信"))
        assertFalse(payload.userPrompt.contains("com.tencent.mm"))
    }
}
