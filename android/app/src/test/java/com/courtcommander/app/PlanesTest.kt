package com.courtcommander.app

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class PlanesTest {
    /** The exact limited-range formula a video decoder uses, which the detector's limits are in. */
    private fun reference(px: IntArray, w: Int, h: Int): Triple<IntArray, IntArray, IntArray> {
        val cw = w / 2
        val luma = IntArray(w * h)
        val blue = IntArray(cw * (h / 2))
        val red = IntArray(cw * (h / 2))
        for (y in 0 until h / 2) for (x in 0 until cw) {
            var sb = 0.0
            var sr = 0.0
            for (dy in 0..1) for (dx in 0..1) {
                val i = (2 * y + dy) * w + 2 * x + dx
                val p = px[i]
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                val yy = 0.299 * r + 0.587 * g + 0.114 * b
                if (dx == 0 && dy == 0) luma[i] = (16 + yy * 219 / 255).toInt().coerceIn(0, 255)
                sb += (b - yy) * 224 / (1.772 * 255) + 128
                sr += (r - yy) * 224 / (1.402 * 255) + 128
            }
            blue[y * cw + x] = (sb / 4).toInt().coerceIn(0, 255)
            red[y * cw + x] = (sr / 4).toInt().coerceIn(0, 255)
        }
        return Triple(luma, blue, red)
    }

    @Test
    fun wholeNumberPlanesMatchTheExactFormulaWithinOneGreyLevel() {
        val w = 64
        val h = 48
        val rnd = Random(3)
        // Random colours, plus the shuttle yellow and floor browns the limits sit between.
        val samples = intArrayOf(0xFFE8E040.toInt(), 0xFFF0E858.toInt(), 0xFF9A6A3A.toInt(), 0xFF000000.toInt(), 0xFFFFFFFF.toInt())
        val px = IntArray(w * h) { if (it % 7 == 0) samples[it % samples.size] else (0xFF shl 24) or rnd.nextInt(0x1000000) }
        val (luma, blue, red) = reference(px, w, h)
        val fast = Planes(w, h).fromArgb(px)
        for (y in 0 until h / 2) for (x in 0 until w / 2) {
            val i = 2 * y * w + 2 * x
            val c = y * (w / 2) + x
            assertTrue("luma at $x,$y", abs((fast.luma[i].toInt() and 0xFF) - luma[i]) <= 1)
            assertTrue("blue at $x,$y", abs((fast.blue[c].toInt() and 0xFF) - blue[c]) <= 1)
            assertTrue("red at $x,$y", abs((fast.red[c].toInt() and 0xFF) - red[c]) <= 1)
        }
    }
}
