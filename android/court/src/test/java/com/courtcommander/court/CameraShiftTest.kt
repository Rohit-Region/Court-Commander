package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class CameraShiftTest {
    /** A textured hall picture, seen with the camera moved by ([dx], [dy]) pixels. */
    private fun hall(dx: Int, dy: Int, w: Int = 640, h: Int = 360): GrayFrame {
        val rnd = Random(5)
        val big = IntArray((w + 200) * (h + 200)) { rnd.nextInt(256) }
        // Smooth it a little so it has shapes rather than pure noise, as a real hall does.
        val bw = w + 200
        val px = ByteArray(w * h) { i ->
            val x = i % w + 100 + dx
            val y = i / w + 100 + dy
            var s = 0
            for (j in -2..2) for (k in -2..2) s += big[(y + j) * bw + x + k]
            (s / 25).toByte()
        }
        return GrayFrame(w, h, px)
    }

    @Test
    fun aStillCameraHasNotMoved() {
        assertEquals(0.0, CameraShift.between(hall(0, 0), hall(0, 0)), 1e-9)
    }

    @Test
    fun aMovedCameraIsMeasured() {
        val moved = CameraShift.between(hall(0, 0), hall(40, -20))
        assertEquals(Math.hypot(40.0, 20.0), moved, 6.0)
    }

    @Test
    fun theLargestMoveOverAVideoIsFound() {
        val samples = listOf(hall(0, 0), hall(4, 0), hall(-60, 8), hall(10, 2))
        assertTrue(CameraShift.largest(samples) > 50)
    }
}
