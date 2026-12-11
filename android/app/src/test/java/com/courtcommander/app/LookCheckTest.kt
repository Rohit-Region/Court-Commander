package com.courtcommander.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LookCheckTest {
    private fun decide(viaCourt: Int, whole: Int): Boolean? {
        val c = PoseFinder.LookCheck(every = 10, tries = 6)
        var decided: Boolean? = null
        repeat(200) { if (c.wantWhole()) c.add(viaCourt, whole)?.let { decided = it } }
        return decided.also { assertEquals(it, c.trusted) }
    }

    @Test
    fun aCourtThatHidesThePlayersIsDropped() {
        // As on a court drawn sideways: the turned cut-out found nobody, the picture as filmed found four.
        assertEquals(false, decide(viaCourt = 0, whole = 4))
    }

    @Test
    fun aCourtThatFindsThemAllIsKept() {
        assertEquals(true, decide(viaCourt = 4, whole = 4))
        // The cut-out finds more: far players are bigger in it.
        assertEquals(true, decide(viaCourt = 4, whole = 3))
    }

    @Test
    fun itOnlyLooksTwiceEveryTenthLookAndOnlyUntilDecided() {
        val c = PoseFinder.LookCheck(every = 10, tries = 6)
        val wanted = (0 until 100).count { c.wantWhole().also { w -> if (w) c.add(4, 4) } }
        assertEquals(6, wanted)
    }

    @Test
    fun aNewCourtIsCheckedAgain() {
        val c = PoseFinder.LookCheck(every = 1, tries = 2)
        c.add(0, 4); c.add(0, 4)
        assertFalse(c.trusted!!)
        c.reset()
        assertNull(c.trusted)
        assertTrue(c.wantWhole())
    }

    @Test
    fun theSameCourtReadAgainIsNotANewCourt() {
        val v = com.courtcommander.court.Vec3(3.05, -3.0, 2.2)
        val t = com.courtcommander.court.Vec3(3.05, 7.0, 0.0)
        val a = com.courtcommander.court.CameraPose.lookAt(v, t, 1920, 1080, 70.0)
        val again = com.courtcommander.court.CameraPose.lookAt(v, t, 1920, 1080, 70.0)
        assertTrue(PoseFinder.sameCourt(a, again))
        val moved = com.courtcommander.court.CameraPose.lookAt(com.courtcommander.court.Vec3(3.5, -3.0, 2.2), t, 1920, 1080, 70.0)
        assertFalse(PoseFinder.sameCourt(a, moved))
        assertFalse(PoseFinder.sameCourt(a, null))
    }
}

class TurnGuessTest {
    private fun guess(people: Map<Int, Int>): PoseFinder.TurnGuess {
        val g = PoseFinder.TurnGuess(every = 8, tries = 4)
        repeat(200) { if (g.wantTrial()) g.add(people) }
        return g
    }

    @Test
    fun aPhoneOnItsSideIsTurnedUpright() {
        // As filmed on 24 Nov: on their sides 0.4 people a look, turned upright 3.6.
        assertEquals(90, guess(mapOf(0 to 0, 90 to 4, 270 to 1)).turn)
    }

    @Test
    fun anUprightPictureStaysAsItIs() {
        assertEquals(0, guess(mapOf(0 to 4, 90 to 0, 270 to 1)).turn)
    }

    @Test
    fun aTurnThatBarelyHelpsIsNotTaken() {
        // Half a person more a look is the detector wobbling, not people lying down.
        val g = PoseFinder.TurnGuess(every = 1, tries = 4)
        listOf(mapOf(0 to 3, 90 to 4, 270 to 0), mapOf(0 to 3, 90 to 3, 270 to 0), mapOf(0 to 3, 90 to 4, 270 to 0), mapOf(0 to 3, 90 to 3, 270 to 0)).forEach { if (g.wantTrial()) g.add(it) }
        assertEquals(0, g.turn)
    }

    @Test
    fun aNewCourtStartsTheGuessAgain() {
        val g = guess(mapOf(0 to 0, 90 to 4, 270 to 0))
        g.reset()
        assertEquals(0, g.turn)
        assertTrue(g.wantTrial())
    }
}
