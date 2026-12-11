package com.courtcommander.court

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class SnapOffPictureTest {
    private val sport = Sport.BADMINTON

    /** A court as [cam] sees it: painted lines bright on a mid-grey floor, a little noise. */
    private fun picture(cam: CameraPose): ByteArray {
        val rnd = Random(3)
        val w = cam.width
        val h = cam.height
        return ByteArray(w * h) { i ->
            val (x, y) = cam.imageToFloor((i % w).toDouble(), (i / w).toDouble())
            val onLine = sport.lines.any { r ->
                x in minOf(r.x0, r.x1)..maxOf(r.x0, r.x1) && y in minOf(r.y0, r.y1)..maxOf(r.y0, r.y1)
            }
            ((if (onLine) 215 else 105) + rnd.nextInt(-6, 7)).toByte()
        }
    }

    /** How far the court's drawn lines, where they are in the picture, sit from the true ones. */
    private fun linesOff(cam: CameraPose, corners: List<Pixel>): Double {
        val h = homographyFit(sport.outline, corners.map { it.u to it.v })
        var worst = 0.0
        for (line in sport.lines) for (k in 0..20) {
            val x = line.x0 + (line.x1 - line.x0) * k / 20
            val y = line.y0 + (line.y1 - line.y0) * k / 20
            val t = cam.project(Vec3(x, y, 0.0))
            if (t.u !in 0.0..cam.width.toDouble() || t.v !in 0.0..cam.height.toDouble()) continue
            val q = h * Vec3(x, y, 1.0)
            worst = maxOf(worst, Math.hypot(q.x / q.z - t.u, q.y / q.z - t.v))
        }
        return worst
    }

    private fun taps(truth: List<Pixel>, f: Double) =
        truth.mapIndexed { i, p -> Pixel(p.u + f * (if (i % 2 == 0) 25.0 else -20.0), p.v + f * (if (i < 2) 30.0 else -6.0)) }

    @Test
    fun circlesPlacedOutsideThePictureSnapOntoTheLinesThatAreInView() {
        // Close behind the near baseline and low: both near corners fall far below the picture.
        val cam = CameraPose.lookAt(Vec3(3.05, -1.2, 1.4), Vec3(3.05, 8.0, 0.0), 1280, 720, hfovDeg = 70.0)
        val truth = sport.outline.map { (x, y) -> cam.project(Vec3(x, y, 0.0)) }
        assertTrue("the near corners are out of view", truth.take(2).all { it.v > 720 })
        val pic = picture(cam)
        for (f in listOf(0.15, 0.3, 0.6)) {
            val t = taps(truth, f)
            val snapped = CourtRefine.refineCorners(1280, 720, pic, t)
            assertTrue("at $f: ${linesOff(cam, snapped)} px against ${linesOff(cam, t)}", linesOff(cam, snapped) < 0.6 * linesOff(cam, t))
        }
    }

    @Test
    fun aWholeCourtSnapNeverMakesTheLinesWorse() {
        val cam = CameraPose.lookAt(Vec3(3.05, -5.0, 3.0), Vec3(3.05, 6.7, 0.0), 1280, 720, hfovDeg = 70.0)
        val truth = sport.outline.map { (x, y) -> cam.project(Vec3(x, y, 0.0)) }
        val pic = picture(cam)
        for (f in listOf(0.15, 0.3, 0.6)) {
            val t = taps(truth, f)
            val snapped = CourtRefine.refineCorners(1280, 720, pic, t)
            assertTrue("at $f: ${linesOff(cam, snapped)} px against ${linesOff(cam, t)}", linesOff(cam, snapped) <= linesOff(cam, t) + 0.5)
        }
    }
}
