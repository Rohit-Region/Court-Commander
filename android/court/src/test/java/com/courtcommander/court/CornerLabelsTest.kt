package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CornerLabelsTest {
    private val sport = Sport.BADMINTON
    private val centre = Vec3(sport.width / 2, sport.length / 2, 0.0)

    /** Phone spots round the court: behind the near baseline, at each near corner, at a far corner, up high. */
    private val spots = listOf(
        "behind the near baseline" to Vec3(3.05, -4.0, 2.0),
        "near-left corner" to Vec3(-2.1, -2.1, 1.6),
        "near-right corner" to Vec3(8.2, -2.1, 1.6),
        "far-right corner" to Vec3(8.2, 15.5, 1.6),
        "side, level with the net" to Vec3(-5.0, 6.7, 2.5),
    )

    private fun camera(at: Vec3) = CameraPose.lookAt(at, centre, 1920, 1080, hfovDeg = 70.0)

    /** The court corners as tapped in a scrambled order, and which tap each true corner is. */
    private fun tapped(cam: CameraPose, shuffle: List<Int>): List<Pixel> {
        val truth = sport.outline.map { (x, y) -> cam.project(Vec3(x, y, 0.0)) }
        return shuffle.map { truth[it] }
    }

    /** True when the named corners are the real ones, or the same court turned half way round. */
    private fun sameCourt(named: List<Int>, shuffle: List<Int>): Boolean {
        val trueCorner = named.map { shuffle[it] }
        return trueCorner == listOf(0, 1, 2, 3) || trueCorner == listOf(2, 3, 0, 1)
    }

    private val shuffles = listOf(listOf(0, 1, 2, 3), listOf(2, 0, 3, 1), listOf(3, 2, 1, 0), listOf(1, 3, 0, 2))

    @Test
    fun cornersAreNamedFromAnyCameraSpotWithTheLensKnown() {
        for ((name, at) in spots) {
            val cam = camera(at)
            for (s in shuffles) {
                val l = CornerLabels.label(tapped(cam, s), 1920, 1080, focalPx = cam.focalPx)
                assertNotNull("$name $s", l)
                assertTrue("$name $s named ${l!!.corners}", sameCourt(l.corners, s))
                assertTrue("$name: camera put on the far side at ${l.camera}", l.camera.y < sport.netY + 0.01)
            }
        }
    }

    @Test
    fun cornersAreNamedWithTheLensMeasuredFromTheCourt() {
        for ((name, at) in spots) {
            val cam = camera(at)
            for (s in shuffles) {
                val l = CornerLabels.label(tapped(cam, s), 1920, 1080)
                assertNotNull("$name $s", l)
                assertTrue("$name $s named ${l!!.corners}", sameCourt(l.corners, s))
            }
        }
    }

    @Test
    fun netPostTopsAreNamedLeftAndRightToo() {
        for ((name, at) in spots) {
            val cam = camera(at)
            val s = listOf(2, 0, 3, 1)
            val tops = sport.netPostTops.map { cam.project(it) }
            // Tapped right post first.
            val l = CornerLabels.label(tapped(cam, s), 1920, 1080, posts = listOf(tops[1], tops[0]))!!
            assertTrue("$name corners", sameCourt(l.corners, s))
            val halfTurn = l.corners.map { s[it] } == listOf(2, 3, 0, 1)
            // Turned half way round, the court's left post is the real right one.
            assertEquals(name, if (halfTurn) listOf(0, 1) else listOf(1, 0), l.posts)
            assertTrue("$name error ${l.errorPx}", l.errorPx < 1.0)
        }
    }

    @Test
    fun tapsAFewPixelsOffStillNameTheCorners() {
        val rnd = java.util.Random(7)
        var unsure = 0
        for ((name, at) in spots) {
            val cam = camera(at)
            repeat(20) {
                val s = shuffles[it % shuffles.size]
                val taps = tapped(cam, s).map { p -> Pixel(p.u + rnd.nextGaussian() * 3, p.v + rnd.nextGaussian() * 3) }
                val l = CornerLabels.label(taps, 1920, 1080)
                assertNotNull("$name try $it", l)
                // Never sure and wrong: when it cannot tell which way the court runs, it says so.
                if (l!!.sure) assertTrue("$name try $it named ${l.corners}", sameCourt(l.corners, s))
                else unsure++
                // With the lens known it is always sure from a tripod spot.
                val known = CornerLabels.label(taps, 1920, 1080, focalPx = cam.focalPx)!!
                assertTrue("$name try $it with the lens: ${known.corners}", known.sure && sameCourt(known.corners, s))
            }
        }
        println("unsure without the lens: $unsure of ${spots.size * 20}")
    }

    @Test
    fun theCameraIsFoundWhereItStands() {
        val at = Vec3(-2.1, -2.1, 1.6)
        val cam = camera(at)
        val l = CornerLabels.label(tapped(cam, listOf(0, 1, 2, 3)), 1920, 1080, focalPx = cam.focalPx)!!
        assertEquals(at.x, l.camera.x, 0.05)
        assertEquals(at.y, l.camera.y, 0.05)
        assertEquals(at.z, l.camera.z, 0.05)
    }

    @Test
    fun circlesOffTheirLineEndsMissEveryCameraByFar() {
        // Saved on court: the phone low beside the court with the near baseline and a far corner out
        // of view, so two circles went on points that are not corners. No camera fits them.
        val saved = listOf(Pixel(738.2, 1201.5), Pixel(706.0, 585.9), Pixel(360.5, 817.4), Pixel(417.4, 1902.8))
        val l = CornerLabels.label(saved, 1920, 1080, focalPx = 1371.1)
        println("saved court misses by ${l?.errorPx} px")
        assertTrue(l == null || l.errorPx > 0.03 * 1920)
        // Taps a few pixels off a real court stay far inside that.
        val cam = camera(Vec3(-2.1, -2.1, 1.6))
        val rnd = java.util.Random(5)
        val taps = tapped(cam, listOf(0, 1, 2, 3)).map { Pixel(it.u + rnd.nextGaussian() * 3, it.v + rnd.nextGaussian() * 3) }
        assertTrue(CornerLabels.label(taps, 1920, 1080, focalPx = cam.focalPx)!!.errorPx < 0.01 * 1920)
    }

    @Test
    fun pointsThatAreNoCourtAreRefused() {
        // A thin sliver: no camera sees a 6 by 13 metre court like this.
        val sliver = listOf(Pixel(100.0, 500.0), Pixel(1800.0, 510.0), Pixel(1790.0, 530.0), Pixel(110.0, 520.0))
        assertNull(CornerLabels.label(sliver, 1920, 1080, focalPx = 1371.0)?.takeIf { it.errorPx < 5.0 })
    }
}
