package com.courtcommander.app

import com.courtcommander.court.Team
import org.junit.Assert.assertEquals
import org.junit.Test

class ServePointTest {
    @Test
    fun theSideServingWonTheRallyBefore() {
        Scoreboard.newMatch()
        Scoreboard.autoPoints = true
        Scoreboard.startNear = Team.A
        // Team A at the near end: a serve from the near half means A won the rally before.
        assertEquals(Team.A, Scoreboard.serverWon(near = true))
        assertEquals(Team.B, Scoreboard.serverWon(near = false))
    }

    @Test
    fun atGamePointTheServeCannotSay() {
        Scoreboard.newMatch()
        Scoreboard.autoPoints = true
        Scoreboard.startNear = Team.A
        repeat(20) { Scoreboard.point(Team.A) }
        // If A wins the game, the ends change and A serves from the far end; if B wins, B serves from
        // the far end where it already is. Either way the serve comes from the far half.
        assertEquals(null, Scoreboard.serverWon(near = false))
        // A near serve fits nobody: the ends always put the server at the far end here.
        assertEquals(null, Scoreboard.serverWon(near = true))
        Scoreboard.newMatch()
    }

    @Test
    fun afterAGameTheEndsHaveChanged() {
        Scoreboard.newMatch()
        Scoreboard.autoPoints = true
        Scoreboard.startNear = Team.A
        repeat(21) { Scoreboard.point(Team.A) }
        // Second game: B is at the near end now, so a near serve means B won the rally before.
        assertEquals(Team.B, Scoreboard.serverWon(near = true))
        Scoreboard.newMatch()
    }
}
