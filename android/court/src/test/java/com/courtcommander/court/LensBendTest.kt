package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class LensBendTest {
    private val w = 1920
    private val h = 1080

    @Test
    fun straighteningUndoesBending() {
        // Pincushion bend reaches only so far out (a straight radius of 1 / (2 sqrt k) half-diagonals),
        // so the point far outside the picture is checked under barrel bend alone.
        for (k in listOf(-0.6, -0.3, 0.0, 0.2)) for (p in listOf(Pixel(0.0, 0.0), Pixel(1919.0, 540.0), Pixel(300.0, 900.0), Pixel(-800.0, 1500.0))) {
            if (k > 0 && p.u < 0) continue
            val back = LensBend.straighten(LensBend.bend(p, k, w, h), k, w, h)
            assertEquals("k=$k u", p.u, back.u, 1e-6)
            assertEquals("k=$k v", p.v, back.v, 1e-6)
        }
    }

    @Test
    fun barrelBendPullsTheEdgesInAndLeavesTheCentre() {
        val centre = Pixel(960.0, 540.0)
        assertEquals(centre, LensBend.bend(centre, -0.3, w, h))
        val corner = LensBend.bend(Pixel(0.0, 0.0), -0.3, w, h)
        assertTrue(corner.u > 0 && corner.v > 0)
    }

    // Close behind the baseline, so the court reaches the picture's edges, where a wide lens bends most.
    private val straightCam = CameraPose.lookAt(Vec3(3.05, -0.8, 2.2), Vec3(3.05, 6.0, 0.0), w, h, 100.0)

    @Test
    fun aBentCameraReadsBackTheFloorItDraws() {
        val cam = straightCam.withBend(-0.35)
        for ((x, y) in listOf(0.0 to 0.0, 6.1 to 0.0, 3.05 to 6.7, 0.5 to 12.0)) {
            val p = cam.project(Vec3(x, y, 0.0))
            val (fx, fy) = cam.imageToFloor(p.u, p.v)
            assertEquals(x, fx, 1e-6)
            assertEquals(y, fy, 1e-6)
            val toPoint = (Vec3(x, y, 0.0) - cam.position).normalized()
            assertEquals(1.0, cam.ray(p.u, p.v) dot toPoint, 1e-9)
        }
    }

    @Test
    fun cornersFromABentPictureGiveBackTheCamera() {
        val cam = straightCam.withBend(-0.35)
        val corners = Court.outline.map { (x, y) -> cam.project(Vec3(x, y, 0.0)) }
        val solved = CameraPose.fromCorners(corners, w, h, null, null, -0.35)
        assertEquals(0.0, (solved.position - cam.position).norm(), 1e-6)
        assertEquals(cam.focalPx, solved.focalPx, 1e-6)
    }

    /** Painted court lines, 5 cm wide, bright on a dark floor, as [cam] sees them. */
    private fun picture(cam: CameraPose, sport: Sport = Sport.BADMINTON): ByteArray {
        val px = ByteArray(w * h) { 60 }
        for (line in sport.lines) {
            var x = minOf(line.x0, line.x1)
            while (x <= maxOf(line.x0, line.x1)) {
                var y = minOf(line.y0, line.y1)
                while (y <= maxOf(line.y0, line.y1)) {
                    if (cam.depth(Vec3(x, y, 0.0)) > 0.3) {
                        val p = cam.project(Vec3(x, y, 0.0))
                        val u = p.u.toInt()
                        val v = p.v.toInt()
                        if (u in 0 until w && v in 0 until h) px[v * w + u] = 220.toByte()
                    }
                    y += 0.01
                }
                x += 0.01
            }
        }
        return px
    }

    @Test
    fun snappingFindsTheLensBendFromTheLines() {
        val k = -0.3
        val cam = straightCam.withBend(k)
        val px = picture(cam)
        // Circles placed on the corners as the bent picture shows them, a few pixels off, as a hand puts them.
        val taps = Court.outline.mapIndexed { i, (x, y) -> cam.project(Vec3(x, y, 0.0)).let { Pixel(it.u + 4.0 * (i % 2 * 2 - 1), it.v + 3.0) } }
        val straightScore = LineSnap.onPaint(taps, w, h, px)
        val fit = CourtRefine.refineBent(w, h, px, taps)
        assertNotNull(straightScore)
        assertEquals(k, fit.bend, 0.03)
        val truth = Court.outline.map { (x, y) -> cam.project(Vec3(x, y, 0.0)) }
        // Corners in view land on the true ones; one way out of the picture swings more for the same lines.
        fit.corners.zip(truth).filter { (_, t) -> t.u in 0.0..w.toDouble() && t.v in 0.0..h.toDouble() }.forEach { (f, t) ->
            assertTrue("corner off by ${hypot(f.u - t.u, f.v - t.v)} px", hypot(f.u - t.u, f.v - t.v) < 4.0)
        }
        assertTrue(abs(LineSnap.onPaint(fit.corners, w, h, px, bend = fit.bend)!!) > straightScore!!)
    }

    @Test
    fun aStraightLensKeepsNoBend() {
        val px = picture(straightCam)
        val taps = Court.outline.map { (x, y) -> straightCam.project(Vec3(x, y, 0.0)) }
        assertEquals(0.0, CourtRefine.refineBent(w, h, px, taps).bend, 0.02)
    }

    @Test
    fun aSnapNeverBendsTheCourtTheWrongWay() {
        // Paint as a pincushion lens would show it: no phone lens does, so the fit must not follow it.
        val cam = straightCam.withBend(0.2)
        val px = picture(cam)
        val taps = Court.outline.map { (x, y) -> cam.project(Vec3(x, y, 0.0)) }
        assertTrue(CourtRefine.refineBent(w, h, px, taps).bend <= 0.0)
    }
}
