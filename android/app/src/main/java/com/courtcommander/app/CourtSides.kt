package com.courtcommander.app

import androidx.compose.ui.geometry.Offset
import com.courtcommander.court.LensBend
import com.courtcommander.court.Pixel
import kotlin.math.hypot

/**
 * A handle on one side of the court outline, for dragging the whole side onto its paint. A corner out
 * of the picture cannot be seen, but the line running towards it nearly always can; moving that line
 * puts the hidden corner where it belongs without ever having to find it.
 *
 * [side] k runs from outline corner k to corner k + 1. [at] is a picture fraction on the side's visible
 * stretch, [along] the side's direction there in picture pixels, for drawing the handle along it.
 */
internal data class SideHandle(val side: Int, val at: Offset, val along: Offset)

/**
 * Handles for the sides of the outline [outer] (picture fractions of a [w] x [h] picture, in ring
 * order) that show in the picture, each at the middle of its visible stretch. A lens with [bend]
 * bows the sides; they are straight lines only once straightened, so they are followed there.
 */
internal fun sideHandles(outer: List<Offset>, bend: Double, w: Int, h: Int): List<SideHandle> {
    if (outer.size < 4 || w <= 0 || h <= 0) return emptyList()
    val straight = outer.take(4).map { straighten(it, bend, w, h) }
    return (0 until 4).mapNotNull { side ->
        val a = straight[side]
        val b = straight[(side + 1) % 4]
        fun on(t: Double) = bendBack(Pixel(a.u + (b.u - a.u) * t, a.v + (b.v - a.v) * t), bend, w, h)
        val seen = (0..SIDE_SAMPLES).map { it.toDouble() / SIDE_SAMPLES }.filter { t -> on(t).let { p -> p.x in HANDLE_MARGIN..1 - HANDLE_MARGIN && p.y in HANDLE_MARGIN..1 - HANDLE_MARGIN } }
        if (seen.isEmpty()) return@mapNotNull null
        val t = seen[seen.size / 2]
        val dt = 1.0 / SIDE_SAMPLES
        val before = on(t - dt)
        val after = on(t + dt)
        SideHandle(side, on(t), Offset((after.x - before.x) * w, (after.y - before.y) * h))
    }
}

/**
 * The outline with side [side] moved square to itself so that it passes through [from] + [drag]
 * (picture fractions), where it passed through [from]. Both of its corners move by the same amount
 * in the straightened picture, so the side keeps its direction and the hidden corner goes with it.
 */
internal fun moveSide(outer: List<Offset>, side: Int, from: Offset, drag: Offset, bend: Double, w: Int, h: Int): List<Offset> {
    val straight = outer.take(4).map { straighten(it, bend, w, h) }
    val a = straight[side]
    val b = straight[(side + 1) % 4]
    val len = hypot(b.u - a.u, b.v - a.v).takeIf { it > 1e-9 } ?: return outer
    val nu = -(b.v - a.v) / len
    val nv = (b.u - a.u) / len
    val s0 = straighten(from, bend, w, h)
    val s1 = straighten(from + drag, bend, w, h)
    val k = (s1.u - s0.u) * nu + (s1.v - s0.v) * nv
    return outer.mapIndexed { i, o ->
        if (i == side || i == (side + 1) % 4) bendBack(Pixel(straight[i].u + nu * k, straight[i].v + nv * k), bend, w, h) else o
    }
}

/**
 * The court slid along the floor so the floor under [at] follows the finger by [step] (both picture
 * fractions): dragging inside the court moves it as a whole and keeps it a court a camera could see.
 */
internal fun dragCourt(outer: List<Offset>, at: Offset, step: Offset, bend: Double, w: Int, h: Int): List<Offset> {
    if (outer.size < 4 || w <= 0 || h <= 0) return outer
    val straight = outer.take(4).map { straighten(it, bend, w, h) }
    val from = com.courtcommander.court.CourtPoints.toFloor(straight, straighten(at, bend, w, h)) ?: return outer
    val to = com.courtcommander.court.CourtPoints.toFloor(straight, straighten(at + step, bend, w, h)) ?: return outer
    val dx = to.first - from.first
    val dy = to.second - from.second
    // A finger near the far end, where a pixel is metres of floor, would fling the court away.
    if (hypot(dx, dy) > MAX_DRAG_STEP_M) return outer
    val moved = com.courtcommander.court.CourtPoints.onFloor(straight, com.courtcommander.court.Sport.BADMINTON.outline.map { (x, y) -> x + dx to y + dy })
    return moved.map { bendBack(it, bend, w, h) }
}

private const val MAX_DRAG_STEP_M = 0.5

/** Which way a tap on an arrow moves things, as seen on screen. */
internal enum class ScreenWay(val du: Double, val dv: Double) { LEFT(-1.0, 0.0), RIGHT(1.0, 0.0), UP(0.0, -1.0), DOWN(0.0, 1.0) }

/**
 * The court slid [stepM] metres along the floor the way that shows most nearly as [way] on screen: the
 * same court, moved, so it stays one a camera could see. From behind a baseline right moves it across
 * the court; from beside it, along. Sliding is the fix when every line is off the paint by the same
 * amount in the same direction.
 */
internal fun slideCourt(outer: List<Offset>, way: ScreenWay, stepM: Double, bend: Double, w: Int, h: Int): List<Offset> {
    if (outer.size < 4 || w <= 0 || h <= 0) return outer
    val straight = outer.take(4).map { straighten(it, bend, w, h) }
    val sport = com.courtcommander.court.Sport.BADMINTON
    val centre = sport.width / 2 to sport.length / 2
    val moves = listOf(stepM to 0.0, -stepM to 0.0, 0.0 to stepM, 0.0 to -stepM)
    val here = com.courtcommander.court.CourtPoints.onFloor(straight, listOf(centre) + moves.map { (dx, dy) -> centre.first + dx to centre.second + dy })
    // The floor step whose picture of the court's centre moves most nearly the way the arrow points.
    val best = moves.indices.maxBy { i -> (here[i + 1].u - here[0].u) * way.du + (here[i + 1].v - here[0].v) * way.dv }
    val (dx, dy) = moves[best]
    val moved = com.courtcommander.court.CourtPoints.onFloor(straight, sport.outline.map { (x, y) -> x + dx to y + dy })
    return moved.map { bendBack(it, bend, w, h) }
}

/**
 * Side [side] of the outline moved square to itself by [px] straightened picture pixels, outwards
 * (away from the court's middle) when positive: [moveSide] with a step instead of a drag, for lining
 * one sideline up on its paint a few pixels at a time.
 */
internal fun nudgeSide(outer: List<Offset>, side: Int, px: Double, bend: Double, w: Int, h: Int): List<Offset> {
    if (outer.size < 4 || w <= 0 || h <= 0) return outer
    val straight = outer.take(4).map { straighten(it, bend, w, h) }
    val a = straight[side]
    val b = straight[(side + 1) % 4]
    val len = hypot(b.u - a.u, b.v - a.v).takeIf { it > 1e-9 } ?: return outer
    var nu = -(b.v - a.v) / len
    var nv = (b.u - a.u) / len
    val cu = straight.sumOf { it.u } / 4
    val cv = straight.sumOf { it.v } / 4
    // Outwards is away from the middle of the court as the picture shows it.
    if (((a.u + b.u) / 2 - cu) * nu + ((a.v + b.v) / 2 - cv) * nv < 0) { nu = -nu; nv = -nv }
    return outer.mapIndexed { i, o ->
        if (i == side || i == (side + 1) % 4) bendBack(Pixel(straight[i].u + nu * px, straight[i].v + nv * px), bend, w, h) else o
    }
}

/**
 * Both sidelines moved apart (positive [px]) or together, each by [px] straightened picture pixels:
 * the gap between them on the picture grows or shrinks while the court stays where it is.
 */
internal fun widenCourt(outer: List<Offset>, px: Double, bend: Double, w: Int, h: Int): List<Offset> =
    nudgeSide(nudgeSide(outer, 1, px, bend, w, h), 3, px, bend, w, h)

/** [widenCourt] by a pinch's [scale]: the gap between the sidelines' middles, in picture pixels, times [scale]. */
internal fun pinchCourt(outer: List<Offset>, scale: Float, bend: Double, w: Int, h: Int): List<Offset> {
    if (outer.size < 4 || w <= 0 || h <= 0) return outer
    fun mid(side: Int) = Offset((outer[side].x + outer[(side + 1) % 4].x) / 2 * w, (outer[side].y + outer[(side + 1) % 4].y) / 2 * h)
    val gap = (mid(1) - mid(3)).getDistance().toDouble()
    return widenCourt(outer, (scale - 1) * gap / 2, bend, w, h)
}

/**
 * The two sidelines of [outer] (sides 1 and 3 in outline order), named by where they show on screen
 * ("Top", "Bottom", "Left" or "Right"), with the side index each name moves.
 */
internal fun sidelineNames(outer: List<Offset>): List<Pair<String, Int>> {
    if (outer.size < 4) return emptyList()
    fun mid(side: Int) = Offset((outer[side].x + outer[(side + 1) % 4].x) / 2, (outer[side].y + outer[(side + 1) % 4].y) / 2)
    val a = mid(1)
    val b = mid(3)
    // Whichever way the two lie further apart on screen says how to name them.
    return if (kotlin.math.abs(a.y - b.y) >= kotlin.math.abs(a.x - b.x)) {
        if (a.y < b.y) listOf("Top" to 1, "Bottom" to 3) else listOf("Top" to 3, "Bottom" to 1)
    } else {
        if (a.x < b.x) listOf("Left" to 1, "Right" to 3) else listOf("Left" to 3, "Right" to 1)
    }
}

private fun straighten(o: Offset, bend: Double, w: Int, h: Int) = LensBend.straighten(Pixel(o.x.toDouble() * w, o.y.toDouble() * h), bend, w, h)

private fun bendBack(p: Pixel, bend: Double, w: Int, h: Int) = LensBend.bend(p, bend, w, h).let { Offset((it.u / w).toFloat(), (it.v / h).toFloat()) }

private const val SIDE_SAMPLES = 64
// A handle hard against the picture's edge is half off it and hard to grab.
private const val HANDLE_MARGIN = 0.06f
