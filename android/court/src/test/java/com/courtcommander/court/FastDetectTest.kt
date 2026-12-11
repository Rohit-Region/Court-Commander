package com.courtcommander.court

import com.courtcommander.court.DetectFixtures.int
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Random

/**
 * The tiled, threaded detector must give exactly what the plain full-frame
 * computation gives: same candidates to the last bit, same noise.
 */
class FastDetectTest {
    private fun assertSame(label: String, ref: ReferenceDetector, fast: ShuttleDetector, frame: GrayFrame) {
        val want = ref.detect(frame)
        val got = fast.detect(frame)
        assertEquals("$label candidates", want, got)
        assertEquals("$label noise", ref.lastNoise, fast.lastNoise, 0.0)
    }

    @Test
    fun everyStoredFrameMatchesTheFullComputation() {
        for (c in DetectFixtures.cases.filter { (it["stored"] as List<*>).isNotEmpty() }) {
            val bg = DetectFixtures.background(c)
            val ref = ReferenceDetector(bg)
            val one = ShuttleDetector(bg)
            val many = ShuttleDetector(bg, threads = 4)
            for ((index, frame) in DetectFixtures.frames(c)) {
                assertSame("${c["name"]} frame $index", ref, one, frame)
                assertEquals("${c["name"]} frame $index threaded", one.detect(frame), many.detect(frame))
            }
        }
    }

    /**
     * Blobs on tile corners and frame edges, deep noise, rows too dark to use
     * and odd sizes, where a tiling or border slip would show.
     */
    @Test
    fun syntheticEdgeCasesMatchTheFullComputation() {
        val rnd = Random(7)
        for ((w, h) in listOf(97 to 61, 160 to 120, 333 to 257)) {
            val bgPx = ByteArray(w * h) { (40 + rnd.nextInt(180)).toByte() }
            for (i in 0 until w * h step 7) bgPx[i] = rnd.nextInt(20).toByte()
            val bg = GrayFrame(w, h, bgPx)
            val ref = ReferenceDetector(bg)
            val fast = ShuttleDetector(bg, threads = 3)
            repeat(12) { n ->
                val gain = 0.6 + rnd.nextDouble()
                val noise = if (n % 3 == 0) 15.0 else 2.0
                val px = ByteArray(w * h) { i ->
                    val r = i / w
                    val rowGain = if (n % 4 == 1 && r in h / 3 until h / 3 + 9) 0.05 else gain
                    ((bgPx[i].toInt() and 0xFF) * rowGain + rnd.nextGaussian() * noise).toInt().coerceIn(0, 255).toByte()
                }
                val spots = listOf(0 to 0, w - 1 to h - 1, 0 to h - 1, w - 1 to 0, 15 to 15, 16 to 16, 31 to 47, w / 2 to h / 2) +
                    List(6) { rnd.nextInt(w) to rnd.nextInt(h) }
                for ((x, y) in spots) {
                    val rad = 1 + rnd.nextInt(4)
                    for (yy in y - rad..y + rad) for (xx in x - rad..x + rad) {
                        if (xx in 0 until w && yy in 0 until h) px[yy * w + xx] = (200 + rnd.nextInt(56)).toByte()
                    }
                }
                assertSame("${w}x$h frame $n", ref, fast, GrayFrame(w, h, px))
            }
        }
    }

    @Test
    fun backgroundMatchesThePerPixelMedian() {
        val c = DetectFixtures.case("smash_on_sideline")
        val idx = Lighting.backgroundSampleIndices(c.int("frame_count")).toSet()
        val samples = DetectFixtures.frames(c).filter { it.first in idx }.map { it.second }.toList()
        val want = ReferenceDetector.background(samples).pixels
        assertArrayEquals(want, Lighting.background(samples).pixels)
        assertArrayEquals(want, Lighting.background(samples, threads = 4).pixels)
        // Short clips give fewer, and even numbers of, samples.
        for (n in listOf(1, 2, 7, 24)) {
            val few = samples.take(n)
            assertArrayEquals("$n samples", ReferenceDetector.background(few).pixels, Lighting.background(few, threads = 3).pixels)
        }
    }

    @Test
    fun medianNetworkFindsTheMiddle() {
        val rnd = Random(3)
        for (n in 1..40) {
            val net = Lighting.medianNetwork(n)
            repeat(200) {
                val v = FloatArray(n) { if (rnd.nextBoolean()) rnd.nextInt(5).toFloat() else rnd.nextFloat() * 10 }
                val sorted = v.sortedArray()
                for (e in net.indices step 2) {
                    val a = net[e]
                    val b = net[e + 1]
                    val lo = minOf(v[a], v[b])
                    v[b] = maxOf(v[a], v[b])
                    v[a] = lo
                }
                assertEquals("n $n", sorted[n / 2], v[n / 2])
                if (n % 2 == 0) assertEquals("n $n", sorted[n / 2 - 1], v[n / 2 - 1])
            }
        }
    }

    @Test
    fun bigMedianMatchesQuickselect() {
        val rnd = Random(5)
        val big = BigMedian(20000)
        val shared = BigMedian(20000, Workers(3))
        for (n in listOf(1, 2, 3, 4, 5, 100, 101, 4999, 5000, 19999, 20000)) {
            repeat(30) { t ->
                val a = FloatArray(n) {
                    when (t % 3) {
                        0 -> rnd.nextGaussian().toFloat()
                        1 -> (rnd.nextInt(7) - 3).toFloat()
                        else -> if (rnd.nextBoolean()) 1e-30f * rnd.nextInt(3) else -rnd.nextFloat() * 1e6f
                    }
                }
                val want = Lighting.median(a.copyOf(), n)
                assertEquals("n $n", want, big.median(a, n), 0f)
                assertEquals("n $n threaded", want, shared.median(a, n), 0f)
            }
        }
    }
}
