package com.screentrace.app.uikit

import com.screentrace.app.contract.DateSelection
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectableMonthGridMathTest {

    @Test
    fun `网格始终周一起始且为 7 的整数倍并覆盖全月`() {
        listOf(
            YearMonth.of(2026, 2),
            YearMonth.of(2026, 11),
            YearMonth.of(2026, 12),
            YearMonth.of(2028, 2) // 闰年
        ).forEach { ym ->
            val cells = SelectableMonthMath.buildCells(ym)
            assertEquals("网格必须为 7 的整数倍", 0, cells.size % 7)
            assertEquals("首格必须为周一", DayOfWeek.MONDAY, cells.first().date.dayOfWeek)
            assertEquals("末格必须为周日", DayOfWeek.SUNDAY, cells.last().date.dayOfWeek)
            val inMonth = cells.filter { it.inMonth }
            assertEquals("当月天数必须完整覆盖", ym.lengthOfMonth(), inMonth.size)
            assertEquals(ym.atDay(1), inMonth.first().date)
            assertEquals(ym.atEndOfMonth(), inMonth.last().date)
        }
    }

    @Test
    fun `区间点选支持正向补齐、反向归一化与再次重选`() {
        val d5 = LocalDate.of(2026, 12, 5)
        val d10 = LocalDate.of(2026, 12, 10)
        val d2 = LocalDate.of(2026, 12, 2)
        val d8 = LocalDate.of(2026, 12, 8)

        // 首次点选 → 仅确定起点
        val first = SelectableMonthMath.applyRangeTap(null, null, d5)
        assertEquals(d5, first.first)
        assertNull(first.second)

        // 正向二次点选 → 形成 [d5, d10]
        val forward = SelectableMonthMath.applyRangeTap(first.first, first.second, d10)
        assertEquals(d5, forward.first)
        assertEquals(d10, forward.second)

        // 已完整选中后再次点选 → 开启新起点 d8
        val reset = SelectableMonthMath.applyRangeTap(forward.first, forward.second, d8)
        assertEquals(d8, reset.first)
        assertNull(reset.second)

        // 反向二次点选（d2 早于 d8）→ 自动归一化为 [d2, d8]
        val reversed = SelectableMonthMath.applyRangeTap(reset.first, reset.second, d2)
        assertEquals(d2, reversed.first)
        assertEquals(d8, reversed.second)
    }

    @Test
    fun `不允许翻到未来月份且初始月锚定到当前选中日期`() {
        val today = LocalDate.of(2026, 12, 9)
        assertFalse(SelectableMonthMath.canGoNextMonth(YearMonth.of(2026, 12), today))
        assertTrue(SelectableMonthMath.canGoNextMonth(YearMonth.of(2026, 11), today))

        // 远端历史设备选中 2025-08-15 时，弹层直接打开在 2025-08
        val hist = SelectableMonthMath.initialMonthFor(
            DateSelection.Day(LocalDate.of(2025, 8, 15)),
            today
        )
        assertEquals(YearMonth.of(2025, 8), hist)

        // 区间选中跨月时锚定到结束日所在月，但不超过本月
        val range = SelectableMonthMath.initialMonthFor(
            DateSelection.Range(LocalDate.of(2026, 10, 28), LocalDate.of(2026, 11, 5)),
            today
        )
        assertEquals(YearMonth.of(2026, 11), range)

        val futureRange = SelectableMonthMath.initialMonthFor(
            DateSelection.Range(LocalDate.of(2026, 12, 1), LocalDate.of(2027, 1, 5)),
            today
        )
        assertEquals(YearMonth.of(2026, 12), futureRange)
    }
}
