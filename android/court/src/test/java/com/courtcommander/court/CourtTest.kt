package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Test

/** Same cases as tests/test_core.py, so the Kotlin port and the Python reference agree. */
class CourtTest {
    private fun sq(cm: Double) = (cm / 100) * (cm / 100)

    @Test
    fun shuttleOnTheLineIsIn() {
        assertEquals(Verdict.IN, classify(0.0, 3.0, Mode.DOUBLES, Covariance2.ZERO).verdict)
    }

    @Test
    fun singlesUsesInnerSideline() {
        val x = 0.30 // inside doubles width, outside singles
        assertEquals(Verdict.IN, classify(x, 3.0, Mode.DOUBLES, Covariance2.ZERO).verdict)
        assertEquals(Verdict.OUT, classify(x, 3.0, Mode.SINGLES, Covariance2.ZERO).verdict)
    }

    @Test
    fun refusesCallWithinTwoSigma() {
        val cov = Covariance2(sq(1.0), 0.0, sq(1.0))
        assertEquals(Verdict.TOO_CLOSE, classify(-0.015, 3.0, Mode.DOUBLES, cov).verdict)
        assertEquals(Verdict.OUT, classify(-0.03, 3.0, Mode.DOUBLES, cov).verdict)
    }

    @Test
    fun onlyUncertaintyAcrossTheLineMatters() {
        // Huge error along the sideline (y), tiny across it (x): still a confident call.
        val cov = Covariance2(sq(0.2), 0.0, sq(50.0))
        assertEquals(Verdict.OUT, classify(-0.02, 3.0, Mode.DOUBLES, cov).verdict)
    }

    @Test
    fun baselineMarginAndSigmaAreReported() {
        val call = classify(3.0, 13.45, Mode.DOUBLES, Covariance2(sq(1.0), 0.0, sq(1.0)))
        assertEquals(Verdict.OUT, call.verdict)
        assertEquals(-0.05, call.marginM, 1e-9)
        assertEquals(0.01, call.sigmaM, 1e-9)
    }
}
