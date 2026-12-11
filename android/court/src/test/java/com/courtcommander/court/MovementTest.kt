package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class MovementTest {
    @Test
    fun aPlayerStandingStillWithWobblyFeetHasNotMoved() {
        val rnd = Random(1)
        // Four placings a second for a minute, each a few centimetres off.
        val s = (0 until 240).map { MoveSample(it / 4.0, "P1", true, 3.0 + rnd.nextDouble(-0.04, 0.04), 2.0 + rnd.nextDouble(-0.04, 0.04), 1) }
        val m = Movement.of(s).single()
        assertTrue("moved ${m.totalMetres} m", m.totalMetres < 1.0)
    }

    @Test
    fun aRunAcrossTheCourtIsMeasuredAndCountedForItsRally() {
        // 4 m along the baseline in 2 s during rally 3, then a walk back between rallies.
        val run = (0..8).map { MoveSample(it * 0.25, "P1", true, 1.0 + it * 0.5, 1.0, 3) }
        val back = (1..8).map { MoveSample(2.0 + it * 0.25, "P1", true, 5.0 - it * 0.5, 1.0, null) }
        val m = Movement.of(run + back).single()
        // The turn at the far end lasts one placing, and the middle of three takes it as a wobble:
        // a step short each way. A real lunge stays at its far point for longer than that.
        assertEquals(7.0, m.totalMetres, 0.3)
        assertEquals(m.rallyMetres, m.perRally.getValue(3), 1e-9)
        assertTrue(m.rallyMetres in 3.0..4.0)
        assertEquals(1, m.rallies)
    }

    @Test
    fun aNameSwappedForAMomentIsNotARun() {
        // P1 stands at the near left; for one placing the finder names the far player P1.
        val s = (0 until 20).map { MoveSample(it * 0.25, "P1", true, 1.0, 2.0, 1) } +
            MoveSample(5.0, "P1", true, 5.0, 11.0, 1) +
            (21 until 40).map { MoveSample(it * 0.25, "P1", true, 1.0, 2.0, 1) }
        assertTrue(Movement.of(s).single().totalMetres < 1.0)
    }

    @Test
    fun timeAtTheNetAndAtTheBackIsTold() {
        val sport = Sport.BADMINTON
        val atNet = (0 until 30).map { MoveSample(it * 0.25, "P1", true, 3.0, sport.netY - 1.0, 1) }
        val atBack = (30 until 40).map { MoveSample(it * 0.25, "P1", true, 3.0, 0.5, 1) }
        val z = Movement.of(atNet + atBack).single().zones
        assertTrue("front ${z.front}", z.front > 0.6)
        assertTrue("back ${z.back}", z.back > 0.1)
    }
}
