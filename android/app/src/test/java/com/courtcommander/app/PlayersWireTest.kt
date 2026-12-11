package com.courtcommander.app

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayersWireTest {
    @Test
    fun playersComeBackAsSent() {
        val pts = ShownPlayer.JOINTS.indices.map { i -> if (i == 3) null else Offset(0.1f * (i % 10), 0.5f + i / 100f) }
        val sent = listOf(
            ShownPlayer("P1", true, pts, racket = 6, overhead = true),
            ShownPlayer("P3", false, pts, racket = null, overhead = false),
        )
        val back = PlayersWire.decode(PlayersWire.encode(sent))
        assertEquals(listOf("P1", "P3"), back.map { it.label })
        assertTrue(back[0].teamA && back[0].overhead)
        assertEquals(6, back[0].racket)
        assertNull(back[1].racket)
        assertNull(back[0].points[3])
        assertEquals(sent[0].points[5]!!.x, back[0].points[5]!!.x, 1e-4f)
    }

    @Test
    fun playerDataIsNeverDroppedWithLateVideo() {
        val q = LiveQueue(maxBehind = 2)
        repeat(3) { q.offer(LivePacket(0, byteArrayOf(1))) }
        q.offer(LivePacket(0, byteArrayOf(2))) // backlog dropped, skipping to a key frame
        q.offer(LivePacket(LivePacket.DATA, "{}".toByteArray()))
        assertTrue(q.take(0)!!.isData)
    }
}
