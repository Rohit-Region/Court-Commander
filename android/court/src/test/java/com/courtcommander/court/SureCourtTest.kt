package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.util.zip.GZIPInputStream
import kotlin.math.hypot

/**
 * Empty courts filmed on 8 Dec 2026, 960 x 540: at 07:45 through the Razr's main lens, at 08:23 and
 * 08:30 through its 0.5x lens. And 2 Dec at 07:43 through the 0.5x lens, its far half too dark for the
 * lines alone, made from the median of 38 frames so the players are gone. The far corners to match are where the outer sidelines meet the far
 * baseline, read by eye.
 */
class SureCourtTest {
    private fun picture(name: String): ByteArray {
        val b = ByteArray(960 * 540)
        DataInputStream(GZIPInputStream(requireNotNull(javaClass.getResourceAsStream("/surecourt/$name.gray.gz")))).use { it.readFully(b) }
        return b
    }

    private fun farOff(found: SureCourt.Found, farRight: Pixel, farLeft: Pixel) =
        maxOf(hypot(found.corners[2].u - farRight.u, found.corners[2].v - farRight.v), hypot(found.corners[3].u - farLeft.u, found.corners[3].v - farLeft.v))

    @Test
    fun theMainLensCourtIsFound() {
        val found = SureCourt.find(960, 540, picture("main_0745"))
        assertNotNull(found)
        found!!
        assertTrue(found.mainLens)
        // Set by eye: far right (1245, 440), far left (680, 430) at full size.
        assertTrue("far corners ${found.corners}", farOff(found, Pixel(622.5, 220.0), Pixel(340.0, 215.0)) < 12)
    }

    @Test
    fun theWideLensCourtIsFound() {
        val found = SureCourt.find(960, 540, picture("wide_0830"))
        assertNotNull(found)
        assertTrue(!found!!.mainLens)
        assertTrue("bend ${found.bend}", found.bend < -0.2)
        // Read by eye on a 4x zoom of this picture: where the outer sidelines meet the far baseline.
        assertTrue("far corners ${found.corners}", farOff(found, Pixel(617.0, 257.0), Pixel(417.0, 246.0)) < 15)
    }

    /** At 08:23 the finder lays the court a line off; it must say it is not sure rather than save that. */
    @Test
    fun aCourtItIsNotSureOfIsNotReturned() {
        assertNull(SureCourt.find(960, 540, picture("wide_0823")))
    }

    /** A frame stored on its side is turned upright to search, and the corners come back in its own pixels. */
    @Test
    fun aFrameStoredOnItsSideGivesTheSameCourt() {
        val up = picture("main_0745")
        // Stored turned a quarter anticlockwise: it turns 90 clockwise to stand upright.
        val stored = ByteArray(960 * 540)
        for (y in 0 until 540) for (x in 0 until 960) stored[(959 - x) * 540 + y] = up[y * 960 + x]
        val level = SureCourt.find(960, 540, up)!!
        val turned = SureCourt.find(540, 960, stored, uprightDegrees = 90)!!
        level.corners.zip(turned.corners).forEach { (a, b) ->
            // Stored pixel (u, v) stands upright at (959 - v, u).
            assertEquals(a.u, 959 - b.v, 2.0)
            assertEquals(a.v, b.u, 2.0)
        }
    }

    /** 2 Dec: the far half barely shows, and only the net posts place the court. */
    @Test
    fun theNetPostsPlaceACourtWhoseFarHalfIsDark() {
        val img = PinCourt.Picture(960, 540, picture("wide_1202"))
        val pairs = PinCourt.posts(img)
        // The posts, read by eye: left at x 262, right at x 612, tops at row 268.
        assertTrue("posts $pairs", pairs.any { (a, b) -> kotlin.math.abs(a.x - 262) < 6 && kotlin.math.abs(b.x - 612) < 6 && kotlin.math.abs(a.top - 268) < 6 })
        val found = SureCourt.find(960, 540, picture("wide_1202"))
        assertNotNull(found)
        // Where the near short service line meets the outer sidelines, read by eye: (225, 383) and (655, 380).
        val cam = PinCourt.courtFromPosts(img)!!
        val left = PinCourt.project(img, cam, 0.0, 4.72)!!
        val right = PinCourt.project(img, cam, PinCourt.W, 4.72)!!
        assertTrue("service line $left $right", hypot(left.u - 225, left.v - 383) < 20 && hypot(right.u - 655, right.v - 380) < 20)
    }
}
