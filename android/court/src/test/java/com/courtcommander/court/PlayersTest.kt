package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayersTest {
    private val sport = Sport.BADMINTON
    private val cam = CameraPose.lookAt(Vec3(3.05, -4.0, 2.0), Vec3(3.05, 6.7, 0.0), 1920, 1080, hfovDeg = 70.0)

    /** A standing person at a floor spot, as the camera sees them: feet, hips, shoulders, nose and wrists. */
    private fun person(x: Double, y: Double, leftWristUp: Double = 1.0, rightWristUp: Double = 1.0): Body {
        val pts = MutableList<Pixel?>(Body.POINTS) { null }
        fun at(i: Int, dx: Double, z: Double) { pts[i] = cam.project(Vec3(x + dx, y, z)) }
        at(27, -0.15, 0.05); at(28, 0.15, 0.05)
        at(Body.LEFT_HIP, -0.15, 0.95); at(Body.RIGHT_HIP, 0.15, 0.95)
        at(Body.LEFT_SHOULDER, -0.2, 1.45); at(Body.RIGHT_SHOULDER, 0.2, 1.45)
        at(Body.NOSE, 0.0, 1.65)
        at(Body.LEFT_WRIST, -0.35, leftWristUp); at(Body.RIGHT_WRIST, 0.35, rightWristUp)
        return Body(pts)
    }

    @Test
    fun doublesPlayersAreNamedByHalfAndLeftToRight() {
        val bodies = listOf(person(4.5, 10.0), person(1.5, 3.0), person(1.5, 10.5), person(4.5, 2.5))
        val named = PlayerNames.name(bodies, cam, nearTeam = Team.A, doubles = true)
        assertEquals(listOf("P1", "P2", "P3", "P4"), named.map { it.label })
        assertEquals(1.5, named[0].floor!!.first, 0.05)
        assertEquals(4.5, named[1].floor!!.first, 0.05)
        assertEquals(Team.B, named[2].team)
        assertEquals(1.5, named[2].floor!!.first, 0.05)
    }

    @Test
    fun afterTheEndsChangeTeamAKeepsItsNamesOnTheFarHalf() {
        val named = PlayerNames.name(listOf(person(3.0, 3.0), person(3.0, 10.0)), cam, nearTeam = Team.B, doubles = false)
        assertEquals("P2", named.first { it.floor!!.second < sport.netY }.label)
        assertEquals("P1", named.first { it.floor!!.second > sport.netY }.label)
    }

    @Test
    fun someoneWaitingBesideTheCourtIsNotAPlayer() {
        val named = PlayerNames.name(listOf(person(3.0, 3.0), person(9.5, 5.0), person(3.0, 10.0)), cam, nearTeam = Team.A, doubles = false)
        assertEquals(2, named.size)
        assertTrue(named.all { it.floor!!.first in 0.0..sport.width })
    }

    @Test
    fun theRacketHandIsTheOneThatMoves() {
        val hands = RacketHands()
        var result = emptyMap<String, Int>()
        for (i in 0 until 40) {
            val swing = if (i % 2 == 0) 0.6 else 1.9
            result = hands.update(PlayerNames.name(listOf(person(3.0, 3.0, rightWristUp = swing)), cam, Team.A, doubles = false))
        }
        assertEquals(Body.RIGHT_WRIST, result["P1"])
        assertTrue(RacketHands.overhead(person(3.0, 3.0, rightWristUp = 2.1), Body.RIGHT_WRIST))
        assertFalse(RacketHands.overhead(person(3.0, 3.0, rightWristUp = 1.0), Body.RIGHT_WRIST))
    }

    @Test
    fun aRacketBesideAWristPicksThatHandAndItSticks() {
        val hands = RacketHands()
        val still = person(3.0, 3.0)
        val p = PlayerNames.name(listOf(still), cam, Team.A, doubles = false)
        val leftHand = still.points[Body.LEFT_WRIST]!!
        // Just past the left hand, and a shoe-level box far from either wrist that must not count.
        val racket = Pixel(leftHand.u - 15, leftHand.v - 30)
        val shoe = cam.project(Vec3(5.5, 2.0, 0.0))
        var result = emptyMap<String, Int>()
        repeat(3) { result = hands.update(p, listOf(racket, shoe)) }
        assertEquals(Body.LEFT_WRIST, result["P1"])
        // A few rackets misread in the other hand do not flip it.
        val rightHand = still.points[Body.RIGHT_WRIST]!!
        repeat(4) { result = hands.update(p, listOf(Pixel(rightHand.u + 15, rightHand.v - 30))) }
        assertEquals(Body.LEFT_WRIST, result["P1"])
        // A clear run does.
        repeat(10) { result = hands.update(p, listOf(Pixel(rightHand.u + 15, rightHand.v - 30))) }
        assertEquals(Body.RIGHT_WRIST, result["P1"])
    }

    @Test
    fun handsHeldTogetherSayNothing() {
        val hands = RacketHands()
        val pts = person(3.0, 3.0).points.toMutableList()
        pts[Body.RIGHT_WRIST] = pts[Body.LEFT_WRIST]!!.let { Pixel(it.u + 4, it.v) }
        val body = Body(pts)
        val p = PlayerNames.name(listOf(body), cam, Team.A, doubles = false)
        val r = pts[Body.LEFT_WRIST]!!.let { Pixel(it.u, it.v - 30) }
        repeat(5) { hands.update(p, listOf(r)) }
        assertEquals(null, hands.update(p, listOf(r))["P1"])
    }

    @Test
    fun partnersWhoCrossKeepTheirNames() {
        val namer = PlayerNamer()
        var named = emptyList<NamedPlayer>()
        // Team A's two players start left and right on the near half, then walk past each other.
        for (step in 0..10) {
            val a = 1.5 + 3.0 * step / 10
            val b = 4.5 - 3.0 * step / 10
            named = namer.name(listOf(person(a, 3.0), person(b, 2.5)), cam, Team.A, doubles = true, timeS = step * 0.125)
        }
        val p1 = named.first { it.label == "P1" }
        // P1 started on the left at 1.5 m and is now on the right.
        assertEquals(4.5, p1.floor!!.first, 0.1)
    }

    @Test
    fun aPlayerHiddenForAMomentGetsTheirNameBack() {
        val namer = PlayerNamer()
        namer.name(listOf(person(1.5, 3.0), person(4.5, 2.5)), cam, Team.A, doubles = true, timeS = 0.0)
        // P1 hidden: P2 alone keeps P2.
        val alone = namer.name(listOf(person(4.4, 2.5)), cam, Team.A, doubles = true, timeS = 0.5)
        assertEquals("P2", alone.single().label)
        val back = namer.name(listOf(person(1.6, 3.0), person(4.4, 2.5)), cam, Team.A, doubles = true, timeS = 1.0)
        assertEquals("P1", back.first { it.floor!!.first < 3 }.label)
    }

    @Test
    fun aChangeOfEndsNamesAfresh() {
        val namer = PlayerNamer()
        namer.name(listOf(person(3.0, 3.0), person(3.0, 10.0)), cam, Team.A, doubles = false, timeS = 0.0)
        val after = namer.name(listOf(person(3.0, 3.0), person(3.0, 10.0)), cam, Team.B, doubles = false, timeS = 60.0)
        assertEquals("P2", after.first { it.floor!!.second < sport.netY }.label)
    }

    @Test
    fun `a player missed for a look is held briefly, then let go`() {
        val hold = PlayerHold(holdS = 0.5)
        fun p(label: String, y: Double) = NamedPlayer(label, Team.A, Body(List(Body.POINTS) { null }), 1.0 to y)
        hold.apply(listOf(p("P1", 2.0), p("P2", 3.0)), 0.0)
        // P2 hidden behind P1: still on the map where last seen, after the players actually found.
        assertEquals(listOf("P1", "P2"), hold.apply(listOf(p("P1", 2.1)), 0.25).map { it.label })
        assertEquals(3.0, hold.apply(listOf(p("P1", 2.2)), 0.4).last().floor!!.second, 0.0)
        assertEquals(listOf("P1"), hold.apply(listOf(p("P1", 2.3)), 0.6).map { it.label })
    }

    @Test
    fun somethingTooSmallForWhereItStandsIsNotAPlayer() {
        // A real player on the near left, and a "person" by the wall a metre past the left sideline
        // whose shoulders sit barely above its feet: a bag, or a figure in the mural.
        val wall = MutableList<Pixel?>(Body.POINTS) { null }
        val foot = cam.project(Vec3(-0.6, 2.0, 0.05))
        wall[27] = foot; wall[28] = Pixel(foot.u + 10, foot.v)
        wall[Body.LEFT_SHOULDER] = Pixel(foot.u, foot.v - 25); wall[Body.RIGHT_SHOULDER] = Pixel(foot.u + 10, foot.v - 25)
        val named = PlayerNames.name(listOf(person(1.5, 2.5), Body(wall)), cam, Team.B, doubles = true)
        assertEquals(1, named.size)
        assertEquals(1.5, named[0].floor!!.first, 0.2)
    }

    @Test
    fun someoneByTheWallPastTheSidelineIsNotAPlayer() {
        val named = PlayerNames.name(listOf(person(1.5, 2.5), person(-1.3, 2.5)), cam, Team.B, doubles = true)
        assertEquals(1, named.size)
    }
}
