package com.courtcommander.app

import com.courtcommander.court.CameraPose
import com.courtcommander.court.GrayFrame
import com.courtcommander.court.Sport
import com.courtcommander.court.Vec3
import org.junit.Assert.assertTrue
import org.junit.Test

class PaintMatchTest {
    private val w = 1920
    private val h = 1080
    private val cam = CameraPose.lookAt(Vec3(3.05, -3.0, 2.2), Vec3(3.05, 7.0, 0.0), w, h, 70.0)

    /** The empty court as the camera films it: white paint on a darker floor. */
    private fun paint(): GrayFrame {
        val px = ByteArray(w * h) { 70 }
        for (r in Sport.BADMINTON.lines) {
            var x = r.x0
            while (x <= r.x1) {
                var y = r.y0
                while (y <= r.y1) {
                    val q = cam.project(Vec3(x, y, 0.0))
                    val u = q.u.toInt()
                    val v = q.v.toInt()
                    if (u in 0 until w && v in 0 until h) px[v * w + u] = 220.toByte()
                    y += 0.01
                }
                x += 0.01
            }
        }
        return GrayFrame(w, h, px)
    }

    @Test
    fun aCourtOnThePaintPassesAndOneAcrossThePictureDoesNot() {
        val bg = paint()
        val turn = ViewTurn(0, w, h)
        assertTrue(paintMatchOf(cam, bg, turn) >= MIN_PAINT_MATCH)
        // The court drawn from beside it, standing across the picture as the wrong Side view circles made it.
        val wrong = CameraPose.lookAt(Vec3(-3.0, 6.7, 2.0), Vec3(4.0, 6.7, 0.0), w, h, 70.0)
        assertTrue(paintMatchOf(wrong, bg, turn) < MIN_PAINT_MATCH)
    }
}
