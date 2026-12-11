package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Test

class AccuracyTestTest {
    @Test
    fun aCorkOnThePaintIsSpotOnAndOneCalledOutsideIsOffByItsMargin() {
        val checks = listOf(
            AccuracyTest.Check("BASELINE", 1.5, "IN"),
            AccuracyTest.Check("SIDELINE", -2.0, "OUT"),
            AccuracyTest.Check("CENTRE", 6.5, "IN"),
        )
        assertEquals(listOf(0.0, 2.0, 2.5), checks.map { AccuracyTest.offCm(it) })
        val s = AccuracyTest.summary(checks)!!
        assertEquals(3, s.checks)
        assertEquals(2, s.calledIn)
        assertEquals(1.5, s.meanOffCm, 1e-9)
        assertEquals("CENTRE", s.worstLine)
    }

    @Test
    fun checksSurviveBeingKept() {
        val checks = listOf(AccuracyTest.Check("BASELINE", 1.25, "IN"), AccuracyTest.Check("SIDELINE", -0.5, "TOO CLOSE"))
        assertEquals(checks, AccuracyTest.decode(AccuracyTest.encode(checks)))
        assertEquals(emptyList<AccuracyTest.Check>(), AccuracyTest.decode(null))
    }
}
