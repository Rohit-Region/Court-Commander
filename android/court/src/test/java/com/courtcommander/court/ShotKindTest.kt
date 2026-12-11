package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShotKindTest {
    private val net = Sport.BADMINTON.netY

    private fun kind(hitY: Double, hitZ: Double, landPast: Double, kmh: Double, deg: Double, apex: Double) =
        ShotKind.of(Vec3(3.0, hitY, hitZ), 3.0 to net + landPast, kmh, deg, apex)

    @Test
    fun eachShotIsNamedFromWhereItWasHitAndHowItFlew() {
        assertEquals(ShotKind.SMASH, kind(hitY = 2.5, hitZ = 2.6, landPast = 3.0, kmh = 220.0, deg = -14.0, apex = 2.6))
        assertEquals(ShotKind.DROP, kind(hitY = 1.5, hitZ = 2.5, landPast = 1.5, kmh = 70.0, deg = -3.0, apex = 2.5))
        assertEquals(ShotKind.CLEAR, kind(hitY = 1.0, hitZ = 2.5, landPast = 6.0, kmh = 150.0, deg = 25.0, apex = 6.0))
        assertEquals(ShotKind.NET_SHOT, kind(hitY = net - 1.0, hitZ = 0.9, landPast = 1.0, kmh = 20.0, deg = 30.0, apex = 1.8))
        assertEquals(ShotKind.LIFT, kind(hitY = net - 1.5, hitZ = 0.7, landPast = 6.0, kmh = 80.0, deg = 50.0, apex = 6.5))
        assertEquals(ShotKind.DRIVE, kind(hitY = 4.0, hitZ = 1.6, landPast = 4.0, kmh = 140.0, deg = 2.0, apex = 1.9))
    }

    @Test
    fun aSlowShotHitDownIsADropNotASmash() {
        assertEquals(ShotKind.DROP, kind(hitY = 2.0, hitZ = 2.4, landPast = 2.0, kmh = 80.0, deg = -15.0, apex = 2.4))
    }

    @Test
    fun farSideAndBackwardsShotsAreNotNamed() {
        // Hit from the far half.
        assertNull(ShotKind.of(Vec3(3.0, net + 3.0, 2.6), 3.0 to 2.0, 220.0, -14.0, 2.6))
        // Seen falling back on the hitter's own side: a mishit or a pick-up.
        assertNull(ShotKind.of(Vec3(3.0, 3.0, 1.0), 3.0 to 2.0, 15.0, 10.0, 1.4))
    }

    @Test
    fun aShotBetweenNamesTakesTheNearestOne() {
        // Mid-height, rising gently to the middle of the far half: a push or a defensive block.
        assertEquals(ShotKind.PUSH, kind(hitY = 4.0, hitZ = 1.6, landPast = 3.5, kmh = 50.0, deg = 20.0, apex = 3.0))
        // Overhead, flat and slow, short: a drop that did not go down at once.
        assertEquals(ShotKind.DROP, kind(hitY = 1.5, hitZ = 2.3, landPast = 2.0, kmh = 40.0, deg = 2.0, apex = 2.4))
        // Underarm from mid-court, high and deep: a lift.
        assertEquals(ShotKind.LIFT, kind(hitY = 4.0, hitZ = 1.0, landPast = 5.5, kmh = 60.0, deg = 40.0, apex = 5.0))
        // Fast and steeply down from mid-height: a smash, even not overhead.
        assertEquals(ShotKind.SMASH, kind(hitY = 3.0, hitZ = 1.7, landPast = 3.0, kmh = 150.0, deg = -20.0, apex = 1.7))
    }

    // End to end: shots filmed by a real camera pose, followed by the rally story.

    private fun camera(): CameraPose {
        val g = Golden.flights.first { !it.name.endsWith("_unrefined") }
        val corners = (0 until 4).map { Pixel(g.corners[2 * it], g.corners[2 * it + 1]) }
        return CameraPose.fromCorners(corners, g.width, g.height, focalPx = g.focalPx)
    }

    /** The shot from [p0] with [v0] as the camera sees it at 240 fps, until it is [stopZ] from the floor. */
    private fun filmed(cam: CameraPose, p0: Vec3, v0: Vec3, stopZ: Double = 0.3): ShuttleTrack {
        val fps = 240.0
        val times = DoubleArray(fps.toInt() * 3) { it / fps }
        val states = Physics.simulate(p0, v0, times).takeWhile { it.position.z > stopZ }
        val px = states.map { cam.project(it.position) }
        return ShuttleTrack(IntArray(px.size) { it }, DoubleArray(px.size) { px[it].u }, DoubleArray(px.size) { px[it].v }, fps)
    }

    private fun story(p0: Vec3, v0: Vec3): ShotFacts {
        val cam = camera()
        return RallyStory.tell(listOf(filmed(cam, p0, v0)), cam, Mode.DOUBLES, Physics.DEFAULT_VT, 0.3).shots.single()
    }

    @Test
    fun aFilmedSmashFromTheNearHalfIsNamed() {
        // About 200 km/h, 12 degrees down, cross-court from 2.6 m up.
        val s = story(Vec3(2.0, 3.5, 2.6), Vec3(8.0, 53.0, -11.5))
        assertTrue("speed ${s.speedKmh}", s.speedKmh!! > ShotKind.SMASH_KMH)
        assertEquals(ShotKind.SMASH, s.kind)
    }

    @Test
    fun aFilmedLiftFromTheNearFrontCourtIsNamed() {
        val p0 = Vec3(4.5, net - 1.5, 0.7)
        val v0 = Vec3(-1.5, 13.0, 16.0)
        val landing = Physics.floorContact(p0, v0)!!.position
        assertTrue("the test lift must land deep, landed ${landing.y}", landing.y - net >= ShotKind.DEEP_M)
        assertEquals(ShotKind.LIFT, story(p0, v0).kind)
    }

    @Test
    fun aFilmedShotFromTheFarHalfIsMeasuredButNotNamed() {
        val s = story(Vec3(4.0, net + 3.5, 2.6), Vec3(-6.0, -45.0, -9.0))
        assertTrue(s.farSide)
        assertNull(s.kind)
    }
}
