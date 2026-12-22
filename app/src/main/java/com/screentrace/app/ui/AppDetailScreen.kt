package com.screentrace.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.screentrace.app.R
import com.screentrace.app.contract.AppCategory
import com.screentrace.app.contract.AppDetailData
import com.screentrace.app.contract.DailyPoint
import com.screentrace.app.contract.UsageCalculator
import com.screentrace.app.theme.FreshType
import com.screentrace.app.theme.LocalFreshPalette
import com.screentrace.app.uikit.AppIcon
import com.screentrace.app.uikit.CapsuleBarChart
import com.screentrace.app.uikit.EmptyState
import com.screentrace.app.uikit.ErrorRetry
import com.screentrace.app.uikit.FreshCard
import com.screentrace.app.uikit.FreshChevron
import com.screentrace.app.uikit.FreshSwitch
import com.screentrace.app.uikit.LoadingSkeleton
import com.screentrace.app.uikit.SegmentedControl
import com.screentrace.app.uikit.performTickHaptic
import java.time.format.DateTimeFormatter

private val APP_DETAIL_DATE_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("M月d日")

/**
 * 批 14d（1A）：单应用详情页（二级页）。
 *
 * 展示单应用的近 7 天 / 近 30 天使用总览、逐日趋势柱图（复用 [CapsuleBarChart] 跟手高亮）、
 * 同期通知打扰统计（无事件源诚实提示，绝不伪造 0）以及分类修改 / 统计排除开关。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppDetailScreen(
    state: LoadState<AppDetailData>,
    days: Int,
    customCategories: List<String> = emptyList(),
    onDaysChange: (Int) -> Unit,
    onSetCategory: (String, AppCategory) -> Unit,
    onSetCustomCategory: (String, String) -> Unit = { _, _ -> },
    onSetExcluded: (String, Boolean) -> Unit,
    onRetry: () -> Unit,
    anchorDate: java.time.LocalDate? = null
) {
    when {
        state.data != null -> AppDetailContent(
            data = state.data,
            days = days,
            customCategories = customCategories,
            onDaysChange = onDaysChange,
            onSetCategory = onSetCategory,
            onSetCustomCategory = onSetCustomCategory,
            onSetExcluded = onSetExcluded,
            anchorDate = anchorDate
        )
        state.loading -> LoadingSkeleton()
        state.error != null -> ErrorRetry(message = state.error, onRetry = onRetry)
        else -> EmptyState(
            title = stringResource(R.string.app_detail_empty_title),
            description = stringResource(R.string.app_detail_empty_desc)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppDetailContent(
    data: AppDetailData,
    days: Int,
    customCategories: List<String>,
    onDaysChange: (Int) -> Unit,
    onSetCategory: (String, AppCategory) -> Unit,
    onSetCustomCategory: (String, String) -> Unit,
    onSetExcluded: (String, Boolean) -> Unit,
    anchorDate: java.time.LocalDate? = null
) {
    val palette = LocalFreshPalette.current
    val view = LocalView.current
    var showCategorySheet by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // ① 应用头卡
        FreshCard(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                AppIcon(pkg = data.pkg, name = data.name, size = 48.dp)
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = data.name,
                        style = FreshType.sectionTitle,
                        color = palette.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = data.pkg,
                        style = FreshType.label,
                        color = palette.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50.dp))
                        .background(palette.surfaceVariant)
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = localizedCategoryLabel(data.categoryLabel),
                        style = FreshType.label,
                        color = palette.onSurfaceVariant
                    )
                }
            }
            if (data.excluded) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(palette.surfaceVariant)
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = stringResource(R.string.app_detail_excluded_banner),
                        style = FreshType.label,
                        color = palette.onSurfaceVariant
                    )
                }
            }
        }

        // ② 周期切换：近 7 天 / 近 30 天
        SegmentedControl(
            items = listOf(stringResource(R.string.stats_last_7_days), stringResource(R.string.stats_last_30_days)),
            selectedIndex = if (days == 30) 1 else 0,
            onSelect = { idx ->
                val target = if (idx == 1) 30 else 7
                if (target != days) {
                    performTickHaptic(view)
                    onDaysChange(target)
                }
            }
        )

        // ③ 核心 2x2 指标卡
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            AppMetricTile(
                label = stringResource(R.string.app_detail_total_duration),
                value = localizedDuration(data.totalMinutes),
                sub = data.sharePercent?.let { stringResource(R.string.app_detail_share_percent, it) }
                    ?: stringResource(R.string.app_detail_subtitle_days, days),
                modifier = Modifier.weight(1f)
            )
            AppMetricTile(
                label = stringResource(R.string.app_detail_active_avg),
                value = data.dailyAverageMin?.let { localizedDuration(it) } ?: "—",
                sub = if (data.activeDays > 0) stringResource(R.string.app_detail_active_days, data.activeDays)
                    else stringResource(R.string.app_detail_no_usage),
                modifier = Modifier.weight(1f)
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            AppMetricTile(
                label = stringResource(R.string.app_detail_launches),
                value = stringResource(R.string.widget_count_times, data.totalLaunches),
                sub = stringResource(R.string.app_detail_launches_sub, days),
                modifier = Modifier.weight(1f)
            )
            AppMetricTile(
                label = stringResource(R.string.app_detail_peak_day),
                value = if (data.peakDate != null) localizedDuration(data.peakMinutes) else "—",
                sub = data.peakDate?.let { localizedMonthDay(it) } ?: stringResource(R.string.app_detail_no_peak),
                modifier = Modifier.weight(1f)
            )
        }

        // ④ 逐日趋势柱图（复用 CapsuleBarChart）
        FreshCard(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = stringResource(R.string.app_detail_daily_trend),
                style = FreshType.sectionTitle,
                color = palette.onSurface
            )
            CapsuleBarChart(
                points = data.dailyPoints.map { day ->
                    DailyPoint(
                        date = day.date,
                        minutes = day.minutes,
                        recorded = day.recorded
                    )
                },
                resetKey = "${data.pkg}-$days",
                showDayApps = false,
                initialSelectedDate = anchorDate
            )
        }

        // ⑤ 通知打扰概览（严守无事件源不画假 0）
        FreshCard(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.app_detail_notif_section, days),
                style = FreshType.sectionTitle,
                color = palette.onSurface
            )
            if (!data.hasNotificationSource) {
                Text(
                    text = stringResource(R.string.app_detail_no_notif_source),
                    style = FreshType.label,
                    color = palette.onSurfaceVariant
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = stringResource(R.string.app_detail_notif_interrupt), style = FreshType.label, color = palette.onSurfaceVariant)
                        Text(
                            text = stringResource(R.string.widget_count_times, data.notificationInterruptions),
                            style = FreshType.sectionTitle,
                            color = palette.onSurface
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = stringResource(R.string.detail_notif_seen), style = FreshType.label, color = palette.onSurfaceVariant)
                        Text(
                            text = stringResource(R.string.widget_count_times, data.notificationSeen),
                            style = FreshType.sectionTitle,
                            color = palette.onSurface
                        )
                    }
                }
            }
        }

        // ⑥ 管理操作卡：修改分类 + 统计排除开关
        FreshCard(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = stringResource(R.string.app_detail_manage_title),
                style = FreshType.sectionTitle,
                color = palette.onSurface
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { showCategorySheet = true }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(text = stringResource(R.string.app_detail_change_category), style = FreshType.body, color = palette.onSurface)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = localizedCategoryLabel(data.categoryLabel),
                        style = FreshType.label,
                        color = palette.primary
                    )
                    FreshChevron(tint = palette.primary.copy(alpha = 0.65f))
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = stringResource(R.string.app_detail_exclude_title),
                        style = FreshType.body,
                        color = palette.onSurface
                    )
                    Text(
                        text = stringResource(R.string.app_detail_exclude_desc),
                        style = FreshType.label,
                        color = palette.onSurfaceVariant
                    )
                }
                FreshSwitch(
                    checked = data.excluded,
                    onCheckedChange = { checked -> onSetExcluded(data.pkg, checked) }
                )
            }
        }
    }

    if (showCategorySheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showCategorySheet = false },
            sheetState = sheetState,
            containerColor = palette.panelSurface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp)
                    .padding(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = stringResource(R.string.app_detail_pick_category, data.name),
                    style = FreshType.sectionTitle,
                    color = palette.onSurface,
                    modifier = Modifier.padding(bottom = 6.dp)
                )
                if (customCategories.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.app_detail_custom_categories),
                        style = FreshType.label,
                        color = palette.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                    customCategories.forEach { customName ->
                        val selected = data.customCategoryName == customName
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (selected) palette.surfaceVariant else palette.panelSurface)
                                .clickable {
                                    onSetCustomCategory(data.pkg, customName)
                                    showCategorySheet = false
                                }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = customName,
                                style = FreshType.body,
                                color = if (selected) palette.primary else palette.onSurface
                            )
                            if (selected) {
                                Text(text = stringResource(R.string.badge_current), style = FreshType.label, color = palette.primary)
                            }
                        }
                    }
                    Text(
                        text = stringResource(R.string.app_detail_builtin_categories),
                        style = FreshType.label,
                        color = palette.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
                AppCategory.entries.forEach { cat ->
                    val selected = data.customCategoryName == null && cat == data.category
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (selected) palette.surfaceVariant else palette.panelSurface)
                            .clickable {
                                onSetCategory(data.pkg, cat)
                                showCategorySheet = false
                            }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = cat.localizedLabel(),
                            style = FreshType.body,
                            color = if (selected) palette.primary else palette.onSurface
                        )
                        if (selected) {
                            Text(text = stringResource(R.string.badge_current), style = FreshType.label, color = palette.primary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppMetricTile(
    label: String,
    value: String,
    sub: String,
    modifier: Modifier = Modifier
) {
    val palette = LocalFreshPalette.current
    FreshCard(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(text = label, style = FreshType.label, color = palette.onSurfaceVariant)
        Text(
            text = value,
            style = FreshType.sectionTitle,
            color = palette.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = sub,
            style = FreshType.label,
            color = palette.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
