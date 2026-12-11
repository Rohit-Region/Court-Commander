package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LineCheckTest {
    private val w = 1920
    private val h = 1080
    private val cam = CameraPose.lookAt(Vec3(3.05, -5.0, 1.8), Vec3(3.05, 6.7, 0.0), w, h, 70.0)

    /** An empty court: grey mat with the doubles sidelines painted white. */
    private fun emptyCourt(): GrayFrame {
        val px = ByteArray(w * h) { 70 }
        for (y in 0 until h) for (x in 0 until w) {
            val (fx, fy) = cam.imageToFloor(x + 0.5, y + 0.5)
            val onLine = fy in 0.0..13.4 && (fx in 0.0..0.04 || fx in 6.06..6.10)
            if (onLine) px[y * w + x] = 220.toByte()
        }
        return GrayFrame(w, h, px)
    }

    /** The same picture with a shuttle standing at floor point (x, y): a small bright block whose bottom touches it. */
    private fun withShuttle(empty: GrayFrame, x: Double, y: Double, brighten: Float = 1f): GrayFrame {
        val px = ByteArray(w * h) { i -> ((empty.pixels[i].toInt() and 0xFF) * brighten).toInt().coerceAtMost(255).toByte() }
        val base = cam.project(Vec3(x, y, 0.0))
        val bottom = base.v.toInt()
        for (yy in bottom - 14..bottom) for (xx in base.u.toInt() - 4..base.u.toInt() + 4) px[yy * w + xx] = 250.toByte()
        return GrayFrame(w, h, px)
    }

    @Test
    fun shuttleInsideTheSidelineIsIn() {
        val empty = emptyCourt()
        val r = LineCheck.find(empty, withShuttle(empty, 0.06, 3.0), cam)
        assertNotNull(r)
        assertEquals(Verdict.IN, r!!.call.verdict)
        assertEquals(0.06, r.call.marginM, 0.02)
    }

    @Test
    fun shuttleOnTheLineIsNeverOut() {
        // 2 cm inside the outer edge, standing on the line itself. At about 1 cm per pixel here the
        // honest answer is IN or TOO CLOSE; OUT would be a wrong call.
        val empty = emptyCourt()
        val r = LineCheck.find(empty, withShuttle(empty, 0.02, 3.0), cam)
        assertNotNull(r)
        assert(r!!.call.verdict == Verdict.IN || r.call.verdict == Verdict.TOO_CLOSE) { "got ${r.call.verdict}" }
        assertEquals(0.02, r.call.marginM, 0.02)
    }

    @Test
    fun shuttleOutsideIsOutAndExposureChangeIsIgnored() {
        val empty = emptyCourt()
        val r = LineCheck.find(empty, withShuttle(empty, -0.10, 4.0, brighten = 1.15f), cam)
        assertNotNull(r)
        assertEquals(Verdict.OUT, r!!.call.verdict)
        assertEquals(-0.10, r.call.marginM, 0.03)
    }

    @Test
    fun nothingPlacedMeansNoResult() {
        val empty = emptyCourt()
        assertNull(LineCheck.find(empty, empty, cam))
    }
}
