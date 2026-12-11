package com.courtcommander.court

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.util.zip.GZIPInputStream
import kotlin.math.abs
import kotlin.random.Random

/** The court found with no taps at all, against the true corners of the refine fixtures. */
class CourtFinderTest {
    private val w = 1920
    private val h = 1080

    // True outer corners of the court in both fixtures (from tools/golden_refine.py).
    private val truth = listOf(Pixel(274.086, 980.328), Pixel(1645.914, 980.328), Pixel(1184.594, 332.905), Pixel(735.406, 332.905))

    private fun picture(name: String) = ByteArray(w * h).also { b ->
        DataInputStream(GZIPInputStream(requireNotNull(javaClass.getResourceAsStream("/refine/$name.gray.gz")))).use { it.readFully(b) }
    }

    /** Worst distance from each true corner to the nearest found one: the app puts them in order itself. */
    private fun worst(found: List<Pixel>, truth: List<Pixel>) =
        truth.maxOf { t -> found.minOf { f -> maxOf(abs(f.u - t.u), abs(f.v - t.v)) } }

    @Test
    fun findsTheCourtInBothPictures() {
        for (name in listOf("synth", "clip")) {
            val t0 = System.nanoTime()
            val found = CourtFinder.find(w, h, picture(name))
            val s = (System.nanoTime() - t0) / 1e9
            assertNotNull("$name: no court found", found)
            val err = worst(found!!.corners, truth)
            println("%-6s score %.2f, worst corner %.2f px, %.2f s".format(name, found.score, err, s))
            assertTrue("$name: corner off by $err px", err < 2.0)
        }
    }

    @Test
    fun findsItThroughClutter() {
        // Bright stripes and blobs that are not the court: a bench, a bag, a door frame.
        val img = picture("clip").copyOf()
        val rnd = Random(3)
        repeat(6) {
            val x0 = rnd.nextInt(w - 300)
            val y0 = rnd.nextInt(h - 60)
            val vertical = rnd.nextBoolean()
            for (k in 0 until 300) for (t in 0 until 6) {
                val x = if (vertical) x0 + t else x0 + k
                val y = if (vertical) (y0 + k).coerceAtMost(h - 1) else y0 + t
                img[y * w + x] = 230.toByte()
            }
        }
        val found = CourtFinder.find(w, h, img)
        assertNotNull(found)
        assertTrue("corner off by ${worst(found!!.corners, truth)} px", worst(found.corners, truth) < 2.0)
    }

    @Test
    fun findsItWithThePhoneStandingUpright() {
        // The same court with the stored frame turned a quarter: what an upright phone records.
        val src = picture("clip")
        val turned = ByteArray(w * h)
        for (y in 0 until h) for (x in 0 until w) turned[x * h + (h - 1 - y)] = src[y * w + x]
        // Stored that way, the frame stands upright after a 270 degree turn.
        val found = CourtFinder.findTurned(h, w, turned, 270)
        assertNotNull("no court found in the upright picture", found)
        // Same four corners, turned the same way, in whatever order the turned reading gives.
        val expected = truth.map { Pixel(h - 1 - it.v, it.u) }
        val err = worst(found!!.corners, expected)
        println("upright score %.2f, worst corner %.2f px".format(found.score, err))
        assertTrue("corner off by $err px", err < 2.0)
    }

    @Test
    fun findsItWhenTheNearCornersAreOutOfView() {
        // A narrow view: the bottom fifth of the picture, with the near baseline and its corners, cut off.
        val full = picture("clip")
        val cut = 864
        val top = full.copyOf(w * cut)
        val found = CourtFinder.find(w, cut, top)
        assertNotNull("no court found with the near corners out of view", found)
        val err = worst(found!!.corners, truth)
        println("near corners hidden: score %.2f, worst corner %.2f px (near ones %s)".format(found.score, err, found.corners.filter { it.v > cut }))
        assertTrue("corner off by $err px", err < 4.0)
    }

    /** Painted court lines, bright on a darker floor, as [cam] sees them. */
    private fun drawn(cam: CameraPose): ByteArray {
        val px = ByteArray(w * h) { 60 }
        for (line in Sport.BADMINTON.lines) {
            var x = minOf(line.x0, line.x1)
            while (x <= maxOf(line.x0, line.x1)) {
                var y = minOf(line.y0, line.y1)
                while (y <= maxOf(line.y0, line.y1)) {
                    if (cam.depth(Vec3(x, y, 0.0)) > 0.3) {
                        val p = cam.project(Vec3(x, y, 0.0))
                        val u = p.u.toInt()
                        val v = p.v.toInt()
                        if (u in 0 until w && v in 0 until h) px[v * w + u] = 220.toByte()
                    }
                    y += 0.01
                }
                x += 0.01
            }
        }
        return px
    }

    /** Twice the signed area with v pointing down: negative when the corners go round as they do from behind a baseline. */
    private fun turning(c: List<Pixel>) = c.indices.sumOf { i -> val j = (i + 1) % 4; c[i].u * c[j].v - c[j].u * c[i].v }

    @Test
    fun findsItFromBesideTheCourt() {
        // Tripods beside a sideline: level with the net on a wide lens, and across the next court on a
        // plain lens facing one half, where the other half runs off the side of the picture.
        val views = mapOf(
            "at the net" to CameraPose.lookAt(Vec3(-4.0, 6.7, 1.6), Vec3(3.05, 6.7, 0.0), w, h, 110.0),
            "half court" to CameraPose.lookAt(Vec3(-8.0, 9.0, 2.0), Vec3(3.05, 10.0, 0.0), w, h, 55.0),
        )
        for ((name, cam) in views) {
            val found = CourtFinder.find(w, h, drawn(cam))
            assertNotNull("$name: no court found", found)
            val expected = Court.outline.map { (x, y) -> cam.project(Vec3(x, y, 0.0)) }
            val (inView, outOfView) = expected.partition { it.u in 0.0..w.toDouble() && it.v in 0.0..h.toDouble() }
            val err = worst(found!!.corners, inView)
            // With corners outside it the court is settled on the lines in view alone (as with the near
            // corners hidden), and the corners outside are drawn out from those lines.
            val outErr = if (outOfView.isEmpty()) 0.0 else worst(found.corners, outOfView)
            println("beside, %-10s score %.2f, worst corner %.2f px in view, %.2f px out of view".format(name, found.score, err, outErr))
            assertTrue("$name: corner off by $err px", err < 3.0)
            assertTrue("$name: corner out of view off by $outErr px", outErr < 10.0)
            assertTrue("$name: corners go round the wrong way", turning(found.corners) < 0)
        }
    }

    @Test
    fun noCourtGivesNothing() {
        val rnd = Random(5)
        val gravel = ByteArray(w * h) { (80 + rnd.nextInt(50)).toByte() }
        assertNull(CourtFinder.find(w, h, gravel))
    }
}
