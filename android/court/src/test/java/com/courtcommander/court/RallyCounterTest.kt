package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RallyCounterTest {
    private val fps = 30.0

    // A rally that looks over at [f] ends for good once the confirm window has passed with no rally shot.
    private fun RallyCounter.endBy(f: Int, rate: Double = fps): RallyCounter.State? {
        tick(f)
        return tick(f + (RallyCounter.CONFIRM_S * rate).toInt() + 1)
    }
    // From the near back court, so a first shot can be a serve; later shots in a rally are not checked.
    private fun shot(team: Team?, continues: Boolean = false) = LiveShots.Shot(0, null, team, null, null, null, null, continues, startY = 2.0)

    @Test
    fun shotsAreCountedAndTheRallyEndsAfterAQuietSpell() {
        val c = RallyCounter(fps)
        var f = 0
        for (t in listOf(Team.A, Team.B, Team.A, Team.B, Team.A)) { c.shot(f, shot(t)); f += 30 }
        assertEquals(5, c.state().shots)
        assertTrue(c.state().inPlay)
        assertNull(c.tick(f + 60))
        val ended = c.endBy(f + 100)!!
        assertFalse(ended.inPlay)
        assertEquals("gap", ended.endHow)
        assertEquals(5, ended.shots)
        assertEquals(5.0, ended.average!!, 1e-9)
    }

    @Test
    fun aMissedShotIsCountedFromTheTurnRule() {
        val c = RallyCounter(fps)
        c.shot(0, shot(Team.A))
        c.shot(30, shot(Team.B))
        // B again: A's shot in between was not seen.
        c.shot(60, shot(Team.B))
        assertEquals(4, c.state().shots)
    }

    @Test
    fun aShuttlePickedUpAgainIsNotANewShotAndUnknownHittersStillCount() {
        val c = RallyCounter(fps)
        c.shot(0, shot(Team.A))
        c.shot(10, shot(Team.A, continues = true))
        c.shot(30, shot(null))
        assertEquals(2, c.state().shots)
    }

    @Test
    fun theNextRallyStartsAfreshAndTheLongestIsKept() {
        val c = RallyCounter(fps)
        for (i in 0 until 7) c.shot(i * 30, shot(if (i % 2 == 0) Team.A else Team.B))
        assertFalse(c.endBy(6 * 30 + 100)!!.inPlay)
        c.shot(6 * 30 + 300, shot(Team.B))
        val s = c.shot(6 * 30 + 330, shot(Team.A))
        assertEquals(2, s.number)
        assertEquals(2, s.shots)
        assertEquals(7, s.longest)
        assertEquals(7.0, s.average!!, 1e-9)
    }

    @Test
    fun shotsRightAfterARallyEndsAreNotPlay() {
        val c = RallyCounter(fps)
        c.shot(0, shot(Team.A))
        c.shot(30, shot(Team.B))
        val ended = c.endBy(30 + 91)!!
        assertEquals(1, ended.number)
        // Picking the shuttle up and knocking it about inside the pause counts for nothing.
        c.shot(30 + 91 + 30, shot(Team.B))
        c.shot(30 + 91 + 60, shot(Team.A))
        assertEquals(1, c.state().number)
        assertFalse(c.state().inPlay)
    }

    @Test
    fun aServeNobodyReturnsIsAPassBackNotARally() {
        val c = RallyCounter(fps)
        c.shot(0, shot(Team.A))
        assertEquals(0, c.state().number)
        assertNull(c.tick(200))
        assertEquals(0, c.state().number)
        assertNull(c.state().average)
        // The real serve after the pass, and its return, start rally 1.
        c.shot(400, shot(Team.B))
        val s = c.shot(430, shot(Team.A))
        assertEquals(1, s.number)
        assertEquals(2, s.shots)
        assertTrue(s.inPlay)
    }

    @Test
    fun theRallyKeepsWhereItsLastShotCameDownAndWhoHitIt() {
        val c = RallyCounter(fps)
        c.shot(0, LiveShots.Shot(0, null, Team.A, null, null, null, 3.0 to 10.0, startY = 2.0))
        c.shot(30, LiveShots.Shot(30, null, Team.B, null, null, null, 2.0 to 3.0))
        val ended = c.endBy(200)!!
        assertEquals(2.0 to 3.0, ended.lastLanding)
        assertEquals(Team.B, ended.lastHitter)
    }

    @Test
    fun aRallyKnowsWhereItsServeWasHitFrom() {
        val c = RallyCounter(fps)
        c.shot(0, LiveShots.Shot(0, null, null, null, null, null, null, startY = 10.5))
        assertNull(c.state().serveY)
        val s = c.shot(30, LiveShots.Shot(30, null, null, null, null, null, null, startY = 2.0))
        assertEquals(10.5, s.serveY!!, 1e-9)
    }

    @Test
    fun theShuttleComingDownEndsTheRallyOnceNothingFastFollows() {
        val r = RallyCounter(30.0)
        r.shot(0, LiveShots.Shot(0, null, Team.A, 100.0, null, null, 3.0 to 10.0, startY = 2.0))
        r.shot(30, LiveShots.Shot(30, null, Team.B, 100.0, null, null, 3.0 to 2.0))
        assertTrue(r.state().inPlay)
        assertNull(r.down(45, 2.9 to 1.5))
        assertTrue(r.state().ending)
        // Picked up and knocked back slowly: a pass, not play, and not counted in the rally.
        val pass = r.shot(60, LiveShots.Shot(60, null, Team.B, 20.0, null, null, null))
        assertFalse(pass.counted)
        assertEquals(2, pass.shots)
        val ended = r.tick(45 + (RallyCounter.CONFIRM_S * 30).toInt())
        assertNotNull(ended)
        assertFalse(ended!!.inPlay)
        assertEquals("down", ended.endHow)
        assertEquals(2.9 to 1.5, ended.lastLanding)
        // The pick-up and the knock back to the server do not start the rally again or end it twice.
        assertNull(r.tick(45 + 4 * 30))
        assertEquals(1, r.state().number)
    }

    @Test
    fun aDownWithNoRallyInPlayEndsNothing() {
        val r = RallyCounter(30.0)
        assertNull(r.down(10, 1.0 to 1.0))
        r.shot(200, LiveShots.Shot(200, null, Team.A, 100.0, null, null, 3.0 to 10.0))
        // The lone pass to the server came down: forgotten, no rally.
        assertNull(r.down(230, 3.0 to 10.0))
        assertEquals(0, r.state().number)
    }

    private fun hit(team: Team?, fromY: Double, toY: Double, z: Double = 1.0, netClear: Double? = null) =
        LiveShots.Shot(0, null, team, null, null, null, 3.0 to toY, startY = fromY, startZ = z, netClearM = netClear)

    @Test
    fun theShuttlePassedBackBetweenRalliesIsNotPlay() {
        val c = RallyCounter(fps)
        c.shot(0, hit(Team.A, 2.0, 10.0))
        c.shot(30, hit(Team.B, 11.0, 3.0))
        assertFalse(c.endBy(30 + 100)!!.inPlay)
        // Picked up near the net and pushed over to the server: not a serve.
        var s = c.shot(300, hit(Team.B, 5.8, 3.0))
        // Batted back high to the other end from the back court: struck above the waist, not a serve.
        s = c.shot(330, hit(Team.A, 1.0, 11.0, z = 2.2))
        assertEquals(2, s.passes)
        assertEquals(1, s.number)
        // The serve, from behind the short service line and low, then its return: the next rally.
        c.shot(400, hit(Team.A, 2.5, 10.5))
        s = c.shot(430, hit(Team.B, 10.5, 2.0))
        assertEquals(2, s.number)
        assertEquals(2, s.shots)
    }

    @Test
    fun twoTouchesOnOneSideEndTheRallyAsAFaultWhenCalled() {
        val c = RallyCounter(fps, callDoubleTouch = true)
        c.shot(0, hit(Team.A, 2.0, 10.0))
        c.shot(30, hit(Team.B, 11.0, 3.0))
        // A's shot comes down on A's own half without reaching the net, and A touches it again at once.
        c.shot(60, hit(Team.A, 3.0, 4.5))
        val s = c.shot(75, hit(Team.A, 4.0, 10.0))
        assertFalse(s.inPlay)
        assertEquals(Team.A, s.fault)
    }

    @Test
    fun theSameSideAgainAfterAShotOverTheNetIsAMissedReturnNotAFault() {
        val c = RallyCounter(fps)
        c.shot(0, hit(Team.A, 2.0, 10.0))
        c.shot(30, hit(Team.B, 11.0, 3.0))
        // A's shot goes over the net; B's return is missed; A hits again.
        c.shot(60, hit(Team.A, 3.0, 10.0, netClear = 0.8))
        val s = c.shot(80, hit(Team.A, 4.0, 10.0))
        assertTrue(s.inPlay)
        assertNull(s.fault)
        assertEquals(5, s.shots)
    }

    @Test
    fun twoTouchesAreOnlyCountedUnlessCalled() {
        val c = RallyCounter(fps)
        c.shot(0, hit(Team.A, 2.0, 10.0))
        c.shot(30, hit(Team.B, 11.0, 3.0))
        c.shot(60, hit(Team.A, 3.0, 4.5))
        val s = c.shot(75, hit(Team.A, 4.0, 10.0))
        assertTrue(s.inPlay)
        assertNull(s.fault)
        assertEquals(1, s.doubleTouches)
    }

    @Test
    fun aServeIntoTheNetIsAFault() {
        val c = RallyCounter(fps)
        c.shot(0, hit(Team.A, 2.0, 10.0, netClear = -0.5))
        val s = c.tick(100)!!
        assertEquals("serve into the net", s.serveEnd)
        assertFalse(s.ace)
        assertEquals(true, s.serverNear)
        assertEquals(1, s.number)
    }

    @Test
    fun aServePastTheDoublesLongServiceLineIsAFaultAndOneInTheBoxIsAnAce() {
        val out = RallyCounter(fps)
        // From the near half: the doubles box on the far half ends 0.76 m inside the back line, at 12.64 m.
        out.shot(0, hit(Team.A, 2.0, 13.1))
        assertEquals("serve out of the service court", out.tick(100)!!.serveEnd)
        val ace = RallyCounter(fps)
        ace.shot(0, hit(Team.A, 2.0, 10.5))
        val s = ace.tick(100)!!
        assertTrue(s.ace)
        // On the line is in: 12.70 is within the line's width of 12.64.
        val onLine = RallyCounter(fps)
        onLine.shot(0, hit(Team.A, 2.0, 12.70))
        assertTrue(onLine.tick(100)!!.ace)
    }

    @Test
    fun aServeFromTheHalfNotServingIsTheShuttlePassedBack() {
        val c = RallyCounter(fps)
        c.expectedServerNear = false
        c.shot(0, hit(Team.A, 2.0, 10.5))
        assertNull(c.tick(100))
        assertEquals(0, c.state().number)
    }

    @Test
    fun aServeStruckAboveTheWaistIsAFault() {
        val c = RallyCounter(fps)
        c.shot(0, hit(Team.A, 2.0, 10.5, z = 1.35))
        assertEquals("served above the waist", c.tick(100)!!.serveEnd)
    }

    @Test
    fun aShotNotPlacedOnTheCourtDoesNotOpenARally() {
        val c = RallyCounter(fps = 10.0)
        c.shot(0, LiveShots.Shot(0, null, null, null, null, null, null))
        val s = c.shot(10, LiveShots.Shot(10, null, null, null, null, null, null))
        assertEquals(0, s.number)
        assertEquals(2, s.passes)
    }

    @Test
    fun aPassAServeWaitingAndARallyAreToldApart() {
        val c = RallyCounter(fps = 10.0)
        // Picked up and knocked back from beside the net: not a serve, so a pass.
        val pass = c.shot(0, LiveShots.Shot(0, null, null, null, null, null, null, startY = 6.0))
        assertFalse(pass.inPlay || pass.serving)
        // Hit from the back of the near half: a serve, waiting for its return.
        val serve = c.shot(40, LiveShots.Shot(40, null, Team.A, null, null, null, null, startY = 2.0))
        assertTrue(serve.serving)
        assertFalse(serve.inPlay)
        val back = c.shot(55, LiveShots.Shot(55, null, Team.B, null, null, null, null, startY = 11.0))
        assertTrue(back.inPlay)
        assertFalse(back.serving)
        assertEquals(2, back.shots)
    }

    @Test
    fun aFastShotAfterARallyLookedOverMeansItWasStillOn() {
        // 7 Dec replay: a shot or two missed, the rally looked quiet, and a 257 km/h smash followed.
        val c = RallyCounter(fps)
        c.shot(0, LiveShots.Shot(0, null, Team.A, 120.0, null, null, null, startY = 2.0))
        c.shot(30, LiveShots.Shot(30, null, Team.B, 90.0, null, null, null))
        assertNull(c.tick(30 + 100))
        assertTrue(c.state().ending)
        val on = c.shot(30 + 130, LiveShots.Shot(160, null, Team.A, 257.0, null, null, null))
        assertTrue(on.inPlay)
        assertFalse(on.ending)
        assertTrue(on.counted)
        assertEquals(3, on.shots)
        assertEquals(1, on.number)
        // No end comes from the old quiet spell.
        assertNull(c.tick(30 + 100 + (RallyCounter.CONFIRM_S * fps).toInt() + 1))
        assertTrue(c.state().inPlay)
    }
}
