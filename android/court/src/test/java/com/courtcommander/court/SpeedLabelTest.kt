package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The golden flights were filmed from the hit at 240 fps (see GoldenFlights.kt).
 * Expected labels are what speed_label in courtcmd/pipeline.py gives for the
 * same fits and tracks.
 */
class SpeedLabelTest {
    private val fits = Golden.flights.associate { g ->
        val corners = (0 until 4).map { Pixel(g.corners[2 * it], g.corners[2 * it + 1]) }
        val cam = CameraPose.fromCorners(corners, g.width, g.height, focalPx = g.focalPx)
        g.name to FlightFit.fit(ShuttleTrack(g.frames, g.u, g.v, g.fps), cam, g.vt, g.exposureS)
    }

    private fun label(g: GoldenFlight, frames: IntArray = g.frames, u: DoubleArray = g.u, v: DoubleArray = g.v, fps: Double = g.fps) =
        SpeedLabel.confidence(fits.getValue(g.name), ShuttleTrack(frames, u, v, fps), g.width, g.height, g.vt)

    @Test
    fun flightsFilmedFromTheHitAreExact() {
        for (g in Golden.flights) assertEquals(g.name, SpeedConfidence.EXACT, label(g))
    }

    @Test
    fun slowerFrameRatesLeaveMoreSpeedUnseen() {
        // At 120 fps a 300 km/h smash can lose about 16% before the first frame; a clear or drop under 10%.
        for (g in Golden.flights) {
            val expected = if (g.name.startsWith("smash")) SpeedConfidence.APPROXIMATE else SpeedConfidence.EXACT
            assertEquals(g.name, expected, label(g, fps = 120.0))
            assertEquals(g.name, SpeedConfidence.APPROXIMATE, label(g, fps = 24.0))
        }
    }

    @Test
    fun hitOutOfViewGivesALowerBound() {
        for (g in Golden.flights) {
            val fromClipStart = IntArray(g.frames.size) { g.frames[it] - g.frames[0] }
            assertEquals(g.name, SpeedConfidence.AT_LEAST, label(g, frames = fromClipStart))
            val shift = g.v[0] - 2.0
            val atTopEdge = DoubleArray(g.v.size) { g.v[it] - shift }
            assertEquals(g.name, SpeedConfidence.AT_LEAST, label(g, v = atTopEdge))
        }
    }

    @Test
    fun raggedFitIsApproximate() {
        val g = Golden.flights.first()
        val ragged = fits.getValue(g.name).copy(rmsPx = 2.5)
        assertEquals(
            SpeedConfidence.APPROXIMATE,
            SpeedLabel.confidence(ragged, ShuttleTrack(g.frames, g.u, g.v, g.fps), g.width, g.height, g.vt),
        )
    }

    @Test
    fun formatsWithTheConfidenceMark() {
        assertEquals("212 km/h", formatSpeed(212.4, SpeedConfidence.EXACT))
        assertEquals("~212 km/h", formatSpeed(211.6, SpeedConfidence.APPROXIMATE))
        assertEquals("≥212 km/h", formatSpeed(212.0, SpeedConfidence.AT_LEAST))
        assertEquals("~132 mph", formatSpeed(132.0, SpeedConfidence.APPROXIMATE, "mph"))
    }
}
