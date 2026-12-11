package com.courtcommander.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MapWireTest {
    @Test
    fun aCourtMapCrossesToTheDisplayAsSent() {
        val m = CourtMapState(
            listOf(MapDot("P1", true, 1.234, 3.456), MapDot("P3", false, 4.5, 10.25)),
            listOf(MapLanding(0.4, 12.9, "OUT")),
        )
        val back = MapWire.decode(MapWire.encode(m))!!
        assertEquals(listOf(MapDot("P1", true, 1.23, 3.46), MapDot("P3", false, 4.5, 10.25)), back.players)
        assertEquals(m.landings, back.landings)
    }

    @Test
    fun otherMessagesAreNotAMap() {
        assertNull(MapWire.decode(ShotLine.encode(ShotLine(10, "P1", true, "Smash", 210, -12))))
        assertNull(MapWire.decode(PlayersWire.encode(emptyList())))
    }

    @Test
    fun aJumpyPlacingIsEasedAndLeavesATrail() {
        val t = MapTrails()
        t.update(listOf(MapDot("P1", true, 1.0, 2.0)))
        val (dot, trail) = t.update(listOf(MapDot("P1", true, 3.0, 2.0))).single()
        assertEquals(2.0, dot.x, 1e-9)
        assertEquals(2, trail.size)
        // A player who leaves the picture leaves the map.
        assertEquals(0, t.update(emptyList()).size)
    }

    @Test
    fun aMovementLogReadsBackAsWritten() {
        val back = MovementLog.parse(listOf("1.25,P1,1,2.10,3.40,4", "1.25,P3,0,4.00,10.20,", "broken line"))
        assertEquals(listOf(
            com.courtcommander.court.MoveSample(1.25, "P1", true, 2.1, 3.4, 4),
            com.courtcommander.court.MoveSample(1.25, "P3", false, 4.0, 10.2, null),
        ), back)
    }
}
