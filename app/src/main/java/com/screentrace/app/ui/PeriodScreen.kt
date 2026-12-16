package com.screentrace.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.screentrace.app.contract.AppUsage
import com.screentrace.app.contract.DailyPoint
import com.screentrace.app.contract.PeriodSummary
import com.screentrace.app.contract.PeriodSummaryCalculator
import com.screentrace.app.contract.PeriodType
import com.screentrace.app.contract.UsageCalculator
import com.screentrace.app.data.ai.AiAnalysisStyle
import com.screentrace.app.data.ai.AiPromptBuilder
import com.screentrace.app.theme.FreshType
import com.screentrace.app.theme.LocalFreshPalette
import com.screentrace.app.uikit.FreshCard
import com.screentrace.app.uikit.SimpleMarkdownText
import com.screentrace.app.theme.ScreenTimeTheme
import com.screentrace.app.uikit.AppIcon
import com.screentrace.app.uikit.CapsuleBarChart
import com.screentrace.app.uikit.CompareLine
import com.screentrace.app.uikit.EmptyState
import com.screentrace.app.uikit.ErrorRetry
import com.screentrace.app.uikit.LoadingSkeleton
import com.screentrace.app.uikit.MetricCardPair
import com.screentrace.app.uikit.MetricValue
import com.screentrace.app.uikit.MetricValueText
import com.screentrace.app.uikit.MonthlyBarChart
import com.screentrace.app.uikit.Segment
import com.screentrace.app.uikit.SegmentedBar
import com.screentrace.app.uikit.SegmentedControl
import kotlinx.coroutines.delay
import java.time.LocalDate

/**
 * §5.11 / §7-27 周期总结页（二级页，容器变换转场由 AppNav 统一处理）。
 *
 * 顺序固定（一页读完，不堆卡片）：
 * ① 周/月/年切换 → ② hero（总时长 + 日均 + 对比 + 「未结束」标识）→ ③ 趋势图
 * （周 7 根 / 月 28–31 根 / 年 12 根月柱）→ ④ 最长/最短双卡 → ⑤ Top5 应用
 * → ⑥ 时段占比 → ⑦ 规则生成的结论 → ⑧ 覆盖说明 + 复制文本。
 *
 * 页面**不自己算数字**：所有值都来自 [PeriodSummary]（单一来源），导出文本也由
 * `PeriodSummaryCalculator.toPlainText` 生成，保证「页内数字 = 导出数字」（§7-27）。
 */
@Composable
fun PeriodScreen(
    state: LoadState<PeriodSummary>,
    onTypeChange: (PeriodType) -> Unit,
    onOpenAllApps: (PeriodSummary) -> Unit,
    onRetry: () -> Unit,
    /** 切周期 / 切页时清掉柱图浮层（Pager 常驻，组合不销毁）。 */
    resetKey: Any? = null,
    /** 批 14b / AI 2.0（§5.11）：AI 分析（模式 A 常驻 + 模式 B 仅开启后显示）。 */
    aiEnabled: Boolean = false,
    aiIncludeAppNames: Boolean = false,
    aiConfigured: Boolean = false,
    aiStyle: AiAnalysisStyle = AiAnalysisStyle.BALANCED,
    onAiStyleChange: (AiAnalysisStyle) -> Unit = {},
    dailyGoalMin: Int? = null,
    aiCustomInstruction: String = "",
    aiState: AiPeriodSummaryState? = null,
    aiPendingPreview: AiPendingPreview? = null,
    onRequestAiPreview: (PeriodSummary) -> Unit = {},
    onConfirmAiSummarize: () -> Unit = {},
    onDismissAiPreview: () -> Unit = {},
    onCancelAiSummarize: () -> Unit = {},
    onOpenAiSettings: () -> Unit = {}
) {
    when {
        // 批 14c：去掉整页 Crossfade（重建整棵内容树会导致切周/月/年卡顿闪一帧），原地平滑刷新
        state.data != null -> Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            PeriodContent(
                period = state.data,
                onTypeChange = onTypeChange,
                onOpenAllApps = onOpenAllApps,
                resetKey = resetKey,
                aiEnabled = aiEnabled,
                aiIncludeAppNames = aiIncludeAppNames,
                aiConfigured = aiConfigured,
                aiStyle = aiStyle,
                onAiStyleChange = onAiStyleChange,
                dailyGoalMin = dailyGoalMin,
                aiCustomInstruction = aiCustomInstruction,
                aiState = aiState,
                onRequestAiPreview = onRequestAiPreview,
                onCancelAiSummarize = onCancelAiSummarize,
                onOpenAiSettings = onOpenAiSettings
            )
        }
        state.loading -> LoadingSkeleton()
        state.error != null -> ErrorRetry(message = state.error, onRetry = onRetry)
        else -> EmptyState(
            title = "暂无周期数据",
            description = "完成首次拉取后，这里会按周/月/年汇总使用情况"
        )
    }

    aiPendingPreview?.let { pending ->
        AiPayloadPreviewDialog(
            preview = pending,
            onConfirm = onConfirmAiSummarize,
            onDismiss = onDismissAiPreview
        )
    }
}

@Composable
private fun PeriodContent(
    period: PeriodSummary,
    onTypeChange: (PeriodType) -> Unit,
    onOpenAllApps: (PeriodSummary) -> Unit,
    resetKey: Any? = null,
    aiEnabled: Boolean = false,
    aiIncludeAppNames: Boolean = false,
    aiConfigured: Boolean = false,
    aiStyle: AiAnalysisStyle = AiAnalysisStyle.BALANCED,
    onAiStyleChange: (AiAnalysisStyle) -> Unit = {},
    dailyGoalMin: Int? = null,
    aiCustomInstruction: String = "",
    aiState: AiPeriodSummaryState? = null,
    onRequestAiPreview: (PeriodSummary) -> Unit = {},
    onCancelAiSummarize: () -> Unit = {},
    onOpenAiSettings: () -> Unit = {}
) {
    val palette = LocalFreshPalette.current

    // ① 周期切换。选中态读 **period.type**（数据自带的类型）而不是入参 `type`：
    // 切周期时数据有一小段时间还是旧的，若选中态先跳过去、图表还是旧数据，
    // 就会出现「选中年、画的却是月柱」的半帧错位。等新数据落地两者自然一致。
    val view = androidx.compose.ui.platform.LocalView.current
    SegmentedControl(
        items = listOf("周", "月", "年"),
        selectedIndex = period.type.ordinal,
        onSelect = { index ->
            com.screentrace.app.uikit.performTickHaptic(view)
            onTypeChange(PeriodType.entries[index])
        }
    )

    // ② hero：总时长 + 日均 + 对比 + 未结束标识
    FreshCard(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = period.title,
                style = FreshType.sectionTitle,
                color = palette.onSurface,
                modifier = Modifier.weight(1f)
            )
            if (period.range.unfinished) {
                Text(
                    text = "未结束",
                    style = FreshType.label,
                    color = palette.onSecondaryContainer,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(palette.secondaryContainer)
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        }
        Text(
            text = period.subtitle,
            style = FreshType.label,
            color = palette.onSurfaceMuted
        )
        Text(
            text = "完整日日均",
            style = FreshType.label,
            color = palette.onSurfaceVariant
        )
        MetricValueText(
            value = period.summary.averageScreenUnlockMin?.let { MetricValue.Duration(it) }
                ?: MetricValue.Number("—"),
            numberColor = palette.onSurface,
            unitColor = palette.onSurfaceMuted
        )
        val periodNote = buildList {
            if (period.summary.inProgressDays > 0 && period.summary.lastUpdatedAtMs != null) {
                val hhmm = java.time.Instant.ofEpochMilli(period.summary.lastUpdatedAtMs)
                    .atZone(java.time.ZoneId.systemDefault())
                    .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
                add("使用时长（截止今天 $hhmm）")
            }
            if (period.summary.legacyCompleteDays > 0) {
                add("含 ${period.summary.legacyCompleteDays} 天历史未标注数据")
            }
            if (period.summary.incompleteDays > 0) {
                add("${period.summary.incompleteDays} 天数据不完整未计入")
            }
        }
        if (periodNote.isNotEmpty()) {
            Text(
                text = periodNote.joinToString(" · "),
                style = FreshType.label,
                color = palette.onSurfaceVariant
            )
        }
        CompareLine(text = period.compare.text, up = period.compare.increase)
    }

    // ③ 趋势：年视图是 12 根「月日均」柱，周/月复用统一量程的日柱图
    FreshCard(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = if (period.type == PeriodType.YEAR) "每月日均" else "每日使用",
            style = FreshType.sectionTitle,
            color = palette.onSurface
        )
        if (period.type == PeriodType.YEAR) {
            MonthlyBarChart(months = period.monthTrend, resetKey = resetKey)
        } else {
            CapsuleBarChart(points = period.trend, resetKey = resetKey, showDayApps = false)
        }
    }

    // ④ 最长 / 最短的一天
    MetricCardPair(
        leftLabel = "最长的一天",
        leftValue = MetricValue.Duration(period.extremes.longestMinutes),
        leftNote = period.extremes.longestDate?.let {
            "${it.monthValue}月${it.dayOfMonth}日 · ${PeriodSummaryCalculator.weekdayLabel(it)}"
        },
        rightLabel = "最短的一天",
        rightValue = MetricValue.Duration(period.extremes.shortestMinutes),
        rightNote = period.extremes.shortestDate?.let {
            "${it.monthValue}月${it.dayOfMonth}日 · ${PeriodSummaryCalculator.weekdayLabel(it)}"
        }
    )

    // ⑤ 应用 Top5（点击「查看全部」带周期口径进排行，§7-26）
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(palette.surface)
            .padding(vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "应用 Top${period.topApps.size.coerceAtLeast(1)}",
                style = FreshType.sectionTitle,
                color = palette.onSurface,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "查看全部",
                style = FreshType.button,
                color = palette.primary,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable { onOpenAllApps(period) }
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            )
        }
        if (period.topApps.isEmpty()) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                EmptyState(title = "本周期暂无应用数据")
            }
        } else {
            val maxMinutes = period.topApps.maxOf { it.minutes }.coerceAtLeast(1)
            period.topApps.forEach { app ->
                PeriodAppRow(
                    app = app,
                    maxMinutes = maxMinutes,
                    percent = if (period.appTotalMinutes <= 0) {
                        0
                    } else {
                        app.minutes * 100 / period.appTotalMinutes
                    }
                )
            }
        }
    }

    // ⑥ 时段占比
    FreshCard(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(text = "时段分布 · 日均", style = FreshType.sectionTitle, color = palette.onSurface)
        val labels = listOf("06–12", "12–18", "18–22", "22–06")
        val colors = listOf(palette.chart1, palette.chart2, palette.chart3, palette.chart4)
        val segments = period.periods.mapIndexed { index, minutes ->
            Segment(
                weight = minutes.toFloat(),
                color = colors[index],
                label = "${labels[index]} · ${UsageCalculator.formatDuration(minutes)}"
            )
        }
        if (segments.all { it.weight <= 0f }) {
            EmptyState(title = "暂无时段数据")
        } else {
            SegmentedBar(segments = segments)
        }
    }

    // ⑦ 结论：规则生成的事实陈述；数据不足时明确说「不出结论」，不给假洞察
    FreshCard(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text = "结论", style = FreshType.sectionTitle, color = palette.onSurface)
        if (period.insufficient) {
            Text(
                text = "${periodInsufficientCopy(period.summary.completeDays)}继续使用几天后这里会自动出现小结。",
                style = FreshType.body,
                color = palette.onSurfaceVariant
            )
        } else {
            period.insights.forEach { line ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(text = "·", style = FreshType.body, color = palette.primary)
                    Text(text = line, style = FreshType.body, color = palette.onSurfaceVariant)
                }
            }
        }
    }

    // ⑧ 覆盖说明 + 复制文本（导出与页内同源）
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(palette.surfaceVariant)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(text = "数据覆盖", style = FreshType.sectionTitle, color = palette.onSurface)
        Text(
            text = "有记录 ${period.summary.recordedDays} 天 / 共 ${period.summary.totalDays} 天" +
                if (period.gapDays > 0) {
                    "（${period.gapDays} 天无数据，未计入日均）"
                } else {
                    ""
                },
            style = FreshType.body,
            color = palette.onSurfaceVariant
        )
        CopySummaryButton(period = period)
        CopyAiPromptButton(
            period = period,
            includeAppNames = aiIncludeAppNames,
            style = aiStyle,
            dailyGoalMin = dailyGoalMin,
            customInstruction = aiCustomInstruction
        )
    }

    if (aiEnabled) {
        AiSummaryCard(
            configured = aiConfigured,
            style = aiStyle,
            onStyleChange = onAiStyleChange,
            aiState = aiState,
            onRequestPreview = { onRequestAiPreview(period) },
            onCancel = onCancelAiSummarize,
            onOpenSettings = onOpenAiSettings
        )
    }
}

/** 行内进度条与图标复用排行页同款规格（42dp → 34dp，Top5 更紧凑）。 */
@Composable
private fun PeriodAppRow(app: AppUsage, maxMinutes: Int, percent: Int) {
    val palette = LocalFreshPalette.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        AppIcon(pkg = app.pkg, name = app.name, size = 34.dp)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = app.name,
                style = FreshType.body,
                color = palette.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(7.dp)
                    .clip(RoundedCornerShape(50.dp))
                    .background(palette.track)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(app.minutes.toFloat() / maxMinutes)
                        .height(7.dp)
                        .clip(RoundedCornerShape(50.dp))
                        .background(palette.chart1)
                )
            }
        }
        Text(
            text = "${UsageCalculator.formatDuration(app.minutes)} · $percent%",
            style = FreshType.label,
            color = palette.onSurfaceVariant,
            textAlign = TextAlign.End
        )
    }
}

/** 「复制总结」：写剪贴板后 2 秒内把按钮文案改成「已复制」，不弹 Toast（§5.5）。 */
@Composable
private fun CopySummaryButton(period: PeriodSummary) {
    val palette = LocalFreshPalette.current
    val context = LocalContext.current
    var copied by remember(period) { mutableStateOf(false) }
    if (copied) {
        LaunchedEffect(period) {
            delay(2_000)
            copied = false
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(CircleShape)
            .background(if (copied) palette.secondaryContainer else palette.surface)
            .clickable {
                val text = PeriodSummaryCalculator.toPlainText(period)
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.setPrimaryClip(ClipData.newPlainText("屏迹 · ${period.title}总结", text))
                copied = true
            }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Text(
            text = if (copied) "已复制到剪贴板" else "复制总结文本",
            style = FreshType.button,
            color = if (copied) palette.onSecondaryContainer else palette.primary
        )
    }
}

/** 批 14b / AI 2.0（模式 A）：纯离线复制脱敏后的 AI 分析提示词，零网络成本，2 秒内联确认。 */
@Composable
private fun CopyAiPromptButton(
    period: PeriodSummary,
    includeAppNames: Boolean,
    style: AiAnalysisStyle,
    dailyGoalMin: Int?,
    customInstruction: String
) {
    val palette = LocalFreshPalette.current
    val context = LocalContext.current
    var copied by remember(period, includeAppNames, style, dailyGoalMin, customInstruction) { mutableStateOf(false) }
    if (copied) {
        LaunchedEffect(period, includeAppNames, style, dailyGoalMin, customInstruction) {
            delay(2_000)
            copied = false
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(CircleShape)
            .background(if (copied) palette.secondaryContainer else palette.surface)
            .clickable {
                val prompt = AiPromptBuilder.buildPrompt(
                    period = period,
                    includeAppNames = includeAppNames,
                    style = style,
                    dailyGoalMin = dailyGoalMin,
                    customInstruction = customInstruction
                )
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.setPrimaryClip(
                    ClipData.newPlainText("屏迹 · ${period.title} AI 提示词", prompt.clipboardText)
                )
                copied = true
            }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Text(
            text = if (copied) "已复制 AI 提示词" else "复制 AI 提示词",
            style = FreshType.button,
            color = if (copied) palette.onSecondaryContainer else palette.primary
        )
    }
}

/** 批 14b / AI 2.0（模式 B）：流式 Markdown + 视角切换 + 可折叠思考过程 + 本地缓存。 */
@Composable
private fun AiSummaryCard(
    configured: Boolean,
    style: AiAnalysisStyle,
    onStyleChange: (AiAnalysisStyle) -> Unit,
    aiState: AiPeriodSummaryState?,
    onRequestPreview: () -> Unit,
    onCancel: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val palette = LocalFreshPalette.current
    val context = LocalContext.current
    var showReasoning by remember(aiState?.generatedAtMs) { mutableStateOf(false) }
    var copiedBody by remember(aiState?.content) { mutableStateOf(false) }
    if (copiedBody) {
        LaunchedEffect(aiState?.content) {
            delay(2_000)
            copiedBody = false
        }
    }

    FreshCard(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(text = "AI 点评", style = FreshType.sectionTitle, color = palette.onSurface)
            when {
                aiState?.loading == true -> Text(
                    text = "停止",
                    style = FreshType.label.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.error,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(palette.surfaceVariant)
                        .clickable { onCancel() }
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                )
                !aiState?.content.isNullOrBlank() -> Text(
                    text = aiState?.model?.takeIf { it.isNotBlank() } ?: "AI 仅供参考",
                    style = FreshType.label,
                    color = palette.onSecondaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(palette.secondaryContainer)
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        }

        if (!configured) {
            Text(
                text = "配置模型与 API Key 后，即可生成周期复盘。",
                style = FreshType.body,
                color = palette.onSurfaceVariant
            )
            com.screentrace.app.uikit.SecondaryButton(
                text = "前往配置",
                onClick = onOpenSettings,
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            // 分析视角胶囊条
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AiAnalysisStyle.entries.forEach { candidate ->
                    val selected = candidate == style
                    Text(
                        text = candidate.label,
                        style = FreshType.label.copy(
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                        ),
                        color = if (selected) palette.onSecondaryContainer else palette.onSurfaceVariant,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(
                                if (selected) palette.secondaryContainer else palette.surfaceVariant
                            )
                            .clickable(enabled = aiState?.loading != true) { onStyleChange(candidate) }
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }

            if (aiState?.loading == true && aiState.content.isNullOrBlank()) {
                Text(
                    text = if (aiState.thinking) "正在思考…" else "正在连接模型…",
                    style = FreshType.body,
                    color = palette.onSurfaceVariant
                )
            }

            aiState?.content?.takeIf { it.isNotBlank() }?.let { content ->
                SimpleMarkdownText(markdown = content)
            }

            aiState?.reasoning?.takeIf { it.isNotBlank() }?.let { reasoningText ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.surfaceVariant.copy(alpha = 0.55f))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showReasoning = !showReasoning },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (showReasoning) "收起思考过程 ▴" else "查看思考过程 ▾",
                            style = FreshType.label.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.onSurfaceVariant
                        )
                    }
                    if (showReasoning) {
                        Text(
                            text = reasoningText,
                            style = FreshType.label,
                            color = palette.onSurfaceVariant
                        )
                    }
                }
            }

            aiState?.error?.let { err ->
                Text(
                    text = err,
                    style = FreshType.label,
                    color = palette.error
                )
            }

            if (!aiState?.content.isNullOrBlank() && aiState?.loading != true) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val styleBadge = AiAnalysisStyle.fromId(aiState?.styleId).label
                    Text(
                        text = styleBadge,
                        style = FreshType.label,
                        color = palette.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = if (copiedBody) "已复制" else "复制结果",
                            style = FreshType.label.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.primary,
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    clipboard?.setPrimaryClip(
                                        ClipData.newPlainText("屏迹 AI 点评", aiState?.content.orEmpty())
                                    )
                                    copiedBody = true
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                        Text(
                            text = "重生成",
                            style = FreshType.label.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.primary,
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable { onRequestPreview() }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            } else if (aiState?.loading != true) {
                com.screentrace.app.uikit.SecondaryButton(
                    text = "生成 AI 点评",
                    onClick = onRequestPreview,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

/** 批 14b / AI 2.0（§7-28）：发送前强制展示完整脱敏 payload，用户确认后才发起一次请求。 */
@Composable
private fun AiPayloadPreviewDialog(
    preview: AiPendingPreview,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val palette = LocalFreshPalette.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.panelSurface,
        title = { Text("发送前数据预览", style = FreshType.sectionTitle, color = palette.onSurface) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "以下为即将发送的全部聚合统计（含分类构成，不含包名与事件明细）。",
                    style = FreshType.label,
                    color = palette.onSurfaceVariant
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 280.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.surfaceVariant.copy(alpha = 0.55f))
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp)
                ) {
                    Text(
                        text = preview.payload.userPrompt,
                        style = FreshType.label,
                        color = palette.onSurface
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("确认发送", color = palette.primary)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = palette.onSurfaceVariant)
            }
        }
    )
}

/** D-07 Review 修复（P2）：周期总结不足文案与 `completeDays` 严格对齐（纯函数便于 JVM 单测）。 */
internal fun periodInsufficientCopy(completeDays: Int): String =
    "本周期只有 $completeDays 个完整日，数据不足以得出结论。"

/** 空态的小内边距容器（避免把 EmptyState 直接塞进 Row 约束里）。 */
@Composable
private fun Box_Padding(content: @Composable () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)) { content() }
}

@Preview(widthDp = 360, showBackground = true)
@Composable
private fun PeriodScreenPreview() {
    ScreenTimeTheme {
        val today = LocalDate.of(2026, 11, 12)
        val trend = (0 until 4).map { i ->
            DailyPoint(today.minusDays(3 - i.toLong()), 120 + i * 60, recorded = true)
        }
        val apps = (1..5).map {
            AppUsage(today, "com.example.$it", "应用$it", 200 - it * 20, 3, com.screentrace.app.contract.AppCategory.OTHER)
        }
        val period = PeriodSummaryCalculator.build(
            type = PeriodType.WEEK,
            today = today,
            trend = trend,
            previousSummary = null,
            apps = apps,
            hours = emptyList()
        )
        PeriodScreen(
            state = LoadState(data = period),
            onTypeChange = {},
            onOpenAllApps = {},
            onRetry = {}
        )
    }
}
