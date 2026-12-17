package com.screentrace.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.screentrace.app.R
import com.screentrace.app.contract.AppCategory
import com.screentrace.app.contract.AppUsage
import com.screentrace.app.contract.DateSelection
import com.screentrace.app.contract.MetricDetail
import com.screentrace.app.contract.Summary
import com.screentrace.app.contract.UsageCalculator
import com.screentrace.app.theme.FreshType
import com.screentrace.app.theme.LocalFreshPalette
import com.screentrace.app.uikit.FreshCard
import com.screentrace.app.theme.ScreenTimeTheme
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import com.screentrace.app.uikit.ChipKind
import com.screentrace.app.uikit.CompareLine
import com.screentrace.app.uikit.overTargetChipText
import com.screentrace.app.uikit.shouldShowCompare
import com.screentrace.app.uikit.shouldShowOverChip
import com.screentrace.app.uikit.EmptyState
import com.screentrace.app.uikit.ErrorRetry
import com.screentrace.app.uikit.LoadingSkeleton
import com.screentrace.app.uikit.MetricCardPair
import com.screentrace.app.uikit.transformSource
import com.screentrace.app.uikit.MetricValue
import com.screentrace.app.uikit.RingMath
import com.screentrace.app.uikit.StatusChip
import com.screentrace.app.uikit.RingProgress
import com.screentrace.app.uikit.AppBreakdownMath
import com.screentrace.app.uikit.AppBreakdownSection
import com.screentrace.app.uikit.ViewAllButton

/**
 * 今日页（§5.7 CR-01 版）：① hero 圆环卡（H:MM / 目标进度 / 对比，副信息含最长连续）
 * → ② tonal 双卡「解锁次数 / 通知打扰」（区间态「日均解锁 / 日均通知打扰」，
 * 通知卡副行「已查看 X 次」）→ ③ 应用构成卡（top4+其他、日间/夜间比值条、
 * 「查看全部应用」进排行）。双卡按 CR-01 **统一样式的可下钻卡**渲染（箭头 + ripple +
 * 读屏「标签 + 当前值 + 查看详情」），分别进入解锁详情 / 通知详情（§7-16）；
 * 其余卡片（hero 圆环、应用构成）保持纯摘要样式，不显示箭头。
 * 空数据用统一 EmptyState（§5.5），不渲染假 0 值。
 */
@Composable
fun TodayScreen(
    state: LoadState<TodayData>,
    dailyGoalMin: Int,
    onOpenRanking: () -> Unit,
    onOpenAppDetail: (String, String) -> Unit = { _, _ -> },
    onRetry: () -> Unit,
    onOpenUnlock: () -> Unit = {},
    onOpenNotification: () -> Unit = {},
    /** 正在拉取（首次 dump 要十几秒）。此时「没数据」是暂时的，不能显示「尚无使用记录」。 */
    pulling: Boolean = false
) {
    com.screentrace.app.uikit.PerfProbe.tick("Compose/Today")
    // 分支顺序 = 「有数据就画数据」（批 6g）：切换日期时 ViewModel 会带着旧 data
    // 进入 loading，这里必须先渲染旧内容，等新数据落地直接换值——
    // 若把 loading 放在最前，每次切日期都会整页闪一次骨架（真机反馈 #2/#3）。
    //
    // CR-15 A1 修订：**不套 Crossfade / AnimatedContent**。真机高密度抽帧证实：
    // 整页淡变会在切换时重建新内容分支，RingProgress 的 `Animatable(0f)` 跟着
    // 重建、900ms 入场动画从 0 重播（圆环塌成一小截弧），叠加交叉帧的半透明，
    // 就是负责人反馈的「闪一帧」。去掉后组件不重建，圆环从旧进度平滑过渡到新值，
    // 数字由 RollingNumberText 逐位滚动，过渡感保留且零闪帧。
    val data = state.data
    when {
        data != null -> TodayContent(
            data = data,
            dailyGoalMin = dailyGoalMin,
            onOpenRanking = onOpenRanking,
            onOpenAppDetail = onOpenAppDetail,
            onOpenUnlock = onOpenUnlock,
            onOpenNotification = onOpenNotification
        )
        state.loading -> LoadingSkeleton()
        state.error != null -> ErrorRetry(message = state.error, onRetry = onRetry)
        pulling -> PullingState() // 前序分支已截 data != null，此处无需再判（评审 P2-9）
        else -> DataEmptyState(
            reason = state.empty,
            noDataTitle = stringResource(R.string.today_empty_title),
            noDataDescription = stringResource(R.string.today_empty_desc),
            actionText = stringResource(R.string.today_view_ranking),
            onAction = onOpenRanking
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TodayContent(
    data: TodayData,
    dailyGoalMin: Int,
    onOpenRanking: () -> Unit,
    onOpenAppDetail: (String, String) -> Unit = { _, _ -> },
    onOpenUnlock: () -> Unit,
    onOpenNotification: () -> Unit
) {
    val palette = LocalFreshPalette.current
    val single = data.summary.selection is DateSelection.Day
    val rawUsageMin: Int? =
        if (single) data.summary.totalScreenUnlockMin else data.summary.averageScreenUnlockMin
    val usageMin = rawUsageMin ?: 0
    // CR-09 验收 40：caption 写实际显示日（今天才叫「今日亮屏」，昨天写「11月12日亮屏」）
    val displayDate = (data.summary.selection as? DateSelection.Day)?.date
    val caption = when {
        !single -> stringResource(R.string.today_caption_daily_avg)
        displayDate == java.time.LocalDate.now() -> stringResource(R.string.today_caption_today)
        displayDate != null -> stringResource(R.string.today_caption_date, localizedMonthDay(displayDate))
        else -> stringResource(R.string.today_caption_today)
    }

    // ① hero 圆环卡
    FreshCard(verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        // CR-07（新规格 §4.2）：目标环双层——progress = 使用/目标，可超 1 上限 2；
        // 超目标部分由第二圈（更深主色）从 12 点叠画
        RingProgress(
            progress = if (dailyGoalMin > 0 && rawUsageMin != null) rawUsageMin.toFloat() / dailyGoalMin else 0f,
            usageMinutes = usageMin,
            goalMinutes = dailyGoalMin,
            caption = caption
        )
        // 标签行（§5.7-4）：「超出目标」仅超目标出现；对比标签无数据时整行不显示
        val overMinutes = if (rawUsageMin != null) (rawUsageMin - dailyGoalMin).coerceAtLeast(0) else 0
        val showOver = rawUsageMin != null && shouldShowOverChip(rawUsageMin, dailyGoalMin)
        val showCompare = shouldShowCompare(data.compare)
        if (showOver || showCompare) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (showOver) {
                    StatusChip(text = localizedOverTargetText(overMinutes), kind = ChipKind.OVER)
                }
                if (showCompare) {
                    CompareLine(text = localizedCompareText(data.compare), up = data.compare.increase)
                }
            }
        }
        Text(
            text = stringResource(R.string.today_longest_session, localizedDuration(data.summary.longestSessionMin)),
            style = FreshType.label,
            color = palette.onSurfaceVariant
        )
    }

    // ② tonal 双卡（CR-01 可下钻：箭头 + ripple + 读屏描述，两卡样式一致）
    val notification = data.notification
    // §7-16：卡片数字必须与详情页同源（读 metricDetail），不另用 Summary 算一套。
    // 评审 P1-1：`total == 0` 有两种含义，靠 `hasEventSource` 分开——
    // 没有事件源（降级通道 / 该机型不产生锁屏事件）时渲染「—」，绝不渲染「0 次」。
    val unlockValue = cardValue(data.unlock, single)
    val notificationValue = cardValue(notification, single)
    val unlockAvailable = data.unlock?.hasEventSource == true
    val notificationAvailable = notification?.hasEventSource == true
    val unlockLabel = stringResource(
        if (single) R.string.today_unlocks_single else R.string.today_unlocks_avg
    )
    val notificationLabel = stringResource(
        if (single) R.string.today_notifs_single else R.string.today_notifs_avg
    )
    MetricCardPair(
        leftLabel = unlockLabel,
        leftValue = MetricValue.Number(unlockValue),
        rightLabel = notificationLabel,
        rightValue = MetricValue.Number(notificationValue),
        leftNote = if (unlockAvailable) null else stringResource(R.string.today_no_unlock_events),
        rightNote = if (notificationAvailable) {
            notification?.notification?.let { stringResource(R.string.today_notif_seen, it.seen) }
        } else {
            stringResource(R.string.today_no_notif_events)
        },
        leftIcon = Icons.Default.Lock,
        rightIcon = Icons.Default.Notifications,
        leftOnClick = onOpenUnlock,
        rightOnClick = onOpenNotification,
        rolling = true,
        leftClickDescription = if (unlockAvailable) {
            null
        } else {
            stringResource(R.string.today_unlock_cd_empty, unlockLabel)
        },
        rightClickDescription = if (notificationAvailable) {
            null
        } else {
            stringResource(R.string.today_notif_cd_empty, notificationLabel)
        }
    )

    // ③ 应用构成卡（CR-07 §4.4：色带 + 行式图例 + 日间/夜间条 + 查看全部）
    FreshCard(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val totalAppMinutes = data.topApps.sumOf { it.minutes } + data.otherMinutes
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text = stringResource(R.string.today_app_breakdown_title), style = FreshType.sectionTitle, color = palette.onSurface)
            Text(
                text = stringResource(R.string.today_app_breakdown_total, localizedDuration(totalAppMinutes)),
                style = FreshType.bodySmall,
                color = palette.onSurfaceVariant
            )
        }
        val topMinutes = data.topApps.firstOrNull()?.minutes ?: 0
        if ((totalAppMinutes > data.summary.totalScreenUnlockMin || topMinutes > data.summary.totalScreenUnlockMin) &&
            data.summary.totalScreenUnlockMin > 0
        ) {
            Text(
                text = stringResource(R.string.today_app_breakdown_note),
                style = FreshType.label,
                color = palette.onSurfaceMuted
            )
        }
        val rows = AppBreakdownMath.rows(data.topApps, data.otherMinutes)
        if (rows.isEmpty()) {
            EmptyState(title = stringResource(R.string.today_app_breakdown_empty))
        } else {
            AppBreakdownSection(rows = rows, dayPercent = data.dayPercent, onAppClick = onOpenAppDetail)
        }
        ViewAllButton(
            text = stringResource(R.string.today_view_all_apps),
            onClick = onOpenRanking,
            // 容器变换起点 = 这个按钮本身（§5.5）；排行页也从这个位置展开。
            // 圆角与按钮本体（18dp）保持一致，展开时才不会从错误的形状起跳。
            modifier = Modifier
                .fillMaxWidth()
                .transformSource(
                    cornerRadius = 18.dp,
                    containerColor = LocalFreshPalette.current.viewAllSurface
                )
        )
    }
}

/**
 * 双卡数字的统一取值（评审 P1-1）：**没有事件源就只能给「—」**。
 *
 * 以前 `unlock == null` 时还会退回 `summary.averageUnlocks`，那条回退路径在降级
 * 通道下正好是 0——看起来像「今天解锁 0 次」，实际上是「拿不到」。宁可不给数字。
 */
private fun cardValue(detail: MetricDetail?, single: Boolean): String = when {
    detail == null -> "—"
    !detail.hasEventSource -> "—"
    single -> "${detail.total}"
    else -> "${detail.dailyAverage ?: 0}"
}

@Preview(widthDp = 360, showBackground = true)
@Composable
private fun TodayScreenPreview() {
    ScreenTimeTheme {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TodayScreen(
                state = LoadState(
                    data = TodayData(
                        summary = Summary(
                            selection = DateSelection.today(),
                            totalDays = 1,
                            recordedDays = 1,
                            hasAnyRecord = true,
                            totalScreenUnlockMin = 272,
                            averageScreenUnlockMin = 272,
                            averageUnlocks = 87,
                            longestSessionMin = 72
                        ),
                        compare = UsageCalculator.CompareInfo("较昨日增加 12 分钟", true),
                        notification = null,
                        unlock = null,
                        topApps = listOf(
                            AppUsage(
                                java.time.LocalDate.now(), "tv.danmaku.bili", "哔哩哔哩",
                                130, 20, AppCategory.VIDEO
                            ),
                            AppUsage(
                                java.time.LocalDate.now(), "com.tencent.mm", "微信",
                                82, 40, AppCategory.SOCIAL
                            )
                        ),
                        otherMinutes = 60,
                        dayPercent = 72
                    )
                ),
                dailyGoalMin = 240,
                onOpenRanking = {},
                onRetry = {}
            )
        }
    }
}

@Preview(widthDp = 360, showBackground = true)
@Composable
private fun TodayScreenEmptyPreview() {
    ScreenTimeTheme {
        TodayScreen(state = LoadState(data = null), dailyGoalMin = 240, onOpenRanking = {}, onRetry = {})
    }
}
