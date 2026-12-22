package com.screentrace.app.uikit

import org.junit.Assert.assertEquals
import org.junit.Test

class ChartAxisFormatTest {

    @Test
    fun `formatMinutes formats zero, minutes, whole hours, half hours, and mixed durations accurately`() {
        assertEquals("0", ChartAxisFormat.formatMinutes(0))
        assertEquals("0", ChartAxisFormat.formatMinutes(-15))
        assertEquals("45m", ChartAxisFormat.formatMinutes(45))
        assertEquals("1h", ChartAxisFormat.formatMinutes(60))
        assertEquals("1h15m", ChartAxisFormat.formatMinutes(75))
        assertEquals("1.5h", ChartAxisFormat.formatMinutes(90))
        assertEquals("5.5h", ChartAxisFormat.formatMinutes(330))
        assertEquals("6h", ChartAxisFormat.formatMinutes(360))
        assertEquals("2h45m", ChartAxisFormat.formatMinutes(165))
    }
}
