package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ServeTest {
    private val sport = Sport.BADMINTON
    private val cam = CameraPose.lookAt(Vec3(3.05, -4.0, 2.0), Vec3(sport.width / 2, sport.length / 2, 0.0), 1920, 1080, 70.0)

    private fun story(hit: Vec3, landing: Pair<Double, Double>, startsRally: Boolean = true) =
        RallyStory(listOf(ShotFacts(0, 100, 60.0, 30.0, 3.0, 1.0, hit, landing)), RallyEnd.UNSEEN, EndSeen.UNSEEN, null, startsRally = startsRally)

    /** Team A stays at the near end; the server's court is left unknown by serving from the centre line. */
    private val sameEnds: (Team) -> Serve.After = { Serve.After(Team.A, serveFromRight = true) }

    @Test
    fun theTeamServingWonTheRallyBefore() {
        // Team A at the near end serves from behind the near short service line into the far half.
        assertEquals(Team.A, Serve.winnerBefore(story(Vec3(3.05, 3.5, 1.0), 2.0 to 10.5), sameEnds))
        // Team B serves from the far half.
        assertEquals(Team.B, Serve.winnerBefore(story(Vec3(3.05, 10.0, 1.0), 4.5 to 2.5), sameEnds))
    }

    @Test
    fun shotsThatAreNoServeAreNotTaken() {
        assertNull("hit overhead", Serve.winnerBefore(story(Vec3(2.0, 3.5, 2.6), 2.0 to 10.5), sameEnds))
        assertNull("from in front of the short service line", Serve.winnerBefore(story(Vec3(2.0, 5.8, 1.0), 2.0 to 10.5), sameEnds))
        assertNull("into its own half", Serve.winnerBefore(story(Vec3(2.0, 3.5, 1.0), 2.0 to 5.0), sameEnds))
        assertNull("play seen just before it", Serve.winnerBefore(story(Vec3(2.0, 3.5, 1.0), 2.0 to 10.5, startsRally = false), sameEnds))
    }

    @Test
    fun aGamesLastPointChangesEndsBeforeTheNextServe() {
        val m = Match()
        repeat(20) { m.point(Team.A) }                 // 20-0, A at the near end
        val after: (Team) -> Serve.After = { t ->
            m.point(t)
            val a = Serve.After(RallyWinner.nearTeam(m.state, startNear = Team.A), m.state.serveFromRight)
            m.undo()
            a
        }
        // Both fit by ends alone: A won the game and changed to the far end, or B won a point and
        // serves from the far end. The service court tells them apart. A at 0 serves from the right,
        // which from the far end is the low-x side; B at 1 would serve from the left.
        assertEquals(Team.A, Serve.winnerBefore(story(Vec3(1.5, 10.0, 1.0), 4.5 to 2.5), after))
        assertEquals(Team.B, Serve.winnerBefore(story(Vec3(4.6, 10.0, 1.0), 1.5 to 2.5), after))
    }

    @Test
    fun aFittedServeIsFound() {
        // A high serve from behind the near short service line, filmed at 240 fps.
        val p0 = Vec3(4.2, 3.4, 1.0)
        val v0 = Vec3(-0.8, 13.0, 9.0)
        val n = (1.2 * 240).toInt()
        val states = Physics.simulate(p0, v0, DoubleArray(n) { it / 240.0 })
        val px = states.map { cam.project(it.position) }
        val t = ShuttleTrack(IntArray(n) { it }, DoubleArray(n) { px[it].u }, DoubleArray(n) { px[it].v }, 240.0)
        val s = RallyStory.tell(listOf(t), cam, Mode.DOUBLES, Physics.DEFAULT_VT, 0.3)
        assertEquals(Team.A, Serve.winnerBefore(s, sameEnds))
    }

    @Test
    fun theServeMustComeFromTheServiceCourtTheScoreSays() {
        // Near end, facing the net: the server's right is the higher-x side.
        assertEquals(true, Serve.courtFits(4.5, nearEnd = true, fromRight = true))
        assertEquals(false, Serve.courtFits(1.5, nearEnd = true, fromRight = true))
        assertEquals(true, Serve.courtFits(1.5, nearEnd = true, fromRight = false))
        // Far end, facing the camera: their right is the lower-x side.
        assertEquals(true, Serve.courtFits(1.5, nearEnd = false, fromRight = true))
        assertEquals(false, Serve.courtFits(4.5, nearEnd = false, fromRight = true))
        // On the centre line it cannot be told.
        assertNull(Serve.courtFits(3.1, nearEnd = true, fromRight = true))
    }
}
