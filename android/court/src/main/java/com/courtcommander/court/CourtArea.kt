package com.courtcommander.court

/**
 * The part of the picture where play can happen: the court with a margin round it on the floor,
 * up to a height above it. Searching only there skips the roof beams, walls, windows and
 * spectators, which are much of every picture and never hold a shuttle or player that matters.
 */
object CourtArea {
    /** A picture rectangle in pixels, right and bottom edges exclusive. */
    data class Box(val x0: Int, val y0: Int, val x1: Int, val y1: Int) {
        val width get() = x1 - x0
        val height get() = y1 - y0
        val area get() = width.toLong() * height
    }

    /**
     * The smallest picture rectangle holding the court widened by [marginM] on the floor and raised
     * to [heightM]; null when part of that space is behind the camera (a phone standing on the
     * court), where no rectangle would be right and the whole picture is searched instead.
     */
    fun box(cam: CameraPose, marginM: Double, heightM: Double, sport: Sport = Sport.BADMINTON): Box? {
        val xs = listOf(-marginM, sport.width + marginM)
        val ys = listOf(-marginM, sport.length + marginM)
        var u0 = Double.MAX_VALUE
        var v0 = Double.MAX_VALUE
        var u1 = -Double.MAX_VALUE
        var v1 = -Double.MAX_VALUE
        for (x in xs) for (y in ys) for (z in listOf(0.0, heightM)) {
            val p = Vec3(x, y, z)
            if (cam.depth(p) <= 0.1) return null
            val q = cam.project(p)
            u0 = minOf(u0, q.u); u1 = maxOf(u1, q.u)
            v0 = minOf(v0, q.v); v1 = maxOf(v1, q.v)
        }
        val box = Box(
            u0.toInt().coerceIn(0, cam.width), v0.toInt().coerceIn(0, cam.height),
            kotlin.math.ceil(u1).toInt().coerceIn(0, cam.width), kotlin.math.ceil(v1).toInt().coerceIn(0, cam.height),
        )
        return box.takeIf { it.width > 0 && it.height > 0 }
    }

    /** True when a floor spot (court metres) is on the court or within [marginM] of it. */
    fun onCourt(floor: Pair<Double, Double>, marginM: Double, sport: Sport = Sport.BADMINTON): Boolean =
        floor.first in -marginM..sport.width + marginM && floor.second in -marginM..sport.length + marginM
}
