package com.screentrace.app.uikit

import org.junit.Assert.assertEquals
import org.junit.Test

class FreshSliderMathTest {

    @Test
    fun `sliderValueForOffset maps intermediate positions accurately and clamps edges`() {
        val range = 0f..60f
        val width = 1000f
        val thumbRadius = 20f
        // usable = 960f

        assertEquals(0f, sliderValueForOffset(0f, width, thumbRadius, range), 0.01f)
        assertEquals(0f, sliderValueForOffset(thumbRadius, width, thumbRadius, range), 0.01f)
        assertEquals(15f, sliderValueForOffset(thumbRadius + 240f, width, thumbRadius, range), 0.01f)
        assertEquals(30f, sliderValueForOffset(width / 2f, width, thumbRadius, range), 0.01f)
        assertEquals(45f, sliderValueForOffset(thumbRadius + 720f, width, thumbRadius, range), 0.01f)
        assertEquals(60f, sliderValueForOffset(width - thumbRadius, width, thumbRadius, range), 0.01f)
        assertEquals(60f, sliderValueForOffset(width, width, thumbRadius, range), 0.01f)
        assertEquals(0f, sliderValueForOffset(-50f, width, thumbRadius, range), 0.01f)
        assertEquals(60f, sliderValueForOffset(1200f, width, thumbRadius, range), 0.01f)
    }
}
