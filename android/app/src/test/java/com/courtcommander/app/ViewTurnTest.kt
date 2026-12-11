package com.courtcommander.app

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Test

class ViewTurnTest {
    private val w = 1920
    private val h = 1080

    @Test
    fun everyTurnRoundTrips() {
        for (deg in listOf(0, 90, 180, 270)) {
            val t = ViewTurn(deg, w, h)
            for (o in listOf(Offset(0.1f, 0.2f), Offset(0.9f, 0.7f), Offset(0.5f, 0.5f))) {
                val back = t.toView(t.toBuffer(o))
                assertEquals("x at $deg", o.x, back.x, 1e-5f)
                assertEquals("y at $deg", o.y, back.y, 1e-5f)
            }
        }
    }

    @Test
    fun quarterTurnPutsTheRecordedTopEdgeOnTheRightOfThePortraitView() {
        // Recorded picture turned 90 degrees clockwise to stand upright: its top-left corner lands top-right.
        val t = ViewTurn(90, w, h)
        val p = t.toBuffer(Offset(1f, 0f))
        assertEquals(0.0, p.u, 1e-9)
        assertEquals(0.0, p.v, 1e-9)
        assertEquals(1080, t.uprightWidth)
        assertEquals(1920, t.uprightHeight)
    }

    @Test
    fun noTurnIsTheIdentity() {
        val p = ViewTurn(0, w, h).toBuffer(Offset(0.25f, 0.5f))
        assertEquals(480.0, p.u, 1e-6)
        assertEquals(540.0, p.v, 1e-6)
    }
}
