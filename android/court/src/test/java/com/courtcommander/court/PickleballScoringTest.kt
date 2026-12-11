package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PickleballScoringTest {
    private val doubles = PickleballScoring()
    private val singles = PickleballScoring(doubles = false)

    private fun match(rules: PickleballScoring = doubles, first: Team = Team.A) = Match(first, 3, rules)

    private fun Match.call() = doubles.scoreCall(state)

    /** Hands the serve to [t] through faults, then lets them win [n] rallies on serve. */
    private fun Match.scoreAs(t: Team, n: Int) {
        while (state.server != t) point(t)
        repeat(n) { point(t) }
    }

    @Test
    fun gameIsTo11WinByTwoWithNoCap() {
        assertEquals(Team.A, doubles.gameWinner(GameScore(11, 9)))
        assertNull(doubles.gameWinner(GameScore(11, 10)))
        assertEquals(Team.B, doubles.gameWinner(GameScore(14, 16)))
        assertNull(doubles.gameWinner(GameScore(30, 29)))
        assertEquals(Team.A, PickleballScoring(pointsToWin = 15).gameWinner(GameScore(15, 13)))
    }

    @Test
    fun gameOpensAtZeroZeroTwoAndTheFirstFaultIsASideOut() {
        val m = match()
        assertEquals("0-0-2", m.call())
        assertTrue(m.state.serveFromRight)
        m.point(Team.B)
        assertEquals(Team.B, m.state.server)
        assertEquals("0-0-1", m.call())
        assertTrue(m.state.serveFromRight)
    }

    @Test
    fun onlyTheServingSideScores() {
        val m = match()
        m.point(Team.B) // side out, no point
        assertEquals(GameScore(0, 0), m.state.current)
        m.point(Team.B)
        assertEquals(GameScore(0, 1), m.state.current)
        assertEquals("1-0-1", m.call())
        assertFalse(m.state.serveFromRight) // the server switches court after a point
    }

    @Test
    fun bothPartnersServeBeforeTheSideOut() {
        val m = match()
        m.point(Team.B) // opening side out
        m.point(Team.B)
        m.point(Team.A) // server 1 loses: partner serves from the other court
        assertEquals(Team.B, m.state.server)
        assertEquals("1-0-2", m.call())
        assertTrue(m.state.serveFromRight)
        m.point(Team.A) // server 2 loses: side out, back to the right court
        assertEquals(Team.A, m.state.server)
        assertEquals("0-1-1", m.call())
        assertTrue(m.state.serveFromRight)
    }

    @Test
    fun gamesSwapTheFirstServerAndCountTowardsBestOfThree() {
        val m = match()
        m.scoreAs(Team.A, 11)
        assertEquals(listOf(GameScore(11, 0)), m.state.finished)
        assertEquals(1, m.state.gamesWon(Team.A))
        assertEquals("Game to A: change ends", m.state.note)
        assertEquals(Team.B, m.state.server) // B received first, so B serves first now
        assertEquals("0-0-2", m.call())
        m.scoreAs(Team.B, 11)
        assertEquals(1, m.state.gamesWon(Team.B))
        assertEquals(Team.A, m.state.server)
        m.scoreAs(Team.A, 5)
        assertNull(m.state.note)
        m.scoreAs(Team.A, 1)
        assertEquals("Change ends", m.state.note) // deciding game, first side to 6
        m.scoreAs(Team.A, 4)
        assertEquals("Match point A", m.state.note)
        m.point(Team.A)
        assertEquals(Team.A, m.state.winner)
        val played = m.ralliesPlayed
        m.point(Team.B)
        assertEquals(played, m.ralliesPlayed)
    }

    @Test
    fun onlyTheServingSideCanBeOnGamePoint() {
        val m = match()
        m.scoreAs(Team.A, 10)
        assertEquals("Game point A", m.state.note)
        m.point(Team.B) // A's only server at the opening faults
        assertEquals(Team.B, m.state.server)
        assertNull(m.state.note)
    }

    @Test
    fun undoRestoresTheExactState() {
        val m = match()
        m.scoreAs(Team.B, 3)
        val before = m.state
        m.point(Team.A)
        m.undo()
        assertEquals(before, m.state)
    }

    @Test
    fun singlesHasNoServerNumberAndServesFromTheSideOfTheScore() {
        val m = match(singles)
        assertNull(m.state.serverNumber)
        assertEquals("0-0", singles.scoreCall(m.state))
        m.point(Team.A)
        assertFalse(m.state.serveFromRight) // 1 is odd
        m.point(Team.B) // one fault is a side out in singles
        assertEquals(Team.B, m.state.server)
        assertTrue(m.state.serveFromRight) // B on 0
        m.point(Team.B)
        m.point(Team.A)
        assertEquals(Team.A, m.state.server)
        assertFalse(m.state.serveFromRight) // A on 1
        assertEquals("1-1", singles.scoreCall(m.state))
    }
}
