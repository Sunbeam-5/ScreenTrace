package com.screentrace.app.uikit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.screentrace.app.contract.DateSelection
import com.screentrace.app.theme.FreshType
import com.screentrace.app.theme.LocalFreshPalette
import com.screentrace.app.theme.ScreenTimeTheme
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/** 月历网格单个格子（纯数据，便于单测验证网格几何）。 */
data class MonthGridCell(
    val date: LocalDate,
    val inMonth: Boolean
)

/**
 * `SelectableMonthGrid` 的纯 Kotlin 计算核心（JVM 可测，与 Compose 解耦）。
 */
object SelectableMonthMath {

    /** 构造周一起始、7 列对齐的整月网格（35 或 42 格），与 `MonthCalendar` 几何完全一致。 */
    fun buildCells(yearMonth: YearMonth): List<MonthGridCell> {
        val firstOfMonth = yearMonth.atDay(1)
        val gridStart = firstOfMonth.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val leading = ChronoUnit.DAYS.between(gridStart, firstOfMonth).toInt()
        val totalCells = ((leading + yearMonth.lengthOfMonth() + 6) / 7) * 7
        return List(totalCells) { i ->
            val date = gridStart.plusDays(i.toLong())
            MonthGridCell(
                date = date,
                inMonth = date.year == yearMonth.year && date.month == yearMonth.month
            )
        }
    }

    /**
     * 区间点选状态机：
     * - 未选或已完整选完一段区间时：重新以本次点击日作为起点（`tapped to null`）；
     * - 仅选中起点时：补齐终点，并自动归一化先后顺序（早者为起、晚者为终）。
     */
    fun applyRangeTap(
        currentStart: LocalDate?,
        currentEnd: LocalDate?,
        tapped: LocalDate
    ): Pair<LocalDate, LocalDate?> = when {
        currentStart == null || currentEnd != null -> tapped to null
        tapped.isBefore(currentStart) -> tapped to currentStart
        else -> currentStart to tapped
    }

    /** 不允许翻到未来月份。 */
    fun canGoNextMonth(displayed: YearMonth, today: LocalDate): Boolean =
        displayed.isBefore(YearMonth.from(today))

    /** 弹层打开时的初始展示月份：优先锚定到当前选中日期（适配远端历史设备），不超过本月。 */
    fun initialMonthFor(selection: DateSelection, today: LocalDate): YearMonth {
        val target = when (selection) {
            is DateSelection.Day -> YearMonth.from(selection.date)
            is DateSelection.Range -> YearMonth.from(selection.end)
        }
        val currentMonth = YearMonth.from(today)
        return if (target.isAfter(currentMonth)) currentMonth else target
    }
}

/**
 * v1.1.0 自研月历选择网格（替代 Material3 `DatePicker` / `DateRangePicker`）：
 * - 与日历页 `MonthCalendar` 共用同一套周一起始 7 列圆角方块视觉语言；
 * - 有记录日期在日号下方绘制 `4.dp` 主题色圆点，避免盲选空日期；
 * - 支持单日选中与区间起止连选（起止实心胶囊 + 中间 `primaryContainer` 浅色带）；
 * - 星期表头与日期网格共用同一 `BoxWithConstraints` 计算出的 `effectiveCell`，360dp 窄屏零错位。
 */
@Composable
fun SelectableMonthGrid(
    displayedMonth: YearMonth,
    onMonthChange: (YearMonth) -> Unit,
    recordedDates: Set<LocalDate>,
    selectedStart: LocalDate?,
    selectedEnd: LocalDate?,
    isRangeMode: Boolean,
    onDateClick: (LocalDate) -> Unit,
    modifier: Modifier = Modifier,
    cellSize: Dp = 40.dp,
    gap: Dp = 4.dp,
    today: LocalDate = LocalDate.now(),
    /** B-10：单日模式下禁用无记录且非今天的日期，并降透明度至 0.38f。 */
    disableUnrecorded: Boolean = false
) {
    val palette = LocalFreshPalette.current
    val view = LocalView.current
    val cells = SelectableMonthMath.buildCells(displayedMonth)
    val canNext = SelectableMonthMath.canGoNextMonth(displayedMonth, today)
    val currentMonth = YearMonth.from(today)
    val recordedInMonthCount = recordedDates.count {
        it.year == displayedMonth.year && it.month == displayedMonth.month
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // ① 月份切换栏：‹  2026年12月  ›（非本月时点击标题可一键回到本月）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            val prevMonthCd = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.month_prev_cd)
            val nextMonthCd = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.month_next_cd)
            val monthLabel = com.screentrace.app.ui.localizedYearMonth(displayedMonth)
            val backCurrentCd = androidx.compose.ui.res.stringResource(
                com.screentrace.app.R.string.month_back_current_cd,
                monthLabel
            )
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .semantics {
                        role = Role.Button
                        contentDescription = prevMonthCd
                    }
                    .clickable {
                        performTickHaptic(view)
                        onMonthChange(displayedMonth.minusMonths(1))
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    contentDescription = null,
                    tint = palette.onSurface,
                    modifier = Modifier.size(22.dp)
                )
            }

            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .then(
                        if (displayedMonth != currentMonth) {
                            Modifier
                                .semantics {
                                    role = Role.Button
                                    contentDescription = backCurrentCd
                                }
                                .clickable {
                                    performTickHaptic(view)
                                    onMonthChange(currentMonth)
                                }
                        } else {
                            Modifier
                        }
                    )
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = monthLabel,
                    style = FreshType.sectionTitle,
                    color = palette.onSurface
                )
                if (displayedMonth != currentMonth) {
                    Text(
                        text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.month_back_current),
                        style = FreshType.label,
                        color = palette.primary
                    )
                }
            }

            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .then(
                        if (canNext) {
                            Modifier
                                .semantics {
                                    role = Role.Button
                                    contentDescription = nextMonthCd
                                }
                                .clickable {
                                    performTickHaptic(view)
                                    onMonthChange(displayedMonth.plusMonths(1))
                                }
                        } else {
                            Modifier
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = if (canNext) palette.onSurface else palette.onSurfaceVariant.copy(alpha = 0.3f),
                    modifier = Modifier.size(22.dp)
                )
            }
        }

        // ② 星期表头 + 7 列日期网格共用同一可用宽度与 effectiveCell，确保 360dp 窄屏列对齐
        BoxWithConstraints(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            val derived = (maxWidth - gap * 6) / 7
            val effectiveCell = minOf(cellSize, derived).coerceAtLeast(MIN_SELECTABLE_CELL)

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(gap),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                MonthCalendarHeader(cellSize = effectiveCell, gap = gap)

                cells.chunked(7).forEach { week ->
                    Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                        week.forEach { cell ->
                            val isFuture = cell.date.isAfter(today)
                            val isToday = cell.date == today
                            val hasRecord = cell.inMonth && cell.date in recordedDates
                            val unrecordedBlocked = disableUnrecorded && !isRangeMode && !hasRecord && !isToday
                            val selectable = cell.inMonth && !isFuture && !unrecordedBlocked

                            val isStart = selectable && selectedStart != null && cell.date == selectedStart
                            val isEnd = selectable && isRangeMode && selectedEnd != null && cell.date == selectedEnd
                            val isEndpoint = isStart || isEnd
                            val isInRange = selectable && isRangeMode &&
                                selectedStart != null && selectedEnd != null &&
                                cell.date.isAfter(selectedStart) && cell.date.isBefore(selectedEnd)

                            val shape = RoundedCornerShape(13.dp)
                            val cellModifier = when {
                                isEndpoint -> Modifier
                                    .clip(shape)
                                    .background(palette.primary)
                                isInRange -> Modifier
                                    .clip(shape)
                                    .background(palette.primaryContainer)
                                isToday && cell.inMonth -> Modifier
                                    .border(2.dp, palette.primary, shape)
                                    .clip(shape)
                                    .background(palette.surface)
                                else -> Modifier.clip(shape)
                            }

                            val textColor = when {
                                !cell.inMonth || isFuture -> palette.onSurfaceVariant.copy(alpha = 0.35f)
                                unrecordedBlocked -> palette.onSurfaceVariant.copy(alpha = 0.38f)
                                isEndpoint -> palette.onPrimary
                                isInRange -> palette.onPrimaryContainer
                                else -> palette.onSurface
                            }
                            val dotColor = when {
                                !hasRecord -> Color.Transparent
                                isEndpoint -> palette.onPrimary
                                else -> palette.primary
                            }

                            val desc = if (selectable) {
                                buildString {
                                    append("${cell.date.year}年${cell.date.monthValue}月${cell.date.dayOfMonth}日")
                                    append(if (hasRecord) "，有记录" else "，无记录")
                                    if (isToday) append("，今天")
                                    if (isEndpoint) append("，已选中")
                                    else if (isInRange) append("，区间内")
                                }
                            } else {
                                null
                            }

                            Box(
                                modifier = Modifier
                                    .size(effectiveCell)
                                    .then(cellModifier)
                                    .then(
                                        if (selectable) {
                                            Modifier
                                                .semantics {
                                                    role = Role.Button
                                                    if (desc != null) contentDescription = desc
                                                }
                                                .clickable {
                                                    performTickHaptic(view)
                                                    onDateClick(cell.date)
                                                }
                                        } else {
                                            Modifier
                                        }
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center
                                ) {
                                    Text(
                                        text = cell.date.dayOfMonth.toString(),
                                        style = FreshType.numberDay,
                                        color = textColor
                                    )
                                    Box(
                                        modifier = Modifier
                                            .padding(top = 2.dp)
                                            .size(4.dp)
                                            .clip(CircleShape)
                                            .background(dotColor)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // ③ 底部小图例：• 有记录  ○ 今天  +  本月有记录 N 天
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(palette.primary)
            )
            Text(
                text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.cal_legend_recorded),
                style = FreshType.label,
                color = palette.onSurfaceVariant,
                modifier = Modifier.padding(start = 5.dp)
            )
            Spacer(modifier = Modifier.size(14.dp))
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .border(1.8.dp, palette.primary, CircleShape)
            )
            Text(
                text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.cal_legend_today),
                style = FreshType.label,
                color = palette.onSurfaceVariant,
                modifier = Modifier.padding(start = 5.dp)
            )
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = if (recordedInMonthCount > 0) {
                    androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.cal_month_recorded_count, recordedInMonthCount)
                } else {
                    androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.cal_month_no_record)
                },
                style = FreshType.label,
                color = palette.onSurfaceVariant
            )
        }
    }
}

private val MIN_SELECTABLE_CELL = 30.dp

@Preview(widthDp = 360, showBackground = true)
@Composable
private fun SelectableMonthGridSinglePreview() {
    ScreenTimeTheme {
        val ym = YearMonth.of(2026, 12)
        SelectableMonthGrid(
            displayedMonth = ym,
            onMonthChange = {},
            recordedDates = setOf(ym.atDay(1), ym.atDay(3), ym.atDay(5), ym.atDay(8), ym.atDay(9)),
            selectedStart = ym.atDay(8),
            selectedEnd = null,
            isRangeMode = false,
            onDateClick = {},
            today = ym.atDay(9),
            modifier = Modifier.padding(16.dp)
        )
    }
}

@Preview(widthDp = 360, showBackground = true)
@Composable
private fun SelectableMonthGridRangePreview() {
    ScreenTimeTheme {
        val ym = YearMonth.of(2026, 12)
        SelectableMonthGrid(
            displayedMonth = ym,
            onMonthChange = {},
            recordedDates = setOf(ym.atDay(2), ym.atDay(3), ym.atDay(4), ym.atDay(6), ym.atDay(9)),
            selectedStart = ym.atDay(2),
            selectedEnd = ym.atDay(6),
            isRangeMode = true,
            onDateClick = {},
            today = ym.atDay(9),
            modifier = Modifier.padding(16.dp)
        )
    }
}
