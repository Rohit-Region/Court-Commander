package com.courtcommander.court

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.hypot

/**
 * Searching near the predicted shuttle, and measuring several frames at once,
 * must give the tracker exactly what a whole-frame search of each frame in
 * turn gives it; reading decoder luma directly must give what converting it
 * first gives.
 */
class FollowTest {
    private val stored = DetectFixtures.cases.filter { (it["stored"] as List<*>).isNotEmpty() }

    /** Every candidate within radius is found, and nothing [ShuttleDetector.detect] would not find, in its order. */
    private fun assertNearIsPartOfWhole(label: String, whole: List<Candidate>, near: List<Candidate>, u: Double, v: Double, radius: Double) {
        for (c in whole) if (hypot(c.u - u, c.v - v) <= radius) assertTrue("$label misses $c", c in near)
        var at = -1
        for (c in near) {
            val i = whole.indexOf(c)
            assertTrue("$label: $c is not a whole-frame candidate", i > at)
            at = i
        }
    }

    @Test
    fun nearSearchFindsTheWholeFrameCandidates() {
        val rnd = Random(11)
        for (c in stored) {
            val whole = ShuttleDetector(DetectFixtures.background(c), threads = 3)
            val near = ShuttleDetector(DetectFixtures.background(c), threads = 2)
            for ((index, frame) in DetectFixtures.frames(c)) {
                val all = whole.detect(frame)
                // Around every candidate (the shuttle being followed) and at random spots, off the frame too.
                val spots = all.map { it.u + rnd.nextGaussian() * 20 to it.v + rnd.nextGaussian() * 20 } +
                    List(4) { rnd.nextDouble() * (frame.width + 200) - 100 to rnd.nextDouble() * (frame.height + 200) - 100 }
                for ((u, v) in spots) {
                    for (radius in listOf(1.0, 60.0, 120.0, 240.0)) {
                        assertNearIsPartOfWhole("${c["name"]} frame $index at ($u, $v) r $radius", all, near.detectNear(frame, u, v, radius), u, v, radius)
                        assertEquals(whole.lastNoise, near.lastNoise, 0.0)
                    }
                }
            }
        }
    }

    /** Dark rows, deep noise, and big blobs running out of the window, where a slip in the windowed labelling would show. */
    @Test
    fun nearSearchMatchesOnSyntheticEdgeCases() {
        val rnd = Random(13)
        val w = 640
        val h = 480
        val bgPx = ByteArray(w * h) { (40 + rnd.nextInt(180)).toByte() }
        for (i in 0 until w * h step 7) bgPx[i] = rnd.nextInt(20).toByte()
        val detector = ShuttleDetector(GrayFrame(w, h, bgPx), threads = 2)
        repeat(30) { n ->
            val gain = 0.6 + rnd.nextDouble()
            val noise = if (n % 3 == 0) 15.0 else 2.0
            val dark = if (n % 4 == 1) rnd.nextInt(h - 9) else -100
            val px = ByteArray(w * h) { i ->
                val rowGain = if (i / w in dark until dark + 9) 0.05 else gain
                ((bgPx[i].toInt() and 0xFF) * rowGain + rnd.nextGaussian() * noise).toInt().coerceIn(0, 255).toByte()
            }
            val spots = List(25) { rnd.nextInt(w) to rnd.nextInt(h) }
            for ((x, y) in spots) {
                val rad = 1 + rnd.nextInt(if (rnd.nextInt(5) == 0) 30 else 4)
                for (yy in y - rad..y + rad) for (xx in x - rad..x + rad) {
                    if (xx in 0 until w && yy in 0 until h) px[yy * w + xx] = (200 + rnd.nextInt(56)).toByte()
                }
            }
            val frame = GrayFrame(w, h, px)
            val whole = detector.detect(frame)
            for ((x, y) in spots) {
                val u = x + rnd.nextGaussian() * 40
                val v = y + rnd.nextGaussian() * 40
                val radius = 20.0 + rnd.nextInt(100)
                assertNearIsPartOfWhole("frame $n at ($u, $v) r $radius", whole, detector.detectNear(frame, u, v, radius), u, v, radius)
            }
        }
    }

    private fun wholeFrameTrack(c: Map<String, Any?>): ShuttleTrack {
        val plain = ShuttleTracker((c["fps"] as Number).toDouble())
        val detector = ShuttleDetector(DetectFixtures.background(c), threads = 3)
        for ((i, f) in DetectFixtures.frames(c)) plain.add(i, detector.detect(f))
        return plain.track()
    }

    private fun assertSameTrack(label: String, want: ShuttleTrack, got: ShuttleTrack) {
        assertArrayEquals(label, want.frames, got.frames)
        assertArrayEquals(label, want.u, got.u, 0.0)
        assertArrayEquals(label, want.v, got.v, 0.0)
    }

    @Test
    fun pipelineGivesTheWholeFrameTrack() {
        for (c in stored) {
            val want = wholeFrameTrack(c)
            for (threads in listOf(1, 2, 5)) {
                val pipeline = FollowPipeline(DetectFixtures.background(c), (c["fps"] as Number).toDouble(), threads)
                val returned = ArrayList<Int>()
                for ((i, f) in DetectFixtures.frames(c)) pipeline.add(i, f) { returned += i }
                assertSameTrack("${c["name"]} on $threads threads", want, pipeline.finish())
                if (threads == 2) println("pipeline ${c["name"]}: ${pipeline.nearFrames} frames searched near the shuttle, ${pipeline.fullFrames} whole")
                assertEquals("every frame handed back, in order", DetectFixtures.frames(c).map { it.first }.toList(), returned)
            }
        }
    }

    /** Frames are handed back only once the pipeline is done with them, so a caller can refill and reuse them. */
    @Test
    fun pipelineHandsFramesBackForReuse() {
        val c = DetectFixtures.case("smash_on_sideline")
        val pool = ArrayDeque<ByteArray>()
        var made = 0
        val pipeline = FollowPipeline(DetectFixtures.background(c), (c["fps"] as Number).toDouble(), 3)
        for ((i, f) in DetectFixtures.frames(c)) {
            val buf = pool.removeFirstOrNull() ?: ByteArray(f.pixels.size).also { made++ }
            f.pixels.copyInto(buf)
            pipeline.add(i, GrayFrame(f.width, f.height, buf)) { pool.addLast(it.pixels) }
        }
        assertSameTrack("reused buffers", wholeFrameTrack(c), pipeline.finish())
        assertTrue("$made buffers", made <= 4)
    }

    @Test
    fun videoLumaReadDirectlyMatchesConvertedFrames() {
        val toY = ByteArray(256) { Math.round(16 + it * 219 / 255.0).toInt().toByte() }
        val rnd = Random(17)
        for (c in stored) {
            val bg = DetectFixtures.background(c)
            val converted = ShuttleDetector(bg, threads = 2)
            val direct = ShuttleDetector(bg, threads = 2, videoLuma = true)
            for ((index, frame) in DetectFixtures.frames(c).take(40)) {
                // Every luma byte, the out-of-range ones too.
                val y = ByteArray(frame.pixels.size) { i -> if (i % 101 == 0) rnd.nextInt(256).toByte() else toY[frame.pixels[i].toInt() and 0xFF] }
                val raw = GrayFrame(frame.width, frame.height, y)
                val label = "${c["name"]} frame $index"
                assertEquals(label, converted.detect(GrayFrame.fromVideoLuma(frame.width, frame.height, y)), direct.detect(raw))
                assertEquals(label, converted.lastNoise, direct.lastNoise, 0.0)
            }
        }
    }
}
