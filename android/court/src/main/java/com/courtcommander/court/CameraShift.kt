package com.courtcommander.court

import kotlin.math.abs
import kotlin.math.hypot

/**
 * How far the picture moved between two frames of the same video, in pixels of the frames: a phone
 * held in the hand drifts and swings, one on a tripod does not. Court corners are placed on one
 * picture, so in a video where the picture moved they are wrong for the rest of it.
 *
 * Both frames are shrunk to about [SMALL_WIDTH] pixels across and slid over each other; the shift
 * where they differ least is the camera's move. Players moving change only part of the picture, and
 * the walls, net and lines decide it.
 */
object CameraShift {
    private const val SMALL_WIDTH = 160

    // First searched in a picture half as wide, this far each way (a sixth of its width covers a strong
    // swing), then refined this far round that in the full shrunk picture: far less work than one wide search.
    private const val COARSE_SHIFT = 13
    private const val FINE_SHIFT = 2

    fun between(a: GrayFrame, b: GrayFrame): Double {
        require(a.width == b.width && a.height == b.height) { "frames of one video" }
        val f = maxOf(1, a.width / SMALL_WIDTH)
        val w = a.width / f
        val h = a.height / f
        val sa = shrink(a, f)
        val sb = shrink(b, f)
        val (cx, cy) = search(halve(sa, w, h), halve(sb, w, h), w / 2, h / 2, 0, 0, COARSE_SHIFT)
        val (bx, by) = search(sa, sb, w, h, 2 * cx, 2 * cy, FINE_SHIFT)
        return hypot(bx.toDouble(), by.toDouble()) * f
    }

    /** The shift within [reach] of ([x0], [y0]) where the two pictures differ least. */
    private fun search(sa: IntArray, sb: IntArray, w: Int, h: Int, x0: Int, y0: Int, reach: Int): Pair<Int, Int> {
        var best = Double.MAX_VALUE
        var bx = x0
        var by = y0
        for (dy in y0 - reach..y0 + reach) for (dx in x0 - reach..x0 + reach) {
            var sum = 0L
            var n = 0
            for (y in maxOf(0, -dy) until minOf(h, h - dy)) {
                val ra = y * w
                val rb = (y + dy) * w
                for (x in maxOf(0, -dx) until minOf(w, w - dx)) {
                    sum += abs(sa[ra + x] - sb[rb + x + dx])
                    n++
                }
            }
            // Too little overlap to judge: a shift that slides most of the picture away.
            if (n < w * h / 3) continue
            val d = sum.toDouble() / n
            if (d < best) { best = d; bx = dx; by = dy }
        }
        return bx to by
    }

    private fun halve(p: IntArray, w: Int, h: Int): IntArray {
        val hw = w / 2
        val hh = h / 2
        return IntArray(hw * hh) { i ->
            val x = 2 * (i % hw)
            val y = 2 * (i / hw)
            (p[y * w + x] + p[y * w + x + 1] + p[(y + 1) * w + x] + p[(y + 1) * w + x + 1]) / 4
        }
    }

    /** The largest move between any sample and the first, the frame the court is placed on. */
    fun largest(samples: List<GrayFrame>): Double =
        if (samples.size < 2) 0.0 else samples.drop(1).maxOf { between(samples[0], it) }

    private fun shrink(g: GrayFrame, f: Int): IntArray {
        val w = g.width / f
        val h = g.height / f
        val out = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0
            for (j in 0 until f) for (i in 0 until f) s += g[x * f + i, y * f + j]
            out[y * w + x] = s / (f * f)
        }
        return out
    }
}
