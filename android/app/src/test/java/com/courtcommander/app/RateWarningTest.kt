package com.courtcommander.app

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RateWarningTest {
    @Test
    fun pickingSlowMotionForANormalVideoIsQuestioned() {
        val w = rateWarning(240, 29.9)
        assertNotNull(w)
        assertTrue(w!!.contains("8 times too slow"))
    }

    @Test
    fun autoOrAMatchingRateSaysNothing() {
        assertNull(rateWarning(null, 29.9))
        assertNull(rateWarning(30, 29.9))
        assertNull(rateWarning(240, 239.0))
    }
}
