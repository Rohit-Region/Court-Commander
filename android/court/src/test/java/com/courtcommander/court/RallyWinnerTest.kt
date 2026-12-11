package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RallyWinnerTest {
    private val net = Sport.BADMINTON.netY

    @Test
    fun theRallyGoesToWhoeverTheCallFavours() {
        // Team A at the near end.
        assertEquals(Team.B, RallyWinner.winner(Verdict.IN, net - 3.0, Team.A))   // lands in A's half
        assertEquals(Team.A, RallyWinner.winner(Verdict.IN, net + 3.0, Team.A))   // lands in B's half
        assertEquals(Team.A, RallyWinner.winner(Verdict.OUT, -0.4, Team.A))       // B hit it long past A
        assertEquals(Team.B, RallyWinner.winner(Verdict.OUT, 13.9, Team.A))       // A hit it long past B
        assertNull(RallyWinner.winner(Verdict.TOO_CLOSE, 1.0, Team.A))
        assertNull(RallyWinner.winner(Verdict.NO_CALL, 1.0, Team.A))
    }

    @Test
    fun netsMissesAndOwnSideDropsGoAgainstWhoeverFailed() {
        val near = 2.0
        val far = 11.0
        // Team A at the near end.
        assertEquals(Team.A, RallyWinner.winner(RallyEnd.NET, null, far, Team.A))            // B hit it into the net
        assertEquals(Team.B, RallyWinner.winner(RallyEnd.NET, null, near, Team.A))           // A hit it into the net
        assertNull(RallyWinner.winner(RallyEnd.NET, null, null, Team.A))                     // nobody known to have hit it
        assertEquals(Team.A, RallyWinner.winner(RallyEnd.OWN_SIDE, far - 1, far, Team.A))    // B touched it, it fell on B's side
        assertEquals(Team.B, RallyWinner.winner(RallyEnd.IN, near, far, Team.A))             // B's shot, A missed it
        assertEquals(Team.B, RallyWinner.winner(RallyEnd.OUT, -0.3, near, Team.A))           // A's own touch sent it out behind A
        assertEquals(Team.A, RallyWinner.winner(RallyEnd.OUT, -0.3, null, Team.A))           // no touch known: B hit it long
        assertNull(RallyWinner.winner(RallyEnd.UNSEEN, null, near, Team.A))
    }

    @Test
    fun endsChangeAfterEachGameAndAtElevenInTheDecider() {
        val m = Match()
        fun near() = RallyWinner.nearTeam(m.state, startNear = Team.A)
        assertEquals(Team.A, near())
        repeat(21) { m.point(Team.A) }                 // A wins game 1
        assertEquals(Team.B, near())
        repeat(21) { m.point(Team.B) }                 // B wins game 2
        assertEquals(Team.A, near())
        repeat(10) { m.point(Team.A) }
        assertEquals(Team.A, near())                   // 10-0 in the decider: not yet
        m.point(Team.A)
        assertEquals(Team.B, near())                   // 11-0: change ends
        repeat(5) { m.point(Team.B) }
        assertEquals(Team.B, near())                   // and they stay changed
    }

    @Test
    fun liveTrackingGivesTheRallyOnlyWhenTheLandingIsClear() {
        val mid = Sport.BADMINTON.width / 2
        // Team A at the near end. B's shot lands well inside A's half: B wins.
        assertEquals(Team.B, RallyWinner.fromLive(mid to net - 3.0, Team.B, Mode.DOUBLES, Team.A))
        // A hits it a metre long past B's baseline: B wins.
        assertEquals(Team.B, RallyWinner.fromLive(mid to Sport.BADMINTON.length + 1.0, Team.A, Mode.DOUBLES, Team.A))
        // Long, hitter unknown: the team at that end almost always did not hit it there.
        assertEquals(Team.B, RallyWinner.fromLive(mid to Sport.BADMINTON.length + 1.0, null, Mode.DOUBLES, Team.A))
        // Ten centimetres from the far baseline: too near a line for live tracking to say.
        assertNull(RallyWinner.fromLive(mid to Sport.BADMINTON.length - 0.10, Team.A, Mode.DOUBLES, Team.A))
        // Down on the hitter's own side: a net cord or a misread, left to the full check.
        assertNull(RallyWinner.fromLive(mid to net - 3.0, Team.A, Mode.DOUBLES, Team.A))
    }

    @Test
    fun anUnsureLiveEndingIsGuessedForTheOtherHalf() {
        // On the near sideline: live tracking will not say, the guess reads it as in.
        val onLine = 0.02 to net - 3.0
        assertNull(RallyWinner.fromLive(onLine, Team.B, Mode.DOUBLES, Team.A))
        assertEquals(Team.B, RallyWinner.guessLive(onLine, Team.A))
        assertEquals(Team.A, RallyWinner.guessLive(3.0 to net + 3.0, Team.A))
    }

    @Test
    fun aLandingFarBehindTheBaselineIsNotTrusted() {
        // The 9 Dec replay: 6 m behind the near baseline, behind the camera.
        assertFalse(RallyWinner.plausible(3.74 to -6.17, Mode.DOUBLES))
        // A clear overhit by a metre is a real out.
        assertTrue(RallyWinner.plausible(3.0 to -1.0, Mode.DOUBLES))
        assertTrue(RallyWinner.plausible(3.0 to 6.0, Mode.DOUBLES))
    }
}
