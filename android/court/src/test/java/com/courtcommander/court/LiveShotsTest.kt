package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveShotsTest {
    private val cam = CameraPose.lookAt(Vec3(3.05, -4.0, 1.7), Vec3(3.05, 7.0, 0.5), 1920, 1080, hfovDeg = 70.0)
    private val fps = 30.0

    /** A standing player at a floor spot with the right hand raised to [handZ]. */
    private fun player(x: Double, y: Double, handZ: Double): Body {
        val pts = MutableList<Pixel?>(Body.POINTS) { null }
        fun at(i: Int, dx: Double, z: Double) { pts[i] = cam.project(Vec3(x + dx, y, z)) }
        at(27, -0.15, 0.05); at(28, 0.15, 0.05)
        at(Body.LEFT_HIP, -0.15, 0.95); at(Body.RIGHT_HIP, 0.15, 0.95)
        at(Body.LEFT_SHOULDER, -0.2, 1.45); at(Body.RIGHT_SHOULDER, 0.2, 1.45)
        at(Body.NOSE, 0.0, 1.65)
        at(Body.LEFT_WRIST, -0.35, 1.0); at(Body.RIGHT_WRIST, 0.3, handZ)
        return Body(pts)
    }

    /** What the yellow detector reports for a shuttle in flight: a small, bright, yellow, not-red spot. */
    private fun spot(p: Pixel) = Candidate(p.u, p.v, area = 30, yellow = 0.45, dark = 0.0, luma = 205.0, red = 112.0)

    @Test
    fun aSmashOffTheNearPlayersRacketIsReportedWithHitterSpeedAndName() {
        val body = player(2.0, 3.0, handZ = 2.2)
        val named = PlayerNames.name(listOf(body), cam, Team.A, doubles = false)
        val live = LiveShots(fps, 1920)
        val hit = Vec3(2.3, 3.0, 2.2 + 0.45)
        val dir = Vec3(4.0 - 2.3, 10.5 - 3.0, 0.0).normalized()
        val s = 260 / 3.6
        val r = Math.toRadians(-11.0)
        val v = Vec3(dir.x * s * Math.cos(r), dir.y * s * Math.cos(r), s * Math.sin(r))
        val shots = ArrayList<LiveShots.Shot>()
        for (frame in 0 until 30) {
            live.players(frame, LiveShots.Seen(named, mapOf("P1" to Body.RIGHT_WRIST)))
            val t = (frame - 10) / fps + 0.012
            val cands = if (frame < 10) emptyList() else {
                val p = Physics.simulate(hit, v, doubleArrayOf(t)).single().position
                if (p.z > 0) listOf(spot(cam.project(p))) else emptyList()
            }
            shots += live.add(frame, cands, cam)
        }
        assertEquals(1, shots.size)
        // Landed by the last picture: nothing in flight now, so no trail.
        assertNull(live.trail())
        val shot = shots.single()
        assertEquals("P1", shot.hitter)
        assertNotNull(shot.speedKmh)
        assertEquals(260.0, shot.speedKmh!!, 260 * 0.15)
        assertEquals(ShotKind.SMASH, shot.kind)
        // Reported about a quarter of a second into the flight, not when it ends.
        assertTrue(shot.startFrame in 10..12)
    }

    @Test
    fun aShotIsReportedOnceHoweverLongTheFollowerHoldsIt() {
        val body = player(2.0, 3.0, handZ = 2.2)
        val named = PlayerNames.name(listOf(body), cam, Team.A, doubles = false)
        val live = LiveShots(fps, 1920)
        val hit = Vec3(2.3, 3.0, 2.2 + 0.45)
        val dir = Vec3(4.0 - 2.3, 10.5 - 3.0, 0.0).normalized()
        val s = 260 / 3.6
        val r = Math.toRadians(-11.0)
        val v = Vec3(dir.x * s * Math.cos(r), dir.y * s * Math.cos(r), s * Math.sin(r))
        val shots = ArrayList<LiveShots.Shot>()
        // Well past the few seconds a flight's start is remembered for, while the follower may still hold it.
        for (frame in 0 until (8 * fps).toInt()) {
            live.players(frame, LiveShots.Seen(named, mapOf("P1" to Body.RIGHT_WRIST)))
            val t = (frame - 10) / fps + 0.012
            val cands = if (frame < 10) emptyList() else {
                val p = Physics.simulate(hit, v, doubleArrayOf(t)).single().position
                if (p.z > 0) listOf(spot(cam.project(p))) else emptyList()
            }
            shots += live.add(frame, cands, cam)
        }
        assertEquals(1, shots.count { !it.continues })
    }

    @Test
    fun aRealFlightNobodyWasSeenHittingStillCountsWithItsOwnSpeed() {
        // The only player seen is nowhere near; the hitter was hidden behind someone or off the picture.
        val named = PlayerNames.name(listOf(player(5.5, 2.0, handZ = 1.0)), cam, Team.A, doubles = false)
        val live = LiveShots(fps, 1920)
        val hit = Vec3(1.0, 8.0, 2.5)
        val v = Vec3(0.5, -12.0, 4.0)
        val shots = ArrayList<LiveShots.Shot>()
        for (frame in 0 until 30) {
            live.players(frame, LiveShots.Seen(named, emptyMap()))
            val p = Physics.simulate(hit, v, doubleArrayOf(frame / fps + 0.01)).single().position
            shots += live.add(frame, if (p.z > 0) listOf(spot(cam.project(p))) else emptyList(), cam)
        }
        val shot = shots.single()
        assertNull(shot.hitter)
        assertTrue(shot.fromFlight)
        assertEquals(v.norm() * 3.6, shot.speedKmh!!, v.norm() * 3.6 * 0.25)
        // Hit from the far half: a serve from there would say the far team won the rally before.
        assertTrue(shot.startY!! > Sport.BADMINTON.netY)
    }

    @Test
    fun somethingSlidingAlongTheFloorIsNotAShot() {
        fun slide(court: CameraPose?, seen: Boolean): List<LiveShots.Shot> {
            val named = PlayerNames.name(listOf(player(5.5, 2.0, handZ = 1.0)), cam, Team.A, doubles = false)
            val live = LiveShots(fps, 1920)
            val shots = ArrayList<LiveShots.Shot>()
            for (frame in 0 until 30) {
                if (seen) live.players(frame, LiveShots.Seen(named, emptyMap()))
                // A yellow shoe dragged across the floor: shuttle-sized and yellow, but it never flies.
                val p = Vec3(1.0 + frame * 0.12, 6.0 - frame * 0.05, 0.05)
                shots += live.add(frame, listOf(spot(cam.project(p))), court)
            }
            return shots
        }
        assertEquals(0, slide(cam, seen = true).size)
        assertEquals(0, slide(cam, seen = false).size)
    }

    @Test
    fun withoutACourtAFlightCountsWithNobodyToLookFor() {
        val live = LiveShots(fps, 1920)
        val hit = Vec3(1.0, 8.0, 2.5)
        val v = Vec3(0.5, -12.0, 4.0)
        val shots = ArrayList<LiveShots.Shot>()
        for (frame in 0 until 30) {
            val p = Physics.simulate(hit, v, doubleArrayOf(frame / fps + 0.01)).single().position
            shots += live.add(frame, if (p.z > 0) listOf(spot(cam.project(p))) else emptyList(), null)
        }
        assertEquals(1, shots.size)
        assertNull(shots.single().hitter)
    }

    @Test
    fun theTrailFollowsTheShuttleWhileItFlies() {
        val live = LiveShots(fps, 1920)
        val hit = Vec3(1.0, 8.0, 2.5)
        val v = Vec3(0.5, -12.0, 6.0)
        var trail: List<Pixel>? = null
        var last: Pixel? = null
        for (frame in 0 until 12) {
            val p = cam.project(Physics.simulate(hit, v, doubleArrayOf(frame / fps + 0.01)).single().position)
            live.add(frame, listOf(spot(p)), cam)
            trail = live.trail()
            last = p
        }
        assertNotNull(trail)
        assertEquals(last!!.u, trail!!.last().u, 1e-9)
        assertTrue(trail.size in 5..12)
    }

    @Test
    fun aShuttleLostBehindAPlayerAndFoundAgainIsTheSameShot() {
        val live = LiveShots(fps, 1920)
        val hit = Vec3(1.0, 8.0, 2.5)
        val v = Vec3(0.5, -12.0, 6.0)
        val shots = ArrayList<LiveShots.Shot>()
        for (frame in 0 until 40) {
            // Hidden for frames 14 to 17.
            val p = cam.project(Physics.simulate(hit, v, doubleArrayOf(frame / fps + 0.01)).single().position)
            val seen = frame !in 14..17 && Physics.simulate(hit, v, doubleArrayOf(frame / fps + 0.01)).single().position.z > 0
            shots += live.add(frame, if (seen) listOf(spot(p)) else emptyList(), null)
        }
        assertTrue(shots.isNotEmpty())
        assertEquals(1, shots.count { !it.continues })
    }

    @Test
    fun aShuttleHitBackIsANewShotNotAContinuation() {
        val live = LiveShots(fps, 1920)
        // A clear from the near half to the far back court, then hit back from where it got to.
        val out1 = Vec3(2.0, 3.0, 2.6)
        val v1 = Vec3(0.5, 14.0, 9.0)
        val shots = ArrayList<LiveShots.Shot>()
        var turnAt: Vec3? = null
        for (frame in 0 until 70) {
            val t = frame / fps + 0.01
            val pos = if (frame < 30) {
                Physics.simulate(out1, v1, doubleArrayOf(t)).single().position.also { if (frame == 29) turnAt = it }
            } else {
                Physics.simulate(turnAt!!, Vec3(-0.5, -16.0, 7.0), doubleArrayOf((frame - 30) / fps + 0.01)).single().position
            }
            shots += live.add(frame, if (pos.z > 0) listOf(spot(cam.project(pos))) else emptyList(), null)
        }
        assertEquals(2, shots.count { !it.continues })
    }

    /** A player lunging across the court with a yellow shoe on the right foot; [withPlayers] false hides them from the pose finder. */
    private fun shoeSlide(withPlayers: Boolean): List<LiveShots.Shot> {
        val live = LiveShots(fps, 1920)
        val shots = ArrayList<LiveShots.Shot>()
        // Without players the court is left out, so the shoe reaches the shot rules at all.
        val court = if (withPlayers) cam else null
        for (frame in 0 until 30) {
            val x = 0.8 + 0.15 * frame
            val body = player(x, 2.5, handZ = 1.0)
            if (withPlayers) live.players(frame, LiveShots.Seen(PlayerNames.name(listOf(body), cam, Team.A, doubles = false), emptyMap()))
            val shoe = cam.project(Vec3(x + 0.15, 2.5, 0.05))
            shots += live.add(frame, if (frame < 22) listOf(spot(shoe)) else emptyList(), court)
        }
        return shots
    }

    @Test
    fun aYellowShoeMovingWithAPlayersFootIsNotAShot() {
        // The yellow follower alone takes the moving shoe for a flight...
        assertEquals(1, shoeSlide(withPlayers = false).size)
        // ...but where the players are seen, it sits on a foot all the way.
        assertEquals(0, shoeSlide(withPlayers = true).size)
    }
}
