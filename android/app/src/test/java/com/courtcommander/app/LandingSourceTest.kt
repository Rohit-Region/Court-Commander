package com.courtcommander.app

import org.junit.Assert.assertEquals
import org.junit.Test

class LandingSourceTest {
    private fun call(hidden: Boolean) = RallyCall(1, "OUT", -30.0, 6.0, null, 0.0, landingHidden = hidden)

    @Test
    fun aSeenLandingSaysSo() = assertEquals("SEEN", call(false).landingSource)

    @Test
    fun aPredictedLandingGivesTheRangeItWasJudgedOn() = assertEquals("PREDICTED ±12 CM", call(true).landingSource)
}
