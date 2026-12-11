package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The golden flights with their last moments cut off, as if a player stepped
 * in front of the shuttle on its way down. The landing the full track gives is
 * the reference the prediction is held to.
 */
class HiddenLandingTest {
    private fun camera(g: GoldenFlight): CameraPose {
        val corners = (0 until 4).map { Pixel(g.corners[2 * it], g.corners[2 * it + 1]) }
        return CameraPose.fromCorners(corners, g.width, g.height, focalPx = g.focalPx)
    }

    /** The track without its last [hideS] seconds. */
    private fun hidden(g: GoldenFlight, hideS: Double): ShuttleTrack {
        val cut = g.frames.last() - (hideS * g.fps).toInt()
        val keep = g.frames.indices.filter { g.frames[it] <= cut }
        return ShuttleTrack(IntArray(keep.size) { g.frames[keep[it]] }, DoubleArray(keep.size) { g.u[keep[it]] }, DoubleArray(keep.size) { g.v[keep[it]] }, g.fps)
    }

    private val flights get() = Golden.flights.filter { !it.name.endsWith("_unrefined") }

    @Test
    fun predictionsStayInsideTheirErrorBarsAndNeverFlipTheCall() {
        var predicted = 0
        for (g in flights) {
            for (hideS in doubleArrayOf(0.04, 0.08, 0.15)) {
                val p = HiddenLanding.predict(hidden(g, hideS), camera(g), Mode.DOUBLES, g.vt, vtSigma = 0.3, exposureS = g.exposureS)
                if (p == null) {
                    println("%-26s hide %.2f s: refused".format(g.name, hideS))
                    continue
                }
                predicted++
                val c = p.flight.landingCov
                println(
                    "%-26s hide %.2f s: off x %.1f / y %.1f cm, sigma x %.1f / y %.1f cm, last seen %.2f m up, %s (seen: %s)"
                        .format(
                            g.name, hideS, (p.flight.landingX - g.landing[0]) * 100, (p.flight.landingY - g.landing[1]) * 100,
                            kotlin.math.sqrt(c.xx) * 100, kotlin.math.sqrt(c.yy) * 100, p.lastHeightM, p.call.verdict, g.verdict,
                        ),
                )
                // Each axis within two of its own sigmas: depth from one camera is far less certain than
                // position across the picture, and the error bar must say so.
                assertTrue("${g.name} hide $hideS: x off beyond 2 sigma", kotlin.math.abs(p.flight.landingX - g.landing[0]) <= 2 * kotlin.math.sqrt(c.xx))
                assertTrue("${g.name} hide $hideS: y off beyond 2 sigma", kotlin.math.abs(p.flight.landingY - g.landing[1]) <= 2 * kotlin.math.sqrt(c.yy))
                // Honest above all: a hidden landing may lose its call to TOO CLOSE, never swap IN for OUT.
                if (g.verdict == Verdict.IN) assertNotEquals(g.name, Verdict.OUT, p.call.verdict)
                if (g.verdict == Verdict.OUT) assertNotEquals(g.name, Verdict.IN, p.call.verdict)
                assertTrue(p.hiddenSeconds <= HiddenLanding.MAX_HIDDEN_S)
            }
        }
        assertTrue("no golden flight could be predicted at all", predicted > 0)
    }

    @Test
    fun aSloppierShuttleModelWidensTheErrorBar() {
        val g = flights.first { HiddenLanding.predict(hidden(it, 0.08), camera(it), Mode.DOUBLES, it.vt, 0.1, it.exposureS) != null }
        val measured = HiddenLanding.predict(hidden(g, 0.08), camera(g), Mode.DOUBLES, g.vt, vtSigma = 0.1, exposureS = g.exposureS)!!
        val typical = HiddenLanding.predict(hidden(g, 0.08), camera(g), Mode.DOUBLES, g.vt, vtSigma = 0.5, exposureS = g.exposureS)!!
        assertTrue(typical.call.sigmaM > measured.call.sigmaM)
    }

    @Test
    fun aShuttleLostWhileStillRisingIsNotPredicted() {
        // Only the first sixth of each flight: lost long before it came down.
        for (g in flights) {
            val n = g.frames.size / 6
            val early = ShuttleTrack(g.frames.copyOf(n), g.u.copyOf(n), g.v.copyOf(n), g.fps)
            assertNull(g.name, HiddenLanding.predict(early, camera(g), Mode.DOUBLES, g.vt, 0.3, g.exposureS))
        }
    }

    @Test
    fun theLastFlightStartsAtTheLastHit() {
        // Down and to the right for 40 frames, then a hit sends it up and to the left.
        val n = 80
        val u = DoubleArray(n) { if (it < 40) 100.0 + 10 * it else 500.0 - 8 * (it - 40) }
        val v = DoubleArray(n) { if (it < 40) 100.0 + 6 * it else 340.0 - 9 * (it - 40) }
        val last = HiddenLanding.lastFlight(ShuttleTrack(IntArray(n) { it }, u, v, 240.0))
        assertEquals(40.0, last.frames.first().toDouble(), 3.0)
        // A pause is the shuttle out of view, not a hit: the flight carries on across it.
        val frames = IntArray(n) { if (it < 40) it else it + 300 }
        val straight = DoubleArray(n) { 100.0 + 5 * it }
        assertEquals(0, HiddenLanding.lastFlight(ShuttleTrack(frames, straight, straight, 240.0)).frames.first())
    }
}
