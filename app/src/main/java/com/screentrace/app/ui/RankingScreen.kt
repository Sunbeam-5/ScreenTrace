package com.screentrace.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.screentrace.app.R
import com.screentrace.app.contract.AppCategory
import com.screentrace.app.contract.AppUsage
import com.screentrace.app.contract.DateSelection
import com.screentrace.app.contract.Summary
import com.screentrace.app.contract.UsageCalculator
import com.screentrace.app.theme.FreshType
import com.screentrace.app.theme.LocalFreshPalette
import com.screentrace.app.uikit.FreshCard
import com.screentrace.app.theme.ScreenTimeTheme
import com.screentrace.app.uikit.AppIcon
import com.screentrace.app.uikit.EmptyState
import com.screentrace.app.uikit.ErrorRetry
import com.screentrace.app.uikit.LoadingSkeleton
import com.screentrace.app.uikit.MetricValue
import com.screentrace.app.uikit.MetricValueText
import com.screentrace.app.uikit.SecondaryButton
import com.screentrace.app.uikit.Segment
import com.screentrace.app.uikit.SegmentedBar
import com.screentrace.app.uikit.rememberReduceMotion

/**
 * 排行页（§5.7，二级页）：① 摘要卡（单日/区间累计、应用数、分类构成 + 名称/百分比图例）
 * → ② 列表按 minutes 降序默认 top 20（42dp 首字母占位图标——真实图标批 6b 起由
 * PackageManager 提供、9dp 进度条）→ ③「显示全部 N 个应用」真实展开↔收起。
 * 应用详情为可选增强（§5.7），首版不做——列表行不带点击（§6 禁假按钮）。
 */
@Composable
fun RankingScreen(
    state: LoadState<RankingData>,
    onRetry: () -> Unit,
    onAppClick: ((pkg: String, name: String) -> Unit)? = null
) {
    // 「有数据就画数据」（批 6g，理由见 TodayScreen）：换区间重算不闪骨架
    when {
        state.data != null && state.data.apps.isNotEmpty() -> RankingContent(
            data = state.data,
            onAppClick = onAppClick
        )
        state.loading -> LoadingSkeleton()
        state.error != null -> ErrorRetry(message = state.error, onRetry = onRetry)
        else -> EmptyState(
            title = stringResource(R.string.ranking_empty_title),
            description = stringResource(R.string.ranking_empty_desc)
        )
    }
}

@Composable
private fun RankingContent(data: RankingData, onAppClick: ((String, String) -> Unit)? = null) {
    val palette = LocalFreshPalette.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    val apps = data.apps
    val shown = if (expanded) apps else apps.take(20)

    // ① 摘要卡
    // 评审 P0-1 连带项：降级通道没有 day_summary，summary.totalScreenUnlockMin 恒为 0。
    // 照读它就是在屏幕上画一个「当天 0 分钟」的假 0（§5.5 红线），
    // 所以这时换成真实可算的「应用使用合计」并换标题说明口径。
    val dayAggregatesAvailable = data.summary.hasAnyRecord
    FreshCard(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = when {
                !dayAggregatesAvailable -> stringResource(R.string.ranking_degraded_total)
                data.summary.selection is DateSelection.Day -> stringResource(R.string.ranking_day_total)
                else -> stringResource(R.string.ranking_range_total)
            },
            style = FreshType.label,
            color = palette.onSurfaceVariant
        )
        MetricValueText(
            value = MetricValue.Duration(
                if (dayAggregatesAvailable) data.summary.totalScreenUnlockMin else data.appsTotalMinutes
            ),
            numberColor = palette.onSurface,
            unitColor = palette.onSurfaceMuted,
            rolling = true
        )
        Text(
            text = stringResource(R.string.ranking_app_count, apps.size),
            style = FreshType.body,
            color = palette.onSurface
        )
        // 分类构成：名称 + 百分比图例（颜色非唯一区分，§5.4）；支持自定义分类名称聚合
        val byCategory = apps
            .groupBy { it.categoryLabel }
            .mapValues { (_, rows) -> rows.sumOf { it.minutes } }
            .toList()
            .sortedByDescending { it.second }
        val total = byCategory.sumOf { it.second }.coerceAtLeast(1)
        val segments = byCategory.mapIndexed { index, (categoryLabel, minutes) ->
            Segment(
                weight = minutes.toFloat(),
                color = palette.chartList()[index % 5],
                label = "${localizedCategoryLabel(categoryLabel)} ${minutes * 100 / total}%"
            )
        }
        SegmentedBar(segments = segments)
    }

    // ② 列表（切换日期区间时平滑交叉淡变，减少动画时直切）
    val reduceMotion = rememberReduceMotion()
    AnimatedContent(
        targetState = data.summary.selection to shown,
        contentKey = { it.first },
        transitionSpec = {
            val durIn = if (reduceMotion) 0 else 200
            val durOut = if (reduceMotion) 0 else 120
            fadeIn(tween(durIn)) togetherWith fadeOut(tween(durOut))
        },
        label = "rankingListTransition"
    ) { (_, listApps) ->
        val listMax = listApps.maxOfOrNull { it.minutes }?.coerceAtLeast(1) ?: 1
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(palette.surface)
                .padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            listApps.forEach { app ->
                AppRow(app = app, maxMinutes = listMax, onAppClick = onAppClick)
            }
        }
    }

    // ③ 显示全部 / 收起（真实展开）
    if (apps.size > 20) {
        SecondaryButton(
            text = if (expanded) stringResource(R.string.ranking_collapse) else stringResource(R.string.ranking_show_all, apps.size),
            onClick = { expanded = !expanded },
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun AppRow(
    app: AppUsage,
    maxMinutes: Int,
    onAppClick: ((String, String) -> Unit)? = null
) {
    val palette = LocalFreshPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (onAppClick != null) {
                    Modifier.clickable { onAppClick(app.pkg, app.name) }
                } else {
                    Modifier
                }
            )
            .padding(horizontal = 20.dp, vertical = 10.dp), // 行高 ≥48dp（含 42dp 图标）
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        AppIcon(pkg = app.pkg, name = app.name, size = 42.dp)
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = app.name,
                style = FreshType.body,
                color = palette.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val reduceMotion = rememberReduceMotion()
            val fillFraction by animateFloatAsState(
                targetValue = (app.minutes.toFloat() / maxMinutes).coerceIn(0f, 1f),
                animationSpec = tween(if (reduceMotion) 0 else 320),
                label = "appRowBar"
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(9.dp)
                    .clip(RoundedCornerShape(50.dp))
                    .background(palette.track)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fillFraction)
                        .height(9.dp)
                        .clip(RoundedCornerShape(50.dp))
                        .background(palette.chart1)
                )
            }
        }
        Text(
            text = UsageCalculator.formatDuration(app.minutes),
            style = FreshType.label,
            color = palette.onSurfaceVariant,
            textAlign = TextAlign.End
        )
    }
}

private fun com.screentrace.app.theme.FreshPalette.chartList() =
    listOf(chart1, chart2, chart3, chart4, chart5)

@Preview(widthDp = 360, showBackground = true)
@Composable
private fun RankingScreenPreview() {
    ScreenTimeTheme {
        val today = java.time.LocalDate.of(2026, 11, 10)
        val apps = (1..25).map { i ->
            AppUsage(
                date = today,
                pkg = "com.example.app$i",
                name = if (i % 3 == 0) "哔哩哔哩哔哩超长应用名称测试" else "应用$i",
                minutes = 300 - i * 10,
                launches = i * 3,
                category = AppCategory.values()[i % AppCategory.values().size]
            )
        }
        RankingScreen(
            state = LoadState(
                data = RankingData(
                    summary = Summary(
                        selection = DateSelection.lastDays(7, today),
                        totalDays = 7,
                        recordedDays = 7,
                        hasAnyRecord = true,
                        totalScreenUnlockMin = 2100,
                        averageScreenUnlockMin = 300,
                        averageUnlocks = 95,
                        longestSessionMin = 80
                    ),
                    apps = apps,
                    appsTotalMinutes = apps.sumOf { it.minutes }
                )
            ),
            onRetry = {}
        )
    }
}
