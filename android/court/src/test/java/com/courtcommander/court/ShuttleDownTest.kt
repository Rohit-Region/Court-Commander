package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ShuttleDownTest {
    private val fps = 30.0

    private fun spot(u: Double, v: Double) = Candidate(u, v, 20)

    /** A flight over frames [from]..[to], moving [du], [dv] pixels a picture, ending at [endU], [endV]. */
    private fun flight(from: Int, to: Int, endU: Double, endV: Double, du: Double, dv: Double): ShuttleTrack {
        val n = to - from + 1
        return ShuttleTrack(
            IntArray(n) { from + it },
            DoubleArray(n) { endU - du * (n - 1 - it) },
            DoubleArray(n) { endV - dv * (n - 1 - it) },
            fps,
        )
    }

    @Test
    fun aShuttleLyingWhereItsFlightCameDownIsDownOnce() {
        val d = ShuttleDown(fps, 1920)
        val f = flight(0, 20, 900.0, 700.0, 4.0, 12.0)
        var found: Pixel? = null
        var times = 0
        for (frame in 21..60) d.add(frame, listOf(spot(902.0, 701.0)), f)?.let { found = it; times++ }
        assertNotNull(found)
        assertEquals(900.0, found!!.u, 1e-9)
        assertEquals(1, times)
    }

    @Test
    fun itIsDownAfterAboutHalfASecondNotThreeSeconds() {
        val d = ShuttleDown(fps, 1920)
        val f = flight(0, 20, 900.0, 700.0, 4.0, 12.0)
        val at = (21..60).first { d.add(it, listOf(spot(900.0, 700.0)), f) != null }
        assert(at - 20 <= (ShuttleDown.REST_S * fps).toInt() + 2) { "down only at frame $at" }
    }

    @Test
    fun aShuttleHitAwayFromARacketIsNotDown() {
        val d = ShuttleDown(fps, 1920)
        // Rising up the picture into the racket, held there two pictures, then gone.
        val f = flight(0, 20, 900.0, 300.0, 3.0, -10.0)
        for (frame in 21..60) assertNull(d.add(frame, if (frame < 23) listOf(spot(900.0, 300.0)) else emptyList(), f))
    }

    @Test
    fun aFallingShuttleCaughtOnTheVolleyIsNotDown() {
        val d = ShuttleDown(fps, 1920)
        val f = flight(0, 20, 900.0, 700.0, 4.0, 12.0)
        // Seen there for three pictures only: it was hit on again.
        for (frame in 21..60) assertNull(d.add(frame, if (frame < 24) listOf(spot(900.0, 700.0)) else emptyList(), f))
    }

    @Test
    fun aSpareShuttleLyingAwayFromTheFlightIsNotDown() {
        val d = ShuttleDown(fps, 1920)
        val f = flight(0, 20, 900.0, 700.0, 4.0, 12.0)
        for (frame in 21..60) assertNull(d.add(frame, listOf(spot(100.0, 900.0)), f))
    }

    @Test
    fun aShuttleLyingOnAfterAHotPhoneSkipsPicturesIsStillDown() {
        val d = ShuttleDown(fps, 1920)
        val f = flight(0, 20, 900.0, 700.0, 4.0, 12.0)
        assertNotNull((21..60 step 3).firstNotNullOfOrNull { d.add(it, listOf(spot(900.0, 700.0)), f) })
    }
}
