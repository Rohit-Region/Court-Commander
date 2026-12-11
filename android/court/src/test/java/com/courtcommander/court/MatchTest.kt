package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MatchTest {
    private fun Match.play(vararg points: Pair<Team, Int>) = points.forEach { (t, n) -> repeat(n) { point(t) } }

    @Test
    fun gameEndsAt21WithTwoClear() {
        assertEquals(Team.A, GameScore(21, 19).winner)
        assertNull(GameScore(21, 20).winner)
        assertEquals(Team.B, GameScore(20, 22).winner)
        assertEquals(Team.A, GameScore(30, 29).winner)
    }

    @Test
    fun rallyWinnerServesFromTheSideOfTheirScore() {
        val m = Match(Team.A)
        assertTrue(m.state.serveFromRight) // 0 is even
        m.point(Team.B)
        assertEquals(Team.B, m.state.server)
        assertFalse(m.state.serveFromRight) // B on 1
        m.point(Team.B)
        assertTrue(m.state.serveFromRight)
    }

    @Test
    fun intervalAt11AndChangeEndsInTheDecider() {
        val m = Match()
        m.play(Team.A to 11)
        assertEquals("Interval", m.state.note)
        m.play(Team.A to 10)
        assertEquals(listOf(GameScore(21, 0)), m.state.finished)
        assertEquals("Game to A: change ends", m.state.note)
        m.play(Team.B to 21)
        m.play(Team.B to 11)
        assertEquals("Interval: change ends", m.state.note)
    }

    @Test
    fun gameWinnerServesFirstInTheNextGame() {
        val m = Match(Team.A)
        m.play(Team.B to 21)
        assertEquals(Team.B, m.state.server)
        assertEquals(GameScore(0, 0), m.state.current)
    }

    @Test
    fun matchPointAndMatchEnd() {
        val m = Match()
        m.play(Team.A to 21, Team.A to 20)
        assertEquals("Match point A", m.state.note)
        m.point(Team.A)
        assertEquals(Team.A, m.state.winner)
        m.point(Team.B) // ignored after the match
        assertEquals(42, m.ralliesPlayed)
    }

    @Test
    fun undoRestoresTheExactState() {
        val m = Match()
        m.play(Team.A to 20, Team.B to 20)
        val before = m.state
        m.point(Team.B)
        m.undo()
        assertEquals(before, m.state)
        assertEquals("Game point B", run { m.point(Team.B); m.state.note })
    }
}
