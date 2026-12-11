package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RallyPathsTest {
    @Test
    fun everyFittedShotGetsAnArcToTheFloorAndUnfittedOnesAreLeftOut() {
        val smash = ShotFacts(0, 40, 260.0, -11.0, 2.7, 0.4, hit = Vec3(2.0, 3.0, 2.7), velocity = Vec3(5.0, 70.0, -14.0))
        val lift = ShotFacts(60, 120, 110.0, 50.0, 5.5, 2.0, hit = Vec3(3.0, 11.0, 0.8), velocity = Vec3(-0.5, -15.0, 18.0))
        val lost = ShotFacts(130, 140, null, null, null, null, noSpeed = "too few sightings")
        val arcs = Replay3D.rallyPaths(listOf(smash, lift, lost))
        assertEquals(listOf(smash, lift), arcs.map { it.first })
        arcs.forEach { (s, path) ->
            assertEquals(s.hit!!.x, path.first().x, 1e-9)
            assertEquals(0.0, path.last().z, 1e-6)
            assertTrue(path.size >= 2)
        }
    }
}
