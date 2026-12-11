package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Golden cases from courtcmd/fit.py on tracks the Python detector found in
 * the rendered shots under samples/ (see GoldenFlights.kt). The camera is
 * rebuilt from the refined corners and the focal length the Python settled
 * on, so both sides fit the same pixels through the same camera.
 */
class FlightFitTest {
    private fun camera(g: GoldenFlight): CameraPose {
        val corners = (0 until 4).map { Pixel(g.corners[2 * it], g.corners[2 * it + 1]) }
        return CameraPose.fromCorners(corners, g.width, g.height, focalPx = g.focalPx)
    }

    private fun track(g: GoldenFlight) = ShuttleTrack(g.frames, g.u, g.v, g.fps)

    private fun fit(g: GoldenFlight) = FlightFit.fit(track(g), camera(g), g.vt, g.exposureS)

    @Test
    fun cameraMatchesPython() {
        for (g in Golden.flights) {
            val p = camera(g).position
            assertEquals(g.name, g.cameraPosition[0], p.x, 1e-6)
            assertEquals(g.name, g.cameraPosition[1], p.y, 1e-6)
            assertEquals(g.name, g.cameraPosition[2], p.z, 1e-6)
        }
    }

    @Test
    fun fitMatchesPython() {
        for (g in Golden.flights) {
            val f = fit(g)
            val call = classify(f.landingX, f.landingY, Mode.DOUBLES, f.landingCov)
            val miss = hypot(f.landingX - g.landing[0], f.landingY - g.landing[1])
            println(
                "%-28s landing (%.4f, %.4f) vs (%.4f, %.4f) diff %.4f mm; speed %.3f vs %.3f km/h; sigma %.3f vs %.3f cm; rms %.4f vs %.4f px"
                    .format(
                        g.name, f.landingX, f.landingY, g.landing[0], g.landing[1], miss * 1000,
                        f.firstSpeedKmh, g.firstSpeedKmh, call.sigmaM * 100, g.sigmaAcrossLine * 100, f.rmsPx, g.rmsPx,
                    ),
            )
            assertTrue("${g.name}: landing off by ${miss * 1000} mm", miss < 0.005)
            assertEquals(g.name, g.firstSpeedKmh, f.firstSpeedKmh, 0.02 * g.firstSpeedKmh)
            assertEquals(g.name, g.sigmaAcrossLine, call.sigmaM, 0.2 * g.sigmaAcrossLine)
            assertEquals(g.name, g.rmsPx, f.rmsPx, 0.05 * g.rmsPx)
            assertEquals(g.name, g.landingSpeed, f.landingSpeed, 0.02 * g.landingSpeed)
            assertEquals(g.name, g.verdict, call.verdict)
            assertEquals(g.name, g.trusted, FlightFit.isTrustworthy(f))
        }
    }

    @Test
    fun timing() {
        val g = Golden.flights
        g.forEach { fit(it) } // warm up the JIT
        for (case in g) {
            val start = System.nanoTime()
            val runs = 5
            repeat(runs) { fit(case) }
            val ms = (System.nanoTime() - start) / 1e6 / runs
            println("%-28s %d points: %.1f ms per fit (Python %.1f s)".format(case.name, case.frames.size, ms, case.pythonSeconds))
        }
    }

    @Test
    fun strayDetectionsAreDroppedAndRefitted() {
        val clean = fit(Golden.flights.single { it.name == "drop_mid_court" })
        val noisy = fit(Golden.flights.single { it.name == "drop_mid_court_outliers" })
        assertTrue(hypot(clean.landingX - noisy.landingX, clean.landingY - noisy.landingY) < 0.002)
        assertTrue(noisy.rmsPx < 1.0)
    }

    @Test
    fun callGatesOnTrustAndApproachCoverage() {
        val g = Golden.flights.single { it.name == "smash_just_wide" }
        val f = fit(g)
        assertEquals(Verdict.OUT, FlightFit.call(f, track(g), Mode.DOUBLES).verdict)
        // Keep only every third frame of the approach: the shuttle was lost too often.
        val keep = BooleanArray(g.frames.size) { it % 3 == 0 }
        val sparse = ShuttleTrack(
            g.frames.filterIndexed { i, _ -> keep[i] }.toIntArray(),
            g.u.filterIndexed { i, _ -> keep[i] }.toDoubleArray(),
            g.v.filterIndexed { i, _ -> keep[i] }.toDoubleArray(),
            g.fps,
        )
        assertTrue(FlightFit.approachCoverage(sparse) < FlightFit.MIN_APPROACH_COVERAGE)
        assertEquals(Verdict.NO_CALL, FlightFit.call(f, sparse, Mode.DOUBLES).verdict)
        assertFalse(FlightFit.isTrustworthy(f.copy(rmsPx = 4.0)))
    }

    @Test
    fun splitAtLandingCutsWhereTheShuttleStops() {
        // Then lying still for a tenth of a second, long enough to be a landing and not a pause.
        val frames = IntArray(32) { it }
        val u = DoubleArray(32) { if (it < 7) 100.0 + 10 * it else 160.0 + 0.2 * ((it - 6) % 2) }
        val v = DoubleArray(32) { 500.0 }
        val (flight, still) = FlightFit.splitAtLanding(ShuttleTrack(frames, u, v, 240.0))
        assertEquals(6, still)
        assertEquals(7, flight.size)
        assertTrue(abs(flight.u.last() - 160.0) < 1e-12)
    }

    @Test
    fun thePauseAtTheTopOfALobIsNotALanding() {
        // Seen from behind the court at 240 fps: rises, hangs still on screen for 10 frames, falls
        // away, then lands and lies there.
        val n = 230
        val frames = IntArray(n) { it }
        val v = DoubleArray(n) {
            when {
                it < 60 -> 600.0 - 5 * it
                it < 70 -> 300.0 + 0.1 * (it - 60)
                it < 150 -> 301.0 + 4 * (it - 70)
                else -> 621.0 + 0.2 * ((it % 2) - 0.5)
            }
        }
        val u = DoubleArray(n) { 900.0 }
        val (_, still) = FlightFit.splitAtLanding(ShuttleTrack(frames, u, v, 240.0))
        assertEquals(150, still)
    }

    @Test(expected = IllegalArgumentException::class)
    fun refusesShortTracks() {
        val g = Golden.flights.first()
        FlightFit.fit(ShuttleTrack(g.frames.copyOf(5), g.u.copyOf(5), g.v.copyOf(5), g.fps), camera(g))
    }
}
