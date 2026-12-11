package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.tan

/**
 * Each placement on each side of the main phone: the court's corners as that phone's camera sees them,
 * shuffled as a user might place the circles, must come back in the main phone's order.
 */
class SideCornersTest {
    private val w = 1920
    private val h = 1080

    private fun projector(pos: Vec3, at: Vec3, hfovDeg: Double): (Vec3) -> Pixel {
        val f = (w / 2.0) / tan(Math.toRadians(hfovDeg / 2))
        val fwd = (at - pos).normalized()
        val right = Vec3(fwd.y, -fwd.x, 0.0).normalized()
        val down = Vec3(fwd.y * right.z - fwd.z * right.y, fwd.z * right.x - fwd.x * right.z, fwd.x * right.y - fwd.y * right.x)
        return { p -> val d = p - pos; val z = d dot fwd; Pixel(f * (d dot right) / z + w / 2.0, f * (d dot down) / z + h / 2.0) }
    }

    private val outline = Sport.BADMINTON.outline.map { (x, y) -> Vec3(x, y, 0.0) }

    private fun check(placement: SidePlacement, onRight: Boolean, pos: Vec3, at: Vec3, fov: Double) {
        val project = projector(pos, at, fov)
        val truth = outline.map(project)
        for (shuffle in listOf(listOf(0, 1, 2, 3), listOf(2, 0, 3, 1), listOf(3, 2, 1, 0), listOf(1, 3, 0, 2))) {
            val placed = shuffle.map { truth[it] }
            assertEquals("$placement on the ${if (onRight) "right" else "left"}, placed $shuffle", truth, SideCorners.toMainOrder(placed, placement, onRight))
        }
    }

    @Test fun besideTheNetOnTheRight() = check(SidePlacement.SIDE_WIDE, true, Vec3(10.6, 6.7, 2.5), Vec3(3.05, 6.7, 1.0), 102.0)
    @Test fun besideTheNetOnTheLeft() = check(SidePlacement.SIDE_WIDE, false, Vec3(-4.5, 6.7, 2.5), Vec3(3.05, 6.7, 1.0), 102.0)
    @Test fun farHalfOnTheRight() = check(SidePlacement.SIDE_FAR_HALF, true, Vec3(10.6, 6.7, 2.5), Vec3(3.05, 8.0, 1.0), 102.0)
    @Test fun farCornerOnTheRight() = check(SidePlacement.FAR_CORNER, true, Vec3(7.6, 15.9, 2.8), Vec3(3.05, 6.0, 0.5), 90.0)
    @Test fun farCornerOnTheLeft() = check(SidePlacement.FAR_CORNER, false, Vec3(-1.5, 15.9, 2.8), Vec3(3.05, 6.0, 0.5), 90.0)
}
