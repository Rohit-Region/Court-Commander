package com.courtcommander.court

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Snapping on a picture with no court in it must never move a corner off the picture or far from the tap. */
class CourtRefineGuardTest {
    @Test
    fun noCourtInViewKeepsTheCornersNearTheTaps() {
        val w = 480
        val h = 270
        val rnd = Random(7)
        // Grass and gravel: texture everywhere, painted lines nowhere.
        val pixels = ByteArray(w * h) { (90 + rnd.nextInt(60)).toByte() }
        val taps = listOf(Pixel(20.0, 260.0), Pixel(460.0, 262.0), Pixel(330.0, 40.0), Pixel(150.0, 42.0))
        val out = CourtRefine.refineCorners(w, h, pixels, taps)
        val reach = 0.08 * kotlin.math.hypot(w.toDouble(), h.toDouble())
        out.forEachIndexed { i, p ->
            assertTrue("corner ${i + 1} left the picture: $p", p.u in 0.0..w.toDouble() && p.v in 0.0..h.toDouble())
            assertTrue("corner ${i + 1} jumped from its tap", kotlin.math.hypot(p.u - taps[i].u, p.v - taps[i].v) <= reach)
        }
    }
}
