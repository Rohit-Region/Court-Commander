package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SelfAnswerTest {
    private val cam = CameraPose.lookAt(Vec3(3.05, -4.0, 1.7), Vec3(3.05, 7.0, 0.5), 1920, 1080, hfovDeg = 70.0)

    @Test
    fun anAnswerNeedsTwoChecksAgreeingAndNoneAgainst() {
        assertEquals(true, SelfAnswer.Votes(true, true, null).answer())
        assertEquals(false, SelfAnswer.Votes(false, false, null).answer())
        assertNull(SelfAnswer.Votes(true, null, null).answer())
        assertNull(SelfAnswer.Votes(true, true, false).answer())
        assertNull(SelfAnswer.Votes(null, null, null).answer())
    }

    @Test
    fun aRealFlightPassesPhysicsAndAZigzagFails() {
        val hit = Vec3(2.0, 3.0, 2.6)
        val v = Vec3(1.0, 20.0, 6.0)
        val n = 60
        val px = (0 until n).map { cam.project(Physics.simulate(hit, v, doubleArrayOf(it / 240.0)).single().position) }
        val real = ShuttleTrack(IntArray(n) { it }, DoubleArray(n) { px[it].u }, DoubleArray(n) { px[it].v }, 240.0)
        assertEquals(true, SelfAnswer.physics(real, cam))
        val zig = ShuttleTrack(IntArray(n) { it }, DoubleArray(n) { px[it].u + if (it % 2 == 0) 25.0 else -25.0 }, DoubleArray(n) { px[it].v }, 240.0)
        assertEquals(false, SelfAnswer.physics(zig, cam))
    }

    @Test
    fun colourIsJudgedAgainstTheHallsOwnShuttles() {
        val low = Triple(180.0, 70.0, 110.0)
        val high = Triple(220.0, 85.0, 120.0)
        assertEquals(true, SelfAnswer.colour(Triple(200.0, 78.0, 115.0), low, high))
        assertEquals(false, SelfAnswer.colour(Triple(200.0, 78.0, 131.0), low, high))
        assertNull(SelfAnswer.colour(Triple(200.0, 78.0, 125.0), low, high))
        assertNull(SelfAnswer.colour(Triple(200.0, 78.0, 115.0), null, null))
    }

    @Test
    fun aPathStartingWhereASureFlightEndedIsTheNextShot() {
        val sure = ShuttleTrack(intArrayOf(0, 10, 20), doubleArrayOf(100.0, 200.0, 300.0), doubleArrayOf(100.0, 100.0, 100.0), 240.0)
        assertEquals(true, SelfAnswer.rally(25, 60, Pixel(310.0, 105.0), Pixel(600.0, 300.0), listOf(sure), 48, 80.0))
        assertNull(SelfAnswer.rally(400, 450, Pixel(900.0, 900.0), Pixel(950.0, 950.0), listOf(sure), 48, 80.0))
    }

    @Test
    fun theSameHallMatchesAndAnotherDoesNot() {
        fun hall(seed: Int, gain: Double) = GrayFrame(320, 180, ByteArray(320 * 180) { i ->
            val x = i % 320
            val y = i / 320
            ((kotlin.math.sin(x / (10.0 + seed) + y / (17.0 + 3 * seed)) * 60 + 120) * gain).toInt().coerceIn(0, 255).toByte()
        })
        val a = HallPrint.of(hall(1, 1.0))
        assertTrue(HallPrint.likeness(a, HallPrint.of(hall(1, 0.85))) >= HallPrint.SAME_HALL)
        assertFalse(HallPrint.likeness(a, HallPrint.of(hall(7, 1.0))) >= HallPrint.SAME_HALL)
    }
}
