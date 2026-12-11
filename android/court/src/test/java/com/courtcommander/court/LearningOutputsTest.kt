package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LearningOutputsTest {
    private val cam = CameraPose.lookAt(Vec3(3.05, -4.0, 1.7), Vec3(3.05, 7.0, 0.5), 1920, 1080, hfovDeg = 70.0)

    private fun chainsWith(red: Double): ShuttleChains {
        val sc = ShuttleChains(240.0, 1920)
        val hit = Vec3(2.0, 3.0, 2.6)
        val v = Vec3(1.0, 20.0, 6.0)
        for (f in 0 until 200) {
            val p = Physics.simulate(hit, v, doubleArrayOf(f / 240.0)).single().position
            val px = cam.project(p)
            sc.add(f, listOf(Candidate(px.u, px.v, 30, 0.6, 0.0, 205.0, red, 70.0)))
        }
        return sc
    }

    @Test
    fun aClearShuttleFlightTeachesTheHallItsColourAndIsNotAskedAbout() {
        val sc = chainsWith(red = 112.0)
        assertEquals(1, sc.flights().size)
        val sure = sc.sureColours()
        assertEquals(1, sure.size)
        assertEquals(205.0, sure.single().first().first, 1e-9)
        assertEquals(70.0, sure.single().first().second, 1e-9)
        assertTrue(sc.unsure().isEmpty())
    }

    @Test
    fun aRedderPathNearTheLineIsAskedAboutNotLearnedFrom() {
        // Redder than a shuttle, like a racket frame or a glint: the score is unsure.
        val sc = chainsWith(red = 131.0)
        assertTrue(sc.sureColours().isEmpty())
        val unsure = sc.unsure(0.0, 0.6)
        assertTrue(unsure.isNotEmpty())
        assertEquals(9, unsure.first().features.size)
    }
}
