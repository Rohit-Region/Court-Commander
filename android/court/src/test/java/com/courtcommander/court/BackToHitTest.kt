package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackToHitTest {
    /** A clear struck from the far half: where it is 0.6 s on, worked back, gives the hit again. */
    @Test
    fun aClearWorkedBackFromMidFlightFindsItsHit() {
        val hitAt = Vec3(3.0, 12.0, 2.2)
        val off = Vec3(0.0, -22.0, 14.0)
        val later = Physics.simulate(hitAt, off, doubleArrayOf(0.6))[0]
        val back = Physics.backToHit(later.position, later.velocity)
        assertNotNull(back)
        assertEquals(off.norm(), back!!.velocity.norm(), off.norm() * 0.02)
        assertEquals(hitAt.y, back.position.y, 0.1)
    }

    /** A lift struck low near the net, at 1.2 m: worked back to a low racket there, its speed comes back within a tenth. */
    @Test
    fun aLiftNearTheNetIsWorkedBackToALowRacket() {
        val off = Vec3(0.0, -14.0, 16.0)
        val later = Physics.simulate(Vec3(3.0, 8.5, 1.2), off, doubleArrayOf(0.8))[0]
        val back = Physics.backToHitAtRacket(later.position, later.velocity)
        assertNotNull(back)
        val ratio = back!!.velocity.norm() / off.norm()
        assertTrue("speed ratio $ratio", ratio in 0.9..1.1)
    }

    /** A clear from the back court keeps the overhead racket height. */
    @Test
    fun aClearFromTheBackKeepsTheHighRacket() {
        val off = Vec3(0.0, -22.0, 14.0)
        val later = Physics.simulate(Vec3(3.0, 12.5, 2.2), off, doubleArrayOf(0.6))[0]
        val back = Physics.backToHitAtRacket(later.position, later.velocity)
        assertEquals(off.norm(), back!!.velocity.norm(), off.norm() * 0.03)
    }

    /** A smash falls all the way, so going back it never comes down through racket height: no speed is made up. */
    @Test
    fun aSmashNeverSeenOffTheRacketGetsNoHitHeight() {
        val later = Physics.simulate(Vec3(2.0, 11.0, 2.8), Vec3(0.0, -60.0, -8.0), doubleArrayOf(0.12))[0]
        val back = Physics.backToHit(later.position, later.velocity)
        // Either nothing, or only where it left the court area: never a racket-height hit inside it.
        if (back != null) assertTrue(back.position.y > Sport.BADMINTON.length || back.position.z > 2.2)
    }

    /** A path no shuttle could fly runs away going back, and is turned down rather than given a speed. */
    @Test
    fun aRunawayPathGivesNoHit() = assertNull(Physics.backToHit(Vec3(3.0, 6.0, 8.0), Vec3(0.0, -120.0, 0.0)))
}
