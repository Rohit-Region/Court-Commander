package com.courtcommander.app

import com.courtcommander.court.ShotFacts
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveRallyTest {
    private fun shot(at: Double, end: Double = at + 0.8) = TimedShot(at, end, ShotFacts(0, 1, null, null, null, null))

    @Test
    fun shotsCloseTogetherStayOneRally() {
        val r = LiveRally.merge(emptyList(), listOf(shot(0.0), shot(1.0), shot(2.0)))
        assertEquals(3, r.size)
    }

    @Test
    fun aLongPauseStartsANewRally() {
        val r = LiveRally.merge(listOf(shot(0.0), shot(1.0)), listOf(shot(10.0), shot(11.0)))
        assertEquals(listOf(10.0, 11.0), r.map { it.atS })
    }

    @Test
    fun aPieceCheckedLateStillLandsInOrder() {
        // The later piece was checked first; the earlier one arrives after and fills the rally in.
        val r = LiveRally.merge(listOf(shot(3.0), shot(4.0)), listOf(shot(1.0), shot(2.0)))
        assertEquals(listOf(1.0, 2.0, 3.0, 4.0), r.map { it.atS })
    }

    @Test
    fun theSamePieceReadTwiceIsNotCountedTwice() {
        val once = listOf(shot(1.0), shot(2.0))
        assertEquals(2, LiveRally.merge(once, once).size)
    }
}
