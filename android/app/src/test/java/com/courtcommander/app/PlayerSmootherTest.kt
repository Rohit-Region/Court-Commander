package com.courtcommander.app

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerSmootherTest {
    private fun player(x: Float, y: Float, label: String = "P1") = ShownPlayer(label, true, ShownPlayer.JOINTS.map { Offset(x, y) }, null, false)

    @Test
    fun wobbleIsEasedAndARealMoveGoesStraightThere() {
        val s = PlayerSmoother()
        s.apply(listOf(player(0.50f, 0.50f)), 0)
        val wobble = s.apply(listOf(player(0.51f, 0.50f)), 125).single().points[0]!!
        assertTrue(wobble.x in 0.501f..0.509f)
        val lunge = s.apply(listOf(player(0.70f, 0.50f)), 250).single().points[0]!!
        assertEquals(0.70f, lunge.x, 1e-6f)
    }

    @Test
    fun aPlayerMissedForAMomentStaysThenGoes() {
        val s = PlayerSmoother(holdMs = 600)
        s.apply(listOf(player(0.5f, 0.5f)), 0)
        assertEquals(1, s.apply(emptyList(), 300).size)
        assertEquals(0, s.apply(emptyList(), 900).size)
    }

    @Test
    fun aPlayerRenamedInPlaceWearsOneTag() {
        val s = PlayerSmoother(holdMs = 600)
        s.apply(listOf(player(0.5f, 0.5f, "P1"), player(0.2f, 0.6f, "P2")), 0)
        val now = s.apply(listOf(player(0.51f, 0.5f, "P4")), 125)
        // P4 is where P1 was: P1 goes at once; P2, missed elsewhere, is still held.
        assertEquals(listOf("P4", "P2"), now.map { it.label })
    }

    @Test
    fun aWalkingPlayerIsDrawnWhereTheyAreNowNotWhereTheyWere() {
        val s = PlayerSmoother()
        s.apply(listOf(player(0.50f, 0.5f)), 0, leadMs = 600)
        // Walking right at 0.02 of the picture a look; the look is 600 ms old when drawn, as long as the gap.
        val x = s.apply(listOf(player(0.52f, 0.5f)), 500, leadMs = 600).single().points[0]!!.x
        assertTrue("drawn at $x", x > 0.52f && x <= 0.52f + 0.04f)
        // Standing still: no lead.
        val still = s.apply(listOf(player(0.52f, 0.5f)), 1000, leadMs = 600).single().points[0]!!.x
        assertTrue("drawn at $still", still < 0.53f)
    }
}
