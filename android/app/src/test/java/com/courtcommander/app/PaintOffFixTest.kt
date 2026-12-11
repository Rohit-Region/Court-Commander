package com.courtcommander.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PaintOffFixTest {
    @Test
    fun noPaintSaysSoPlainly() {
        assertTrue(paintOffFix(0.0).startsWith("No painted court lines found"))
        assertTrue(paintOffFix(null).startsWith("No painted court lines found"))
    }

    @Test
    fun negativeMatchNeverShowsANegativePercent() {
        val text = paintOffFix(-0.01)
        assertTrue(text.startsWith("No painted court lines found"))
        assertFalse(text.contains("-"))
    }

    @Test
    fun partMatchGivesThePercent() {
        assertTrue(paintOffFix(0.05).startsWith("Only 5% of the drawn lines"))
    }
}
