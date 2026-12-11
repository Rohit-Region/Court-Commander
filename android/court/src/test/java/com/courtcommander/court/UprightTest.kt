package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Test

class UprightTest {
    private val w = 1920
    private val h = 1080
    private val level = CameraPose.lookAt(Vec3(3.05, -3.0, 2.0), Vec3(3.05, 6.7, 0.0), w, h, 70.0)
    private val corners = Sport.BADMINTON.outline.map { (x, y) -> level.project(Vec3(x, y, 0.0)) }

    /** The court as the screen shows it when the picture is turned clockwise by [degrees] for display. */
    private fun shown(degrees: Int): CameraPose {
        val turned = corners.map { p ->
            when (degrees) {
                90 -> Pixel(h - p.v, p.u)
                180 -> Pixel(w - p.u, h - p.v)
                270 -> Pixel(p.v, w - p.u)
                else -> p
            }
        }
        val (tw, th) = if (degrees % 180 == 0) w to h else h to w
        return CameraPose.fromCorners(turned, tw, th, level.focalPx)
    }

    @Test
    fun aLevelPhoneNeedsNoTurn() = assertEquals(0, Upright.turn(shown(0)))

    @Test
    fun aPhoneOnItsSideWithTheScreenInPortraitIsTurnedBack() {
        // Shown a quarter clockwise, players lie with their heads to the right; a quarter back stands them up.
        assertEquals(270, Upright.turn(shown(90)))
        assertEquals(90, Upright.turn(shown(270)))
        assertEquals(180, Upright.turn(shown(180)))
    }

    @Test
    fun aPointTurnedComesBackWhereItWas() {
        val p = Pixel(300.0, 200.0)
        // The same clockwise turns the picture is given before the person finder reads it.
        assertEquals(p, Upright.back(90, w, h, h - p.v, p.u))
        assertEquals(p, Upright.back(180, w, h, w - p.u, h - p.v))
        assertEquals(p, Upright.back(270, w, h, p.v, w - p.u))
        assertEquals(p, Upright.back(0, w, h, p.u, p.v))
    }
}
