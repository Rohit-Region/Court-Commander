package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RallyStoryTest {
    private val flights get() = Golden.flights.filter { !it.name.endsWith("_unrefined") }

    private fun camera(g: GoldenFlight): CameraPose {
        val corners = (0 until 4).map { Pixel(g.corners[2 * it], g.corners[2 * it + 1]) }
        return CameraPose.fromCorners(corners, g.width, g.height, focalPx = g.focalPx)
    }

    private fun track(g: GoldenFlight) = ShuttleTrack(g.frames, g.u, g.v, g.fps)

    /** A flight seen by [cam] at [fps] from [p0] with [v0], for [seconds]. */
    private fun filmed(cam: CameraPose, p0: Vec3, v0: Vec3, seconds: Double, fps: Double = 240.0, firstFrame: Int = 0): ShuttleTrack {
        val n = (seconds * fps).toInt()
        val states = Physics.simulate(p0, v0, DoubleArray(n) { it / fps })
        val px = states.map { cam.project(it.position) }
        return ShuttleTrack(IntArray(n) { firstFrame + it }, DoubleArray(n) { px[it].u }, DoubleArray(n) { px[it].v }, fps)
    }

    @Test
    fun goldenRalliesEndAsTheirCallsOrMoreCautiously() {
        var called = 0
        for (g in flights.filter { it.trusted }) {
            val s = RallyStory.tell(listOf(track(g)), camera(g), Mode.DOUBLES, g.vt, 0.3, g.exposureS)
            println("%-26s %s by %s, fastest %s km/h (golden %s at %.0f km/h)".format(g.name, s.end, s.seen, s.fastestKmh?.let { "%.0f".format(it) }, g.verdict, g.firstSpeedKmh))
            if (s.end == RallyEnd.IN || s.end == RallyEnd.OUT) called++
            if (g.verdict == Verdict.IN) assertNotEquals(g.name, RallyEnd.OUT, s.end)
            if (g.verdict == Verdict.OUT) assertNotEquals(g.name, RallyEnd.IN, s.end)
            assertNotEquals(g.name, RallyEnd.NET, s.end)
        }
        assertTrue("no golden rally was called at all", called > 0)
    }

    @Test
    fun aShotIsDescribedBySpeedAngleApexAndNet() {
        val g = flights.first()
        val cam = camera(g)
        // A cross-court clear from the near back court: 90 km/h at about 40 degrees up. Cross-court
        // because a shot straight down the camera's own line of sight has no depth to measure.
        val v0 = Vec3(3.0, 19.0, 16.0)
        val t = filmed(cam, Vec3(1.5, 1.5, 1.2), v0, 0.9)
        val s = RallyStory.tell(listOf(t), cam, Mode.DOUBLES, Physics.DEFAULT_VT, 0.3)
        val shot = s.shots.single()
        assertEquals(v0.norm() * 3.6, shot.speedKmh!!, 5.0)
        assertEquals(Math.toDegrees(kotlin.math.atan2(16.0, kotlin.math.hypot(3.0, 19.0))), shot.launchDeg!!, 3.0)
        assertTrue("apex ${shot.apexM}", shot.apexM!! > 3.0)
        assertTrue("clears the net by ${shot.netClearanceM}", shot.netClearanceM!! > 1.0)
    }

    @Test
    fun aShotLostFlyingLowIntoTheNetEndsAtTheNet() {
        val g = flights.first()
        val cam = camera(g)
        val p0 = Vec3(2.0, 4.0, 0.8)
        val v0 = Vec3(1.5, 9.0, 1.5)
        // The full path does meet the net plane below the tape; only the first part is seen.
        val tNet = (0 until 400).map { it / 400.0 }.first { Physics.simulate(p0, v0, doubleArrayOf(it)).single().position.y >= Sport.BADMINTON.netY }
        assertTrue(Physics.simulate(p0, v0, doubleArrayOf(tNet)).single().position.z < 1.5)
        val s = RallyStory.tell(listOf(filmed(cam, p0, v0, tNet * 0.6)), cam, Mode.DOUBLES, Physics.DEFAULT_VT, 0.3)
        assertEquals(RallyEnd.NET, s.end)
    }

    @Test
    fun aTouchThatDropsOnTheTouchersOwnSideLosesThemTheRally() {
        val g = flights.first()
        val cam = camera(g)
        // A cross-court clear from the near back court, coming down deep in the far half...
        val clear = filmed(cam, Vec3(1.5, 1.5, 1.2), Vec3(3.0, 19.0, 16.0), 0.9)
        // ...touched by the far player's racket and dropped dead in front of them: a short fall, too
        // slow to be a shot, then lying still on the floor.
        val start = clear.frames.last() + 30
        val fall = filmed(cam, Vec3(3.0, 8.5, 0.4), Vec3(0.0, 0.0, -1.0), 0.2, firstFrame = start)
        val restPx = cam.project(Physics.simulate(Vec3(3.0, 8.5, 0.4), Vec3(0.0, 0.0, -1.0), doubleArrayOf(0.2)).single().position.copy(z = 0.0))
        val still = 96
        val drop = ShuttleTrack(
            fall.frames + IntArray(still) { fall.frames.last() + 1 + it },
            fall.u + DoubleArray(still) { restPx.u },
            fall.v + DoubleArray(still) { restPx.v },
            240.0,
        )
        val s = RallyStory.tell(listOf(clear, drop), cam, Mode.DOUBLES, Physics.DEFAULT_VT, 0.3)
        assertEquals(RallyEnd.OWN_SIDE, s.end)
        assertEquals(EndSeen.SEEN, s.seen)
        assertEquals(8.5, s.landing!!.second, 0.3)
        // Team A at the near end hit the clear; B, at the far end, dropped it.
        assertEquals(Team.A, s.winner(Team.A))
    }

    @Test
    fun aShotLostHighIsNotGuessed() {
        val g = flights.first()
        val cam = camera(g)
        val s = RallyStory.tell(listOf(filmed(cam, Vec3(1.5, 1.5, 1.2), Vec3(3.0, 19.0, 16.0), 0.3)), cam, Mode.DOUBLES, Physics.DEFAULT_VT, 0.3)
        assertEquals(RallyEnd.UNSEEN, s.end)
        assertNotNull(s.shots.single().speedKmh)
    }

    @Test
    fun hitsSplitOneTrackIntoShots() {
        val n = 80
        val u = DoubleArray(n) { if (it < 40) 100.0 + 10 * it else 500.0 - 8 * (it - 40) }
        val v = DoubleArray(n) { if (it < 40) 100.0 + 6 * it else 340.0 - 9 * (it - 40) }
        val parts = RallyStory.splitAtHits(ShuttleTrack(IntArray(n) { it }, u, v, 240.0))
        assertEquals(2, parts.size)
        assertEquals(40.0, parts[1].frames.first().toDouble(), 3.0)
    }

    /** A phone low behind the near baseline, upright, as people film a doubles game. */
    private val behindBaseline = CameraPose.lookAt(Vec3(3.05, -1.5, 1.2), Vec3(3.05, 9.0, 1.2), 1080, 1920, hfovDeg = 65.0)

    @Test
    fun theTopOfAClearComingTowardTheCameraIsNotAHit() {
        // Hit high from the far court, coming down in the near court; 30 fps.
        val lob = filmed(behindBaseline, Vec3(2.5, 11.0, 2.4), Vec3(-0.3, -9.0, 11.0), 1.3, fps = 30.0)
        println("clear split by turns into ${RallyStory.splitAtHits(lob).size} parts")
        val s = RallyStory.tell(listOf(lob), behindBaseline, Mode.DOUBLES, Physics.DEFAULT_VT, 0.3)
        assertEquals(1, s.shots.size)
    }

    @Test
    fun aHitBackIsStillTwoShots() {
        val out = filmed(behindBaseline, Vec3(3.0, 3.0, 1.0), Vec3(0.3, 14.0, 9.0), 0.7, fps = 30.0)
        val back = filmed(behindBaseline, Vec3(3.4, 10.5, 2.6), Vec3(-0.5, -22.0, -4.0), 0.4, fps = 30.0, firstFrame = out.frames.last() + 1)
        val one = ShuttleTrack(out.frames + back.frames, out.u + back.u, out.v + back.v, 30.0)
        val s = RallyStory.tell(listOf(one), behindBaseline, Mode.DOUBLES, Physics.DEFAULT_VT, 0.3)
        assertEquals(2, s.shots.size)
    }

    @Test
    fun shotsMoreThanASecondApartAreSeparateRallies() {
        fun t(a: Int, b: Int) = ShuttleTrack(IntArray(b - a) { a + it }, DoubleArray(b - a), DoubleArray(b - a), 30.0)
        val rallies = RallyStory.group(listOf(t(100, 130), t(0, 40), t(50, 70)))
        assertEquals(listOf(listOf(0, 50), listOf(100)), rallies.map { r -> r.map { it.frames.first() } })
    }

    @Test
    fun aShotNoFlightFitsSaysWhyItHasNoSpeed() {
        val cam = CameraPose.lookAt(Vec3(3.05, -4.0, 1.7), Vec3(3.05, 7.0, 0.5), 1920, 1080, hfovDeg = 70.0)
        // A zigzag no shuttle flight can follow.
        val n = 30
        val zig = ShuttleTrack(IntArray(n) { it }, DoubleArray(n) { 900.0 + 6 * it + if (it % 2 == 0) 30.0 else -30.0 }, DoubleArray(n) { 500.0 - 3 * it }, 240.0)
        val shot = RallyStory.tell(listOf(zig), cam, Mode.DOUBLES, Physics.DEFAULT_VT, 0.0).shots.first()
        assertEquals(null, shot.speedKmh)
        assertTrue(shot.noSpeed in listOf("no flight fits", "flight did not fit", "speed out of range", "started on the floor"))
    }
}
