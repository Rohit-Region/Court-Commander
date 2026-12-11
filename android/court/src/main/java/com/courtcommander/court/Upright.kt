package com.courtcommander.court

import kotlin.math.abs

/**
 * Which way up people stand in the picture. The screen can stay in portrait while the phone lies on
 * its side (rotation locked), and then everyone in the picture lies on their side too. The person
 * finder and the pose model only know people standing up, and on their sides they find almost
 * nobody, while the shuttle finder, which only looks for yellow, carries on as normal. The saved
 * court says where up is, so the picture is turned a quarter at a time until players stand upright
 * before they are looked for.
 */
object Upright {
    // About a player's height: long enough that the direction up is clear in any picture.
    private const val PERSON_M = 1.7

    /** The clockwise quarter turn, in degrees, that stands players upright in [cam]'s picture. */
    fun turn(cam: CameraPose, sport: Sport = Sport.BADMINTON): Int {
        val foot = cam.project(Vec3(sport.width / 2, sport.netY, 0.0))
        val head = cam.project(Vec3(sport.width / 2, sport.netY, PERSON_M))
        val dx = head.u - foot.u
        val dy = head.v - foot.v
        return when {
            abs(dy) >= abs(dx) -> if (dy < 0) 0 else 180
            // Heads to the right: a quarter turn anticlockwise brings them to the top.
            dx > 0 -> 270
            else -> 90
        }
    }

    /** A point in the picture turned clockwise by [degrees] back in the [width] x [height] picture it was turned from. */
    fun back(degrees: Int, width: Int, height: Int, x: Double, y: Double): Pixel = when (degrees) {
        90 -> Pixel(y, height - x)
        180 -> Pixel(width - x, height - y)
        270 -> Pixel(width - y, x)
        else -> Pixel(x, y)
    }
}
