package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Test

class StillSpotsTest {
    private val glint = Candidate(500.0, 900.0, 9)

    @Test
    fun aSpotThatStaysPutIsDropped() {
        val s = StillSpots(1920, 1080, 30.0)
        repeat(40) { s.keep(listOf(glint)) }
        assertEquals(emptyList<Candidate>(), s.keep(listOf(glint)))
    }

    @Test
    fun glareThatFlickersIsDroppedToo() {
        // In every other picture: never most of a second, so only the longer memory catches it.
        val s = StillSpots(1920, 1080, 30.0)
        repeat(300) { i -> s.keep(if (i % 2 == 0) listOf(glint) else emptyList()) }
        assertEquals(emptyList<Candidate>(), s.keep(listOf(glint)))
    }

    @Test
    fun aShuttleCrossingThePictureIsKept() {
        val s = StillSpots(1920, 1080, 30.0)
        repeat(300) { i -> s.keep(if (i % 2 == 0) listOf(glint) else emptyList()) }
        // Flying: about 40 pixels a picture, never in the same patch twice.
        for (i in 0 until 20) {
            val shuttle = Candidate(800.0 + 40 * i, 300.0 + 10 * i, 30)
            assertEquals(listOf(shuttle), s.keep(listOf(glint, shuttle)).filter { it != glint })
        }
    }

    @Test
    fun glareThatFlickersFromTheStartIsDroppedWithinASecond() {
        // The lens-rim fringe is there from the first picture; it must not pass as flights while the
        // longer memory is still filling.
        val s = StillSpots(1920, 1080, 30.0)
        repeat(30) { i -> s.keep(if (i % 2 == 0) listOf(glint) else emptyList()) }
        assertEquals(emptyList<Candidate>(), s.keep(listOf(glint)))
    }

    @Test
    fun aShuttleInTheFirstPicturesIsKept() {
        val s = StillSpots(1920, 1080, 30.0)
        for (i in 0 until 30) {
            val shuttle = Candidate(400.0 + 40 * i, 300.0 + 10 * i, 30)
            assertEquals(listOf(shuttle), s.keep(listOf(shuttle)))
        }
    }
}
