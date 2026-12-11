package com.courtcommander.court

import kotlin.math.ceil
import kotlin.math.hypot

/**
 * The whole court as a camera sees it: every painted line, the net and its posts, in picture pixels.
 *
 * Four tapped corners always fit a flat four-sided outline, even when some are on the wrong points,
 * so the outline alone cannot show a bad court. The service lines, the centre line and the net come
 * from the solved camera instead; when a circle is off its corner they visibly miss the paint.
 */
object CourtDrawing {
    data class Segment(val a: Pixel, val b: Pixel)

    /** Long lines are cut into pieces this long, so a line passing behind the camera keeps its visible part. */
    private const val PIECE_M = 0.5

    /** Points nearer the lens than this are left out; projecting them flips or throws them across the picture. */
    private const val MIN_DEPTH_M = 0.2

    fun segments(cam: CameraPose, sport: Sport = Sport.BADMINTON): List<Segment> {
        val world = buildList {
            sport.lines.forEach { add(centreLine(it)) }
            sport.netPostTops.forEach { top -> add(Vec3(top.x, top.y, 0.0) to top) }
            // The net tape sags from the posts to its lowest point at the centre.
            val mid = Vec3((sport.netPostTops[0].x + sport.netPostTops[1].x) / 2, sport.netY, sport.netHeightAtCentreM)
            add(sport.netPostTops[0] to mid)
            add(mid to sport.netPostTops[1])
        }
        return world.flatMap { (a, b) -> pieces(cam, a, b) }
    }

    /** The middle of a painted rectangle along its length: where the eye puts a line. */
    private fun centreLine(r: LineRect): Pair<Vec3, Vec3> {
        val w = kotlin.math.abs(r.x1 - r.x0)
        val l = kotlin.math.abs(r.y1 - r.y0)
        val mx = (r.x0 + r.x1) / 2
        val my = (r.y0 + r.y1) / 2
        return if (w >= l) Vec3(minOf(r.x0, r.x1), my, 0.0) to Vec3(maxOf(r.x0, r.x1), my, 0.0)
        else Vec3(mx, minOf(r.y0, r.y1), 0.0) to Vec3(mx, maxOf(r.y0, r.y1), 0.0)
    }

    private fun pieces(cam: CameraPose, a: Vec3, b: Vec3): List<Segment> {
        val n = ceil(hypot(hypot(b.x - a.x, b.y - a.y), b.z - a.z) / PIECE_M).toInt().coerceAtLeast(1)
        val points = (0..n).map { i -> val t = i.toDouble() / n; Vec3(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t, a.z + (b.z - a.z) * t) }
        return points.zipWithNext().mapNotNull { (p, q) ->
            if (cam.depth(p) < MIN_DEPTH_M || cam.depth(q) < MIN_DEPTH_M) null else Segment(cam.project(p), cam.project(q))
        }
    }
}
