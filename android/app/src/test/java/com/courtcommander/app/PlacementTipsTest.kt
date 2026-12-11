package com.courtcommander.app

import com.courtcommander.court.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlacementTipsTest {
    @Test
    fun aHighCentredPhoneBehindTheBaselineOnAStraightLensNeedsNoTips() {
        assertTrue(placementTipsFor(Vec3(3.05, -3.0, 2.2), 0.0).isEmpty())
    }

    @Test
    fun aLowPhoneOnTheUltraWideIsToldToRiseAndToWipeTheLens() {
        val tips = placementTipsFor(Vec3(3.0, -1.4, 0.4), -0.46)
        assertEquals(3, tips.size)
        assertTrue(tips[0].startsWith("The phone is about 0.4 m up"))
        assertTrue(tips.any { "0.5x" in it })
        assertTrue(tips.last().startsWith("Wipe the lens"))
    }
}
