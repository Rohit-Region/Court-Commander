package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class ShotTrustTest {
    private fun shot(kmh: Double, hit: Vec3) = ShotFacts(0, 30, kmh, -10.0, 3.0, 0.3, hit, 3.0 to 2.0, ShotKind.SMASH)

    @Test
    fun anOrdinaryShotKeepsItsNumbers() {
        val s = shot(182.0, Vec3(3.0, 11.0, 2.6))
        assertSame(s, s.trusted())
    }

    @Test
    fun aSpeedNoClubPlayerReachesIsDropped() {
        val s = shot(346.0, Vec3(3.0, 11.0, 2.6)).trusted()
        assertNull(s.speedKmh)
        assertNull(s.launchDeg)
        assertNull(s.kind)
        assertEquals("too fast to be right", s.noSpeed)
        // Where it went still counts towards how the rally ended.
        assertEquals(3.0 to 2.0, s.landing)
    }

    @Test
    fun aFlightStartingWellOffTheCourtIsDropped() {
        // Three metres behind the far baseline: a shuttle near the lens read as far away.
        val s = shot(120.0, Vec3(4.1, 16.4, 2.0)).trusted()
        assertNull(s.speedKmh)
        assertEquals("started off the court", s.noSpeed)
    }
}
