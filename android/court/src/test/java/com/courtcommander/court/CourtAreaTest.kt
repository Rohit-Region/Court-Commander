package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CourtAreaTest {
    private val sport = Sport.BADMINTON
    private val cam = CameraPose.lookAt(Vec3(3.05, -4.0, 1.7), Vec3(3.05, 7.0, 0.5), 1920, 1080, hfovDeg = 70.0)

    @Test
    fun theBoxHoldsTheWholeCourtAndAHighClear() {
        val box = CourtArea.box(cam, 1.5, 9.0)!!
        for ((x, y) in sport.outline) {
            val p = cam.project(Vec3(x, y, 0.0))
            if (p.u in 0.0..1920.0 && p.v in 0.0..1080.0) assertTrue(p.u >= box.x0 && p.u < box.x1 && p.v >= box.y0 && p.v < box.y1)
        }
        // A clear near its top over the far service line, where it is still in the picture.
        val clear = cam.project(Vec3(3.0, 11.0, 4.0))
        assertTrue(clear.v in 0.0..1080.0)
        assertTrue(clear.v >= box.y0 && clear.u in box.x0.toDouble()..box.x1.toDouble())
    }

    @Test
    fun fromBehindTheBaselineTheCourtFillsThePictureButAWideViewIsCut() {
        // A phone behind the baseline sees court in every part of the picture: nothing to cut.
        assertEquals(1920L * 1080, CourtArea.box(cam, 1.5, 3.0)!!.area)
        // Further back and higher, the court sits in the middle and the walls and roof are left out.
        val wide = CameraPose.lookAt(Vec3(3.05, -12.0, 4.0), Vec3(3.05, 6.7, 0.0), 1920, 1080, hfovDeg = 70.0)
        assertTrue(CourtArea.box(wide, 2.0, 3.0)!!.area < 1920L * 1080 * 3 / 4)
    }

    @Test
    fun aDetectorSearchingTheBoxStillFindsAShuttleInsideAndNothingOutside() {
        val w = 64
        val h = 48
        val d = YellowShuttleDetector(w, h)
        fun planes(atX: Int, atY: Int): Triple<ByteArray, ByteArray, ByteArray> {
            val y = ByteArray(w * h) { 60 }
            val u = ByteArray((w / 2) * (h / 2)) { 128.toByte() }
            val v = ByteArray((w / 2) * (h / 2)) { 128.toByte() }
            for (dy in 0..1) for (dx in 0..1) {
                val cx = atX / 2 + dx
                val cy = atY / 2 + dy
                y[(2 * cy) * w + 2 * cx] = 200.toByte()
                u[cy * (w / 2) + cx] = 80
                v[cy * (w / 2) + cx] = 120
            }
            return Triple(y, u, v)
        }
        d.searchOnly(CourtArea.Box(0, 0, 32, 48))
        val (y1, u1, v1) = planes(10, 20)
        assertEquals(1, d.detect(y1, u1, v1).size)
        val (y2, u2, v2) = planes(50, 20)
        assertEquals(0, d.detect(y2, u2, v2).size)
        d.searchOnly(null)
        assertEquals(1, d.detect(y2, u2, v2).size)
    }

    @Test
    fun aCameraStandingOnTheCourtSearchesEverything() {
        val onCourt = CameraPose.lookAt(Vec3(3.0, 3.0, 1.5), Vec3(3.0, 13.0, 0.0), 1920, 1080, hfovDeg = 70.0)
        assertNull(CourtArea.box(onCourt, 1.5, 9.0))
    }

    @Test
    fun onCourtMeansOnTheLinesOrWithinTheMargin() {
        assertTrue(CourtArea.onCourt(-1.0 to 5.0, 1.5))
        assertFalse(CourtArea.onCourt(-2.0 to 5.0, 1.5))
    }
}
