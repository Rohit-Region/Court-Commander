package com.courtcommander.app

import com.courtcommander.court.Body
import com.courtcommander.court.CameraPose
import com.courtcommander.court.NamedPlayer
import com.courtcommander.court.Pixel
import com.courtcommander.court.ShotFacts
import com.courtcommander.court.Team
import com.courtcommander.court.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AnalyseHittersTest {
    private val cam = CameraPose.lookAt(Vec3(3.05, -4.0, 1.7), Vec3(3.05, 7.0, 0.5), 1920, 1080, hfovDeg = 70.0)

    private fun player(label: String, x: Double, y: Double, handUp: Double = 1.0): NamedPlayer {
        val pts = MutableList<Pixel?>(Body.POINTS) { null }
        fun at(i: Int, dx: Double, z: Double) { pts[i] = cam.project(Vec3(x + dx, y, z)) }
        at(27, -0.15, 0.05); at(28, 0.15, 0.05)
        at(Body.LEFT_SHOULDER, -0.2, 1.45); at(Body.RIGHT_SHOULDER, 0.2, 1.45)
        at(Body.LEFT_WRIST, -0.35, 1.0); at(Body.RIGHT_WRIST, 0.3, handUp)
        return NamedPlayer(label, Team.A, Body(pts), x to y)
    }

    @Test
    fun theHitterIsTheOneWhoseHandWasNearestTheFirstSighting() {
        val p1 = player("P1", 1.5, 3.0, handUp = 2.2)
        val p2 = player("P2", 4.5, 3.0)
        val start = cam.project(Vec3(1.85, 3.1, 2.5))
        val s = ShotFacts(0, 10, null, null, null, null, startPx = start)
        assertEquals("P1", AnalyseHitters.hitterOf(listOf(p1, p2), s))
    }

    @Test
    fun withNoHandNearItIsTheOneStandingNearestTheHitPoint() {
        val p1 = player("P1", 1.5, 3.0)
        val p2 = player("P2", 4.5, 3.0)
        val s = ShotFacts(0, 10, 200.0, -10.0, 2.6, 0.3, hit = Vec3(4.2, 3.3, 2.6), startPx = Pixel(10.0, 10.0))
        assertEquals("P2", AnalyseHittersTest@this.let { AnalyseHitters.hitterOf(listOf(p1, p2), s) })
        // Nobody near at all: no hitter rather than a guess.
        assertNull(AnalyseHitters.hitterOf(listOf(p1), ShotFacts(0, 10, null, null, null, null, hit = Vec3(5.5, 11.0, 2.0))))
    }

    @Test
    fun aShotWithoutASpeedReadsWithItsHitterAndReason() {
        val s = ShotFacts(0, 10, null, null, null, null, noSpeed = "too few sightings", hitter = "P3")
        assertEquals("P3 · no speed: too few sightings", shotFacts(s))
    }
    @Test
    fun aFlightNobodyWasNearIsDroppedButOneSeenAgainAfterHidingIsKept() {
        val p1 = player("P1", 1.5, 3.0, handUp = 2.2)
        val players = listOf(p1)
        val hit = ShotFacts(0, 20, null, null, null, null, startPx = cam.project(Vec3(1.85, 3.1, 2.5)))
        // Picked up again 4 frames after it was lost, far from any hand.
        val again = ShotFacts(24, 40, null, null, null, null, startPx = Pixel(10.0, 10.0))
        // A glint on the floor a second later, nobody near it.
        val glint = ShotFacts(70, 80, null, null, null, null, startPx = Pixel(10.0, 10.0))
        val kept = AnalyseHitters.hitShots(listOf(hit, again, glint), mapOf(0 to players, 24 to players, 70 to players), continueFrames = 7)
        assertEquals(listOf(0, 24), kept.map { it.startFrame })
        assertEquals(listOf("P1", "P1"), kept.map { it.hitter })
    }

    @Test
    fun withNoPlayersSeenEveryShotIsKept() {
        val s = ShotFacts(0, 10, null, null, null, null, startPx = Pixel(10.0, 10.0))
        assertEquals(1, AnalyseHitters.hitShots(listOf(s), emptyMap(), continueFrames = 7).size)
    }

    @Test
    fun aFlightThatWouldNotFitStartingOnAFootIsDropped() {
        val p1 = player("P1", 1.5, 3.0)
        val shoe = ShotFacts(0, 20, null, null, null, null, startPx = cam.project(Vec3(1.65, 3.0, 0.05)), noSpeed = "flight did not fit")
        assertEquals(0, AnalyseHitters.hitShots(listOf(shoe), mapOf(0 to listOf(p1)), continueFrames = 7).size)
        // The same start with a fitted speed is a real shot picked up low, and is kept.
        assertEquals(1, AnalyseHitters.hitShots(listOf(shoe.copy(speedKmh = 60.0, noSpeed = null)), mapOf(0 to listOf(p1)), continueFrames = 7).size)
    }

    @Test
    fun aShotHitFromTheNearHalfGoesToTheNearPlayerEvenWithAFarHandCloser() {
        val near = player("P1", 2.0, 3.0)
        // The far player's raised hand sits nearer the first sighting in the picture.
        val far = player("P3", 2.5, 9.0, handUp = 2.4).copy(team = Team.B)
        val first = cam.project(Vec3(2.8, 9.0, 2.5))
        val s = ShotFacts(0, 20, 80.0, 10.0, 3.0, 0.5, hit = Vec3(2.2, 3.2, 1.2), startPx = first)
        assertEquals("P3", AnalyseHitters.hitterOf(listOf(near, far), s))
        assertEquals("P1", AnalyseHitters.hitShots(listOf(s), mapOf(0 to listOf(near, far)), continueFrames = 7).single().hitter)
    }

    @Test
    fun withNoHitPointTheSidesTakeTurns() {
        val near = player("P1", 2.0, 3.0, handUp = 2.2)
        val far = player("P3", 2.0, 9.0, handUp = 2.2).copy(team = Team.B)
        val players = listOf(near, far)
        val byP1 = ShotFacts(0, 20, null, null, null, null, startPx = cam.project(Vec3(2.35, 3.0, 2.5)))
        // Seen first beside P1's hand again, but P1 hit the last one: the reply was P3's, whose hand is
        // in reach too.
        val reply = ShotFacts(40, 60, null, null, null, null, startPx = cam.project(Vec3(2.35, 3.2, 2.4)))
        val named = AnalyseHitters.hitShots(listOf(byP1, reply), mapOf(0 to players, 40 to players), continueFrames = 7)
        assertEquals(listOf("P1", "P3"), named.map { it.hitter })
    }
}
