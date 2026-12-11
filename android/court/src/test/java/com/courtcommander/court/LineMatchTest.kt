package com.courtcommander.court

import org.junit.Assert.assertTrue
import org.junit.Test

class LineMatchTest {
    private val w = 1280
    private val h = 720
    private val cam = CameraPose.lookAt(Vec3(3.05, -3.0, 2.5), Vec3(3.05, 6.7, 0.0), w, h, 70.0)

    /** A dark floor with the court's lines painted white where [paint] puts them. */
    private fun picture(paint: (Pixel) -> Pixel): IntArray {
        val px = IntArray(w * h) { 60 }
        for (r in Sport.BADMINTON.lines) {
            for (i in 0..400) for (j in 0..4) {
                val t = i / 400.0
                val s = j / 4.0
                val q = paint(cam.project(Vec3(r.x0 + t * (r.x1 - r.x0) * (if (r.x1 - r.x0 >= r.y1 - r.y0) 1.0 else s), r.y0 + (if (r.x1 - r.x0 >= r.y1 - r.y0) s else t) * (r.y1 - r.y0), 0.0)))
                val u = q.u.toInt()
                val v = q.v.toInt()
                for (du in -1..1) for (dv in -1..1) if (u + du in 0 until w && v + dv in 0 until h) px[(v + dv) * w + u + du] = 230
            }
        }
        return px
    }

    @Test
    fun theReadingThatPutsLinesWhereTheCourtSaysWins() {
        val right = picture { it }
        // The same court mirrored: what a picture read the wrong way round shows.
        val wrong = picture { Pixel(w - 1 - it.u, h - 1 - it.v) }
        val good = LineMatch.contrast(w, h, cam, 1.0, { x, y -> right[y * w + x] })
        val bad = LineMatch.contrast(w, h, cam, 1.0, { x, y -> wrong[y * w + x] })
        assertTrue("good $good bad $bad", good > 50 && good > bad + 40)
    }

    /** [px] with a mottled floor and a few bright one-sided edges, as a hall floor with players on it. */
    private fun busy(px: IntArray): IntArray {
        val rnd = java.util.Random(7)
        val out = px.copyOf()
        for (i in out.indices) if (out[i] < 200) out[i] = (out[i] + rnd.nextInt(25) - 12).coerceIn(0, 255)
        // Bright blocks: shirts and shoes, light on one side of their edge only.
        repeat(12) {
            val x0 = rnd.nextInt(w - 60); val y0 = rnd.nextInt(h - 120)
            for (y in y0 until y0 + 120) for (x in x0 until x0 + 60) out[y * w + x] = 200
        }
        return out
    }

    private fun onPaint(c: CameraPose, px: IntArray) = LineMatch.onPaint(w, h, c, 1.0, { x, y -> px[y * w + x] })

    @Test
    fun aCourtOnThePaintScoresAndOneElsewhereDoesNot() {
        val px = busy(picture { it })
        assertTrue(onPaint(cam, px) >= 0.3)
        // Drawn from beside the court, across the picture, as wrong circles draw it.
        val across = CameraPose.lookAt(Vec3(-3.0, 6.7, 2.0), Vec3(4.0, 6.7, 0.0), w, h, 70.0)
        assertTrue(onPaint(across, px) < 0.05)
    }

    @Test
    fun aLensBendOfAFewPixelsStillCountsAsOnThePaint() {
        // Long lines bowed by up to 4 pixels at this size, about 6 at 1080p.
        val px = busy(picture { p -> Pixel(p.u, p.v + 4.0 * kotlin.math.sin(kotlin.math.PI * p.u / w)) })
        assertTrue(onPaint(cam, px) >= 0.2)
    }

    @Test
    fun aCourtWellOffThePaintDoesNot() {
        // The paint lies 25 pixels lower than the court is drawn: about 40 at 1080p.
        val px = busy(picture { p -> Pixel(p.u, p.v + 25.0) })
        assertTrue(onPaint(cam, px) < 0.05)
    }
}
