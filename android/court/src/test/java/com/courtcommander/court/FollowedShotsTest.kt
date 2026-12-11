package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FollowedShotsTest {
    private val sport = Sport.BADMINTON
    private val cam = CameraPose.lookAt(Vec3(3.05, -4.0, 2.0), Vec3(sport.width / 2, sport.length / 2, 0.0), 1920, 1080, 70.0)

    /** Where the camera sees a shot from [p0] with [v0], frame by frame from [first] at 240 fps. */
    private fun seen(p0: Vec3, v0: Vec3, seconds: Double, first: Int): List<Triple<Int, Double, Double>> {
        val n = (seconds * 240).toInt()
        return Physics.simulate(p0, v0, DoubleArray(n) { it / 240.0 }).mapIndexed { i, s ->
            val px = cam.project(s.position)
            Triple(first + i, px.u, px.v)
        }
    }

    @Test
    fun aWhiteShuttleFollowedByBrightnessGivesItsShotsAndTheirStory() {
        // Two cross-court shots a second and a half apart, and a still glint on the floor in the pause.
        val clear = seen(Vec3(1.5, 1.5, 1.2), Vec3(3.0, 19.0, 16.0), 0.9, first = 0)
        val reply = seen(Vec3(4.5, 11.5, 2.3), Vec3(-2.5, -16.0, 6.0), 0.8, first = 600)
        val byFrame = (clear + reply).associateBy { it.first }
        val tracker = ShuttleTracker(240.0)
        for (i in 0 until 900) {
            val shot = byFrame[i]
            val c = when {
                shot != null -> listOf(Candidate(shot.second, shot.third, 20))
                i in 300..420 -> listOf(Candidate(900.0, 800.0, 30))
                else -> emptyList()
            }
            tracker.add(i, c)
        }
        val shots = FollowedShots.of(tracker.tracks(), 1920, 1080)
        assertEquals("pieces ${shots.map { it.frames.first() to it.frames.last() }}", 2, shots.size)
        assertEquals(0, shots[0].frames.first())
        assertEquals(600, shots[1].frames.first())

        val stories = RallyStory.group(shots).map { RallyStory.tell(it, cam, Mode.DOUBLES, Physics.DEFAULT_VT, 0.3) }
        val speeds = stories.flatMap { it.shots }.mapNotNull { it.speedKmh }
        assertEquals(2, speeds.size)
        assertEquals(Vec3(3.0, 19.0, 16.0).norm() * 3.6, speeds[0], 5.0)
        assertTrue(stories.flatMap { it.shots }.all { it.launchDeg != null })
        assertNotNull(stories.first().shots.first().apexM)
    }
}
