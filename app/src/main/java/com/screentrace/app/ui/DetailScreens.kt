package com.screentrace.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.screentrace.app.R
import com.screentrace.app.contract.DateSelection
import com.screentrace.app.contract.MetricAppCount
import com.screentrace.app.contract.MetricDetail
import com.screentrace.app.contract.MetricKind
import com.screentrace.app.theme.FreshType
import com.screentrace.app.theme.LocalFreshPalette
import com.screentrace.app.ui.detail.MetricDetailPage
import com.screentrace.app.ui.detail.MetricTable
import com.screentrace.app.uikit.AppIcon
import com.screentrace.app.uikit.EmptyState
import com.screentrace.app.uikit.ErrorRetry
import com.screentrace.app.uikit.LoadingSkeleton
import com.screentrace.app.uikit.NumberEnter
import com.screentrace.app.uikit.SegmentedControl
import kotlinx.coroutines.delay

/**
 * CR-01 / §5.7 解锁详情页：单日逐小时 / 区间逐日柱图 + 数据表 +
 * 「最高频时段 / 每小时平均 / 最活跃日期」三项摘要。
 *
 * **不显示应用排行**：现有事件流无法把解锁可靠归因到应用，画出来就是伪造（§5.7 明文禁止）。
 */
@Composable
fun UnlockDetailScreen(state: LoadState<MetricDetail>, onRetry: () -> Unit) {
    DetailStateHost(state = state, onRetry = onRetry) { detail ->
        MetricDetailPage(
            detail = detail,
            summary = { UnlockSummary(detail) },
            detailSection = { UnlockInsights(detail) }
        )
    }
}

/**
 * CR-01 / §5.7 / §7-66 通知详情页：打扰 / 已查看双指标 + 柱图 + 数据表 + 应用排行。
 * 切换「打扰 / 已查看」时摘要、柱图、数据表与排行同源同步，并以独立视觉色区分。
 *
 * 应用归因来自 UsageStats 事件，**不申请通知监听权限**（§5.7 明文要求）。
 */
@Composable
fun NotificationDetailScreen(state: LoadState<MetricDetail>, onRetry: () -> Unit) {
    DetailStateHost(state = state, onRetry = onRetry) { detail ->
        val palette = LocalFreshPalette.current
        var bySeen by rememberSaveable { mutableStateOf(false) }
        val activeDetail = remember(detail, bySeen) { detail.forNotificationSeen(bySeen) }
        val accentColor = if (bySeen) palette.chart2 else palette.chart1
        MetricDetailPage(
            detail = activeDetail,
            accentColor = accentColor,
            summary = {
                NotificationSummary(
                    rawDetail = detail,
                    activeDetail = activeDetail,
                    bySeen = bySeen,
                    onSelectBySeen = { bySeen = it }
                )
            },
            detailSection = {
                NotificationRanking(
                    detail = detail,
                    bySeen = bySeen,
                    accentColor = accentColor
                )
            }
        )
    }
}

/**
 * 状态宿主：加载 / 错误 / 无记录；「一次记录都没有」不当成数据渲染（§5.5 红线）。
 *
 * 两个 §5.7 细节：
 * - **已有缓存直接渲染**：切日期时 ViewModel 保留上一条 [MetricDetail]，这里就继续显示它，
 *   不闪骨架、也不重播入场动画；
 * - **加载超过约 150ms 才显示骨架**：本地库查询通常几十毫秒，先闪一下骨架比空白更糟。
 */
@Composable
private fun DetailStateHost(
    state: LoadState<MetricDetail>,
    onRetry: () -> Unit,
    content: @Composable (MetricDetail) -> Unit
) {
    var skeletonVisible by remember { mutableStateOf(false) }
    LaunchedEffect(state.loading, state.data) {
        if (state.loading && state.data == null) {
            delay(SKELETON_DELAY_MS)
            skeletonVisible = true
        } else {
            skeletonVisible = false
        }
    }

    val detail = state.data
    when {
        // 评审 P1-1：两种空态必须分开说，否则「卡片说 —（拿不到）」跳进来却看到
        // 「该时段没有记录」（听起来像「这段真的 0 次」），同一指标两个说法（§7-16）。
        detail != null -> when {
            !detail.hasEventSource -> {
                EmptyState(
                    title = stringResource(R.string.detail_missing_event_title),
                    description = stringResource(
                        if (detail.metric == MetricKind.NOTIFICATION) {
                            R.string.detail_missing_notif_desc
                        } else {
                            R.string.detail_missing_unlock_desc
                        }
                    )
                )
            }

            MetricTable.hasAnyRecordedPoint(detail) -> content(detail)

            else -> EmptyState(
                title = stringResource(R.string.detail_no_record_title),
                description = stringResource(R.string.detail_no_record_desc)
            )
        }

        state.error != null -> ErrorRetry(message = state.error, onRetry = onRetry)
        skeletonVisible -> LoadingSkeleton()
        // <150ms 的等待期：什么都不画（骨架一出现就消失比空白更刺眼）
        else -> Box(Modifier.fillMaxWidth().height(1.dp))
    }
}

/** §5.7：骨架延迟阈值（毫秒）。 */
private const val SKELETON_DELAY_MS = 150L

// ---------------- 解锁 ----------------

@Composable
private fun UnlockSummary(detail: MetricDetail) {
    val palette = LocalFreshPalette.current
    val single = detail.selection is DateSelection.Day
    // 区间态主数字用日均（§5.7 摘要区：区间显示「日均 + 区间合计」）
    val main = if (single) detail.total else (detail.dailyAverage ?: 0)
    NumberEnter { SummaryNumber(value = "$main", unit = stringResource(R.string.unit_times)) }
    Text(text = stringResource(R.string.today_unlocks_single), style = FreshType.label, color = palette.onSurfaceVariant)
    Text(
        text = MetricTable.summaryCaption(detail, LocalAppLanguage.current),
        style = FreshType.body,
        color = palette.onSurfaceVariant
    )
    if (detail.total == 0) {
        Text(
            text = stringResource(R.string.detail_unlock_zero_note),
            style = FreshType.label,
            color = palette.onSurfaceVariant
        )
    }
}

@Composable
private fun UnlockInsights(detail: MetricDetail) {
    val palette = LocalFreshPalette.current
    val lang = LocalAppLanguage.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        InsightRow(stringResource(R.string.detail_unlock_peak_hour), MetricTable.peakHourText(detail.peakHour, lang))
        InsightRow(stringResource(R.string.detail_unlock_hourly_avg), MetricTable.hourlyAverageText(detail.hourlyAverage, lang))
        InsightRow(stringResource(R.string.detail_unlock_busiest_day), MetricTable.busiestDateText(detail.busiestDate, lang))
        Text(
            text = stringResource(R.string.detail_unlock_no_app_note),
            style = FreshType.label,
            color = palette.onSurfaceVariant
        )
    }
}

@Composable
private fun InsightRow(label: String, value: String) {
    val palette = LocalFreshPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = FreshType.body,
            color = palette.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        Text(text = value, style = FreshType.body, color = palette.onSurface)
    }
}

// ---------------- 通知 ----------------

@Composable
private fun NotificationSummary(
    rawDetail: MetricDetail,
    activeDetail: MetricDetail,
    bySeen: Boolean,
    onSelectBySeen: (Boolean) -> Unit
) {
    val palette = LocalFreshPalette.current
    val counts = rawDetail.notification
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(24.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            NumberEnter { SummaryNumber(value = "${counts?.interruptions ?: rawDetail.total}", unit = stringResource(R.string.unit_times)) }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(palette.chart1)
                )
                Text(
                    text = stringResource(if (!bySeen) R.string.detail_notif_interrupt_active else R.string.detail_notif_interrupt),
                    style = FreshType.label,
                    color = if (!bySeen) palette.onSurface else palette.onSurfaceVariant
                )
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            NumberEnter { SummaryNumber(value = "${counts?.seen ?: 0}", unit = stringResource(R.string.unit_times)) }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(palette.chart2)
                )
                Text(
                    text = stringResource(if (bySeen) R.string.detail_notif_seen_active else R.string.detail_notif_seen),
                    style = FreshType.label,
                    color = if (bySeen) palette.onSurface else palette.onSurfaceVariant
                )
            }
        }
    }
    SegmentedControl(
        items = listOf(stringResource(R.string.detail_notif_interrupt), stringResource(R.string.detail_notif_seen)),
        selectedIndex = if (bySeen) 1 else 0,
        onSelect = { onSelectBySeen(it == 1) }
    )
    Text(
        text = MetricTable.summaryCaption(activeDetail, LocalAppLanguage.current),
        style = FreshType.body,
        color = palette.onSurfaceVariant
    )
}

@Composable
private fun NotificationRanking(
    detail: MetricDetail,
    bySeen: Boolean,
    accentColor: Color
) {
    val palette = LocalFreshPalette.current
    val sorted = detail.appRanking.sortedByDescending { if (bySeen) it.seen else it.interruptions }
    val maxCount = sorted.maxOfOrNull { if (bySeen) it.seen else it.interruptions } ?: 0

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (sorted.isEmpty()) {
            EmptyState(title = stringResource(R.string.detail_notif_empty))
        } else {
            sorted.forEach { app ->
                NotificationAppRow(
                    app = app,
                    count = if (bySeen) app.seen else app.interruptions,
                    maxCount = maxCount,
                    barColor = accentColor
                )
            }
            Text(
                text = stringResource(R.string.detail_notif_note),
                style = FreshType.label,
                color = palette.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun NotificationAppRow(
    app: MetricAppCount,
    count: Int,
    maxCount: Int,
    barColor: Color
) {
    val palette = LocalFreshPalette.current
    val rowDesc = AccessibilityDescriptions.notificationAppRowSummary(app.name, app.interruptions, app.seen)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { contentDescription = rowDesc }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        AppIcon(pkg = app.pkg, name = app.name, size = 38.dp)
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
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(9.dp)
                    .clip(RoundedCornerShape(50.dp))
                    .background(palette.track)
            ) {
                if (maxCount > 0 && count > 0) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(count.toFloat() / maxCount)
                            .height(9.dp)
                            .clip(RoundedCornerShape(50.dp))
                            .background(barColor)
                    )
                }
            }
        }
        Text(text = stringResource(R.string.widget_count_times, count), style = FreshType.label, color = palette.onSurfaceVariant)
    }
}

// ---------------- 共用 ----------------

/** §5.3「数字 + 小单位」：同一段 AnnotatedString，数字 40sp / 单位 14sp。 */
@Composable
private fun SummaryNumber(value: String, unit: String) {
    val palette = LocalFreshPalette.current
    Text(
        text = buildAnnotatedString {
            withStyle(SpanStyle(fontSize = 40.sp, color = palette.onSurface)) { append(value) }
            append(" ")
            withStyle(SpanStyle(fontSize = 14.sp, color = palette.onSurfaceVariant)) { append(unit) }
        },
        style = FreshType.heroNumber,
        maxLines = 1
    )
}

/**
 * §2.3 / §7-32 + 批 13 Review 修复（P2-2）：
 * `hasEventSource == false` 仅表示当前库内尚未采集到该类事件（而非已证实 ROM 不支持），
 * 标题统一诚实提示「当前暂无可用事件数据」，并在说明中客观列出可能原因，绝不伪造 0 次。
 */
internal fun detailMissingEventCopy(metric: MetricKind): Pair<String, String> =
    if (metric == MetricKind.NOTIFICATION) {
        "当前暂无可用事件数据" to
            "尚未采集到可用的通知打扰事件。可能原因包括：当前未产生通知、使用降级通道" +
            "（仅「使用情况访问」授权拿不到通知事件）、系统关闭了通知权限、采集窗口存在缺口，" +
            "或部分机型不输出该类事件。屏幕时长不受影响。"
    } else {
        "当前暂无可用事件数据" to
            "尚未采集到可用的锁屏事件。可能原因包括：设备未设锁屏、采集窗口内暂无解锁记录、" +
            "使用降级通道，或部分机型不输出该类事件。屏幕时长与通知不受影响。"
    }
