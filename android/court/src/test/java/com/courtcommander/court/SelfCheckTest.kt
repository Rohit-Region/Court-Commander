package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Golden cases from courtcmd/selfcheck.py on synthetic drops (see GoldenDrops.kt):
 * the tracks the Python detector found, the camera rebuilt from the refined
 * corners and the focal length the Python settled on.
 */
class SelfCheckTest {
    private fun camera(g: GoldenDrop): CameraPose {
        val corners = (0 until 4).map { Pixel(g.corners[2 * it], g.corners[2 * it + 1]) }
        return CameraPose.fromCorners(corners, g.width, g.height, focalPx = g.focalPx)
    }

    private fun check(g: GoldenDrop) = SelfCheck.check(ShuttleTrack(g.frames, g.u, g.v, g.fps), camera(g))

    @Test
    fun matchesPython() {
        for (g in GoldenDrops.drops) {
            val k = check(g)
            val p = g.report
            println(
                "%-22s g %.4f vs %.4f; vt %.4f vs %.4f (true %.2f) +/- %.4f; fps %s vs %s; rms %.4f vs %.4f m"
                    .format(g.name, k.gMeasured, p.gMeasured, k.vt, p.vt, g.trueVt, k.vtSigma, k.fpsSuggested, p.fpsSuggested, k.rmsM, p.rmsM),
            )
            assertEquals(g.name, p.fpsUsed, k.fpsUsed, 0.0)
            assertEquals(g.name, p.gMeasured, k.gMeasured, 0.01 * p.gMeasured)
            assertEquals(g.name, p.vt, k.vt, 0.05)
            assertEquals(g.name, p.vtSigma, k.vtSigma, 0.2 * p.vtSigma)
            assertEquals(g.name, p.rmsM, k.rmsM, 1e-3)
            assertEquals(g.name, p.fpsSuggested, k.fpsSuggested)
            assertEquals(g.name, p.ok, k.ok)
            assertEquals(g.name, p.message, k.message)
        }
    }

    @Test
    fun confirmsTheRightFrameRate() {
        val g = GoldenDrops.drops.first { it.name == "drop_240" }
        val r = check(g)
        assertTrue(r.message, r.ok)
        assertNull(r.fpsSuggested)
        assertEquals(Physics.G, r.gMeasured, 0.05 * Physics.G)
        assertEquals(g.trueVt, r.vt, 0.3)
    }

    @Test
    fun flagsAClipSavedWithTheWrongFrameRate() {
        val g = GoldenDrops.drops.first { it.name == "drop_240_saved_as_30" }
        val r = check(g)
        assertFalse(r.ok)
        assertNotNull(r.fpsSuggested)
        assertEquals(g.trueFps, r.fpsSuggested!!, 0.0)
        assertEquals(g.trueVt, r.vt, 0.3)
    }

    @Test
    fun restIsFoundFromTheEndNotTheHold() {
        // Held still, falling, then lying still: the cut is at the first resting frame.
        val v = doubleArrayOf(100.0, 100.0, 100.0, 100.0, 100.0, 110.0, 130.0, 160.0, 200.0, 200.0, 200.0, 200.0, 200.0, 200.0)
        val track = ShuttleTrack(IntArray(v.size) { it }, DoubleArray(v.size) { 500.0 }, v, 240.0)
        val flight = SelfCheck.untilRest(track)!!
        assertEquals(8, flight.frames.last())
        assertNull(SelfCheck.untilRest(ShuttleTrack(track.frames.copyOf(10), track.u.copyOf(10), v.copyOf(10), 240.0)))
    }

    @Test
    fun fallDistanceMatchesTheSimulation() {
        for (t in doubleArrayOf(0.05, 0.3, 0.9, 3.0)) {
            val z = Physics.simulate(Vec3(0.0, 0.0, 50.0), Vec3(0.0, 0.0, 0.0), doubleArrayOf(t), 6.5)[0].position.z
            assertEquals(50 - z, SelfCheck.fallDistance(t, 6.5), 1e-6)
        }
    }
}
