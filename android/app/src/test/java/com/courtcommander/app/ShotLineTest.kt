package com.courtcommander.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShotLineTest {
    @Test
    fun aShotComesBackAsSentAndReadsAsOneLine() {
        val l = ShotLine(120, "P3", false, "SMASH", 288, -12)
        val back = ShotLine.decode(ShotLine.encode(l))
        assertEquals(l, back)
        assertEquals("P3 · SMASH · ~288 km/h · -12°", back!!.text)
    }

    @Test
    fun aShotKeepsItsNumberInTheRally() {
        val l = ShotLine(300, "P1", true, "CLEAR", 140, 30, n = 4)
        val back = ShotLine.decode(ShotLine.encode(l))
        assertEquals(l, back)
        assertEquals("Shot 4 · P1 · CLEAR · ~140 km/h · 30°", back!!.text)
    }

    @Test
    fun aShotWithNoHitterOrSpeedStillReads() {
        assertEquals("? · SHOT", ShotLine(5, null, null, null, null, null).text)
    }

    @Test
    fun playerDataIsNotMistakenForAShot() {
        assertNull(ShotLine.decode(PlayersWire.encode(emptyList())))
    }

    @Test
    fun onlyTheNewestFewAreKept() {
        var list = emptyList<ShotLine>()
        for (i in 1..6) list = ShotLine.keep(list, ShotLine(i, "P1", true, null, null, null))
        assertEquals(listOf(3, 4, 5, 6), list.map { it.frame })
    }

    @Test
    fun theShuttleMarkComesBackAndIsNotAShot() {
        val m = ShuttleMark(listOf(androidx.compose.ui.geometry.Offset(0.1f, 0.2f), androidx.compose.ui.geometry.Offset(0.15f, 0.25f)), androidx.compose.ui.geometry.Offset(0.5f, 0.9f))
        val text = ShuttleMark.encode(m)
        assertEquals(m.trail.last().x, ShuttleMark.decode(text)!!.trail.last().x, 1e-4f)
        assertEquals(0.9f, ShuttleMark.decode(text)!!.landing!!.y, 1e-4f)
        assertNull(ShotLine.decode(text))
        assertNull(ShuttleMark.decode(ShotLine.encode(ShotLine(1, null, null, null, null, null))))
    }

    @Test
    fun theRallyCountComesBackAndIsNotMistakenForAnythingElse() {
        val r = RallyLine(12, 7, true, 21, 6.43)
        val text = RallyLine.encode(r)
        val back = RallyLine.decode(text)!!
        assertEquals(12, back.number)
        assertEquals(7, back.shots)
        assertEquals(6.4, back.average!!, 1e-9)
        assertNull(ShotLine.decode(text))
        assertNull(ShuttleMark.decode(text))
        assertNull(RallyLine.decode(ShotLine.encode(ShotLine(1, null, null, null, null, null))))
    }

    @Test
    fun aShotWithoutASpeedSaysWhy() {
        val l = ShotLine(9, "P2", false, null, null, null, "hitter not found")
        assertEquals("P2 · SHOT · no speed: hitter not found", l.text)
        assertEquals(l, ShotLine.decode(ShotLine.encode(l)))
    }
}
