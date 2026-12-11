package com.courtcommander.app

import com.courtcommander.court.CameraPose
import com.courtcommander.court.GrayFrame
import com.courtcommander.court.Pixel
import com.courtcommander.court.Sport
import com.courtcommander.court.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.abs

/**
 * A court seen from behind the baseline, painted into a dark empty-court picture: corners saved a
 * quarter turn out (as on 8 Dec, filmed level but saved as if the phone were turned) are set right
 * on the paint; corners already right are left alone.
 */
class TurnedOntoPaintTest {
    private val w = 960
    private val h = 540

    private fun picture(cam: CameraPose): GrayFrame {
        val px = ByteArray(w * h) { 40 }
        for (line in Sport.BADMINTON.lines) {
            for (k in 0..400) {
                val t = k / 400.0
                val p = cam.project(Vec3(line.x0 + (line.x1 - line.x0) * t, line.y0 + (line.y1 - line.y0) * t, 0.0))
                val u = p.u.toInt()
                val v = p.v.toInt()
                for (dv in -1..1) for (du in -1..1) if (u + du in 0 until w && v + dv in 0 until h) px[(v + dv) * w + u + du] = 220.toByte()
            }
        }
        return GrayFrame(w, h, px)
    }

    private val truth = listOf(Pixel(130.0, 500.0), Pixel(830.0, 500.0), Pixel(620.0, 150.0), Pixel(340.0, 150.0))

    @Test
    fun aCourtSavedAQuarterTurnOutIsSetRight() {
        val cam = CameraPose.fromCorners(truth, w, h, 700.0)
        val bg = picture(cam)
        // Saved as if turned: the right corners a quarter turn the other way in the picture.
        val saved = truth.map { p -> Pixel(p.v / h * w, (1 - p.u / w) * h) }
        val fixed = turnedOntoPaint(saved, bg, w, h, 700.0, 0.0, current = 0.0)
        assertNotNull(fixed)
        fixed!!.first.zip(truth).forEach { (a, b) -> assertEquals(0.0, abs(a.u - b.u) + abs(a.v - b.v), 2.0) }
    }

    @Test
    fun aCourtAlreadyOnThePaintIsLeftAlone() {
        val cam = CameraPose.fromCorners(truth, w, h, 700.0)
        val bg = picture(cam)
        val asSet = paintMatchOf(cam, bg, ViewTurn(0, w, h))
        assertNull(turnedOntoPaint(truth, bg, w, h, 700.0, 0.0, current = asSet))
    }

    /** The far circles put on the net instead of the far baseline: the court stretched to full length is found. */
    @Test
    fun farCirclesOnTheNetAreStretchedToTheBaseline() {
        val cam = CameraPose.fromCorners(truth, w, h, 700.0)
        val bg = picture(cam)
        val s = Sport.BADMINTON
        val atNet = listOf(0.0 to 0.0, s.width to 0.0, s.width to s.netY, 0.0 to s.netY).map { (x, y) -> cam.project(Vec3(x, y, 0.0)) }
        val fixed = turnedOntoPaint(atNet, bg, w, h, 700.0, 0.0, current = 0.0)
        assertNotNull(fixed)
        // The painted court's corners: where the camera that painted it puts them.
        val painted = s.outline.map { (x, y) -> cam.project(Vec3(x, y, 0.0)) }
        fixed!!.first.zip(painted).forEach { (a, b) -> assertEquals(0.0, abs(a.u - b.u) + abs(a.v - b.v), 3.0) }
    }
}
