package com.screentrace.app.contract

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * CR-14「本周」快捷项的区间计算：周一为起点、周日为终点（ISO 周）。
 * 变异锚点：起点若误用周日 / 或按周日为起点 +6 天，三个用例都会变红。
 */
class DateSelectionTest {

    @Test
    fun `thisWeek from Wednesday spans Monday to Sunday`() {
        // 2026-11-11 是周三
        val range = DateSelection.thisWeek(LocalDate.of(2026, 11, 11))
        assertEquals(LocalDate.of(2026, 11, 9), range.start)
        assertEquals(LocalDate.of(2026, 11, 15), range.end)
    }

    @Test
    fun `thisWeek on Monday returns the same week`() {
        val range = DateSelection.thisWeek(LocalDate.of(2026, 11, 9))
        assertEquals(LocalDate.of(2026, 11, 9), range.start)
        assertEquals(LocalDate.of(2026, 11, 15), range.end)
    }

    @Test
    fun `thisWeek on Sunday starts at previous Monday`() {
        val range = DateSelection.thisWeek(LocalDate.of(2026, 11, 15))
        assertEquals(LocalDate.of(2026, 11, 9), range.start)
        assertEquals(LocalDate.of(2026, 11, 15), range.end)
    }

    @Test
    fun `thisWeek always spans exactly 7 days`() {
        assertEquals(7, DateSelection.thisWeek(LocalDate.of(2026, 1, 1)).days)
        assertEquals(7, DateSelection.thisWeek(LocalDate.of(2027, 2, 28)).days)
    }

    @Test
    fun `thisMonth spans full calendar month`() {
        val range = DateSelection.thisMonth(LocalDate.of(2026, 11, 15))
        assertEquals(LocalDate.of(2026, 11, 1), range.start)
        assertEquals(LocalDate.of(2026, 11, 30), range.end)
        assertEquals(30, range.days)
    }

    @Test
    fun `lastMonth handles regular month January rollover and leap year February`() {
        val novPrev = DateSelection.lastMonth(LocalDate.of(2026, 11, 15))
        assertEquals(LocalDate.of(2026, 10, 1), novPrev.start)
        assertEquals(LocalDate.of(2026, 10, 31), novPrev.end)

        val janPrev = DateSelection.lastMonth(LocalDate.of(2026, 1, 5))
        assertEquals(LocalDate.of(2025, 12, 1), janPrev.start)
        assertEquals(LocalDate.of(2025, 12, 31), janPrev.end)

        val leapPrev = DateSelection.lastMonth(LocalDate.of(2024, 3, 10))
        assertEquals(LocalDate.of(2024, 2, 1), leapPrev.start)
        assertEquals(LocalDate.of(2024, 2, 29), leapPrev.end)
        assertEquals(29, leapPrev.days)
    }

    @Test
    fun `thisYear starts Jan 1 and respects MAX_DAYS on leap year Dec 31`() {
        val firstDay = DateSelection.thisYear(LocalDate.of(2026, 1, 1))
        assertEquals(LocalDate.of(2026, 1, 1), firstDay.start)
        assertEquals(LocalDate.of(2026, 1, 1), firstDay.end)
        assertEquals(1, firstDay.days)

        val leapEnd = DateSelection.thisYear(LocalDate.of(2024, 12, 31))
        assertEquals(LocalDate.of(2024, 1, 1), leapEnd.start)
        assertEquals(LocalDate.of(2024, 12, 31), leapEnd.end)
        assertEquals(DateSelection.MAX_DAYS, leapEnd.days)
    }
}
