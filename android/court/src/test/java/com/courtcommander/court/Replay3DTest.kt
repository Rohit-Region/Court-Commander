package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Replay3DTest {
    // A smash from high on the far side, landing near the left sideline of the near half.
    private val p0 = Vec3(1.2, 10.5, 2.6)
    private val v0 = Vec3(-0.9, -38.0, -7.0)

    @Test
    fun pathEndsOnTheFloorWhereTheFlightLands() {
        val path = Replay3D.flightPath(p0, v0)!!
        val contact = Physics.floorContact(p0, v0)!!
        assertEquals(40, path.size)
        assertEquals(p0, path.first())
        // The fit's landing point is this same floor contact, so the arc ends exactly on the call.
        assertEquals(contact.position.x, path.last().x, 1e-9)
        assertEquals(contact.position.y, path.last().y, 1e-9)
        assertEquals(0.0, path.last().z, 0.0)
        assertTrue("stays above the floor until it lands", path.dropLast(1).all { it.z > 0 })
    }

    @Test
    fun pathSurvivesTheJsonRoundTripToTheMillimetre() {
        val path = Replay3D.flightPath(p0, v0)!!
        val back = Replay3D.decode(Replay3D.encode(path))!!
        assertEquals(path.size, back.size)
        path.zip(back).forEach { (a, b) ->
            assertEquals(a.x, b.x, 5e-4)
            assertEquals(a.y, b.y, 5e-4)
            assertEquals(a.z, b.z, 5e-4)
        }
        assertNull(Replay3D.decode(doubleArrayOf(1.0, 2.0, 3.0, 4.0)))
    }

    @Test
    fun targetSitsInTheMiddleOfThePicture() {
        val cam = OrbitCamera(Vec3(3.0, 6.7, 0.0), distance = 12.0, azimuth = 0.7, elevation = 0.5)
        val (u, v) = cam.project(cam.target, 1080.0, 1920.0)!!
        assertEquals(540.0, u, 1e-6)
        assertEquals(960.0, v, 1e-6)
    }

    @Test
    fun rightSidelineShowsOnTheRightAndBehindTheCameraIsHidden() {
        val cam = OrbitCamera(Vec3(3.05, 6.7, 0.0), distance = 17.0, azimuth = 0.0, elevation = 0.55)
        val left = cam.project(Vec3(0.0, 0.0, 0.0), 1000.0, 600.0)!!
        val right = cam.project(Vec3(6.1, 0.0, 0.0), 1000.0, 600.0)!!
        val far = cam.project(Vec3(3.05, 13.4, 0.0), 1000.0, 600.0)!!
        assertTrue(left.first < right.first)
        assertTrue("the far baseline is higher up the picture", far.second < left.second)
        assertNull(cam.project(cam.position - Vec3(0.0, 1.0, 0.0), 1000.0, 600.0))
    }

    @Test
    fun landingStaysInViewForTheWholeReplay() {
        listOf(Vec3(0.02, 1.0, 0.0), Vec3(6.05, 12.9, 0.0), Vec3(3.0, 7.5, 0.0)).forEach { landing ->
            for (i in 0..50) {
                val cam = Replay3D.cameraAt(i / 50.0, landing)
                for ((w, h) in listOf(1080.0 to 1920.0, 1920.0 to 1080.0)) {
                    val (u, v) = cam.project(landing, w, h)!!
                    assertTrue("landing $landing at ${i / 50.0} in ${w}x$h: $u,$v", u in 0.0..w && v in 0.0..h)
                }
            }
        }
    }

    @Test
    fun cameraEndsLookingDownAtTheLandingFromItsSide() {
        val left = Replay3D.cameraAt(1.0, Vec3(0.1, 2.0, 0.0))
        val right = Replay3D.cameraAt(1.0, Vec3(6.0, 2.0, 0.0))
        assertEquals(0.1, left.target.x, 1e-9)
        assertEquals(2.0, left.target.y, 1e-9)
        assertTrue("swings out over the left sideline", left.position.x < 0.1)
        assertTrue("swings out over the right sideline", right.position.x > 6.0)
    }

    @Test
    fun shapesAreCutAtTheCameraInsteadOfDropped() {
        // Low over the near half looking at the far court: the near baseline is behind the camera.
        val cam = OrbitCamera(Vec3(3.05, 8.0, 0.0), distance = 4.0, azimuth = 0.0, elevation = 0.3)
        val court = listOf(Vec3(0.0, 0.0, 0.0), Vec3(6.1, 0.0, 0.0), Vec3(6.1, 13.4, 0.0), Vec3(0.0, 13.4, 0.0))
        assertTrue("near corners are behind", cam.depth(court[0]) < 0)
        val clipped = cam.clipPolygon(court)
        assertTrue(clipped.size >= 3)
        clipped.forEach { assertNotNull("every clipped corner projects", cam.project(it, 1000.0, 600.0)) }
        val seg = cam.clipSegment(court[0], court[3])!!
        assertEquals(court[3], seg.second)
        assertTrue(cam.depth(seg.first) >= 0.099)
        assertNull(cam.clipSegment(court[0], court[1]))
    }

    @Test
    fun aShotCameraFramesTheWholeFlightFromTheSide() {
        // A clear from the near half to the far back corner.
        val path = Replay3D.flightPath(Vec3(2.0, 3.0, 2.4), Vec3(1.5, 18.0, 9.0))!!
        val cam = Replay3D.shotCamera(path)
        for (p in path) {
            val (x, y) = cam.project(p, 1080.0, 1080.0)!!
            assertTrue("point $p off the picture at $x, $y", x in 0.0..1080.0 && y in 0.0..1080.0)
        }
        // Seen from beside the flight, not from straight behind it.
        assertTrue(kotlin.math.abs(cam.azimuth) > 0.6)
    }
}
