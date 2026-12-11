package com.courtcommander.app

import androidx.compose.ui.geometry.Offset

/**
 * The four court corners in the order every calculation expects (near left,
 * near right, far right, far left), from four points placed in any order on
 * the picture as it is seen. The two lower points are the near corners; each
 * pair is then split left and right. Placing circle 2 where 4 belongs would
 * otherwise turn the court sideways and quietly spoil every call.
 */
internal fun orderCourtCorners(points: List<Offset>): List<Offset> {
    require(points.size == 4) { "Need four corners" }
    val byHeight = points.sortedByDescending { it.y }
    val near = byHeight.take(2).sortedBy { it.x }
    val far = byHeight.drop(2).sortedBy { it.x }
    return listOf(near[0], near[1], far[1], far[0])
}

/** Circles in court order for [line]: side-view pairs as placed, other lines by height on screen. */
internal fun orderForLine(points: List<Offset>, line: com.courtcommander.court.NearLine): List<Offset> =
    when (line) {
        com.courtcommander.court.NearLine.SIDE_HALF -> com.courtcommander.court.CourtPoints.sideOrder(points.map { it.toPixel() }).map { it.toOffset() }
        // Each circle was named on the diagram; its marks, not its place on screen, say which it is.
        com.courtcommander.court.NearLine.CROSSINGS -> points
        else -> orderCourtCorners(points)
    }

/**
 * The four corners in court order from any camera spot, corners included: the naming whose camera
 * pose could exist (see [com.courtcommander.court.CornerLabels]). [w] and [h] are the picture's size
 * in pixels, the points fractions of it. Falls back to [orderCourtCorners] when no naming is sure.
 */
internal fun orderForAnyCamera(points: List<Offset>, w: Int, h: Int, focalPx: Double? = null, bend: Double = 0.0): List<Offset> {
    val l = com.courtcommander.court.CornerLabels.label(points.map { com.courtcommander.court.Pixel(it.x.toDouble() * w, it.y.toDouble() * h) }, w, h, focalPx, bend = bend)
    return if (l != null && l.sure) l.corners.map { points[it] } else orderCourtCorners(points)
}

/** Where the phone stands, in words, from its position in court metres with the near half its own. */
internal fun cameraSpotText(at: com.courtcommander.court.Vec3, sport: com.courtcommander.court.Sport = com.courtcommander.court.Sport.BADMINTON): String {
    val across = when {
        at.x < 0 -> "%.1f m left of the court".format(-at.x)
        at.x > sport.width -> "%.1f m right of the court".format(at.x - sport.width)
        else -> null
    }
    val back = if (at.y < 0) "%.1f m behind the near baseline".format(-at.y) else null
    val where = listOfNotNull(back, across).joinToString(" and ").ifEmpty { "beside the court" }
    return "Phone found $where, %.1f m up.".format(at.z)
}

/** Index of a corner sitting on the edge of the picture, where a real corner cannot be seen; null when none is. */
internal fun cornerAtEdge(points: List<Offset>, margin: Float = 0.01f): Int? =
    points.indexOfFirst { it.x <= margin || it.x >= 1 - margin || it.y <= margin || it.y >= 1 - margin }.takeIf { it >= 0 }

/**
 * The court's outer corners on screen, from circles on the ends of [line] and on the far corners.
 * With a bending lens ([bend], on a [w] x [h] pixel picture) the court is worked out straightened,
 * since only there do its lines run straight.
 */
internal fun outerFromCircles(circles: List<Offset>, line: com.courtcommander.court.NearLine, bend: Double = 0.0, w: Int = 0, h: Int = 0, marks: List<Pair<Double, Double>>? = null): List<Offset> =
    throughStraight(circles, bend, w, h) {
        if (line == com.courtcommander.court.NearLine.CROSSINGS) com.courtcommander.court.CourtPoints.outerFromMarks(it, marks ?: DEFAULT_MARKS)
        else com.courtcommander.court.CourtPoints.outerFrom(it, line.y(), farY = line.farY())
    }

/** Where the circles go on [line] for outer corners already known on screen. */
internal fun circlesFromOuter(
    outer: List<Offset>, line: com.courtcommander.court.NearLine, bend: Double = 0.0, w: Int = 0, h: Int = 0,
    marks: List<Pair<Double, Double>>? = null,
    /** Where the circles were, so crossing marks keep their reading of the court (see [com.courtcommander.court.CourtPoints.pointsFromMarks]). */
    near: List<Offset>? = null,
): List<Offset> {
    if (line != com.courtcommander.court.NearLine.CROSSINGS) {
        return throughStraight(outer, bend, w, h) { com.courtcommander.court.CourtPoints.pointsFrom(it, line.y(), farY = line.farY()) }
    }
    // The circles they were near, straightened as the outer corners are, to compare like with like.
    val was = near?.let { straightPixels(it, bend, w, h) }
    return throughStraight(outer, bend, w, h) { com.courtcommander.court.CourtPoints.pointsFromMarks(it, marks ?: DEFAULT_MARKS, near = was) }
}

/** Crossing marks before any are picked: the four outer corners, so the circles mean what they always have. */
internal val DEFAULT_MARKS: List<Pair<Double, Double>> = com.courtcommander.court.Sport.BADMINTON.outline

/** [points] as [throughStraight] hands them to its work: fractions for a straight lens, straightened pixels for a bent one. */
private fun straightPixels(points: List<Offset>, bend: Double, w: Int, h: Int): List<com.courtcommander.court.Pixel> =
    if (bend == 0.0 || w <= 0 || h <= 0) points.map { it.toPixel() }
    else points.map { com.courtcommander.court.LensBend.straighten(com.courtcommander.court.Pixel(it.x.toDouble() * w, it.y.toDouble() * h), bend, w, h) }

private fun throughStraight(points: List<Offset>, bend: Double, w: Int, h: Int, f: (List<com.courtcommander.court.Pixel>) -> List<com.courtcommander.court.Pixel>): List<Offset> {
    if (bend == 0.0 || w <= 0 || h <= 0) return f(points.map { it.toPixel() }).map { it.toOffset() }
    return f(straightPixels(points, bend, w, h)).map { com.courtcommander.court.LensBend.bend(it, bend, w, h).let { p -> Offset((p.u / w).toFloat(), (p.v / h).toFloat()) } }
}

/**
 * For a court found with no taps: the nearest line whose two ends are inside the picture, and the
 * circles on it. A narrow view often leaves the near corners out but the service line ends in.
 */
internal fun circlesInView(outer: List<Offset>): Pair<com.courtcommander.court.NearLine, List<Offset>>? =
    // A side view is chosen by hand: Find court looks from behind a baseline.
    com.courtcommander.court.NearLine.entries.filter { it != com.courtcommander.court.NearLine.SIDE_HALF && it != com.courtcommander.court.NearLine.CROSSINGS }.firstNotNullOfOrNull { line ->
        circlesFromOuter(outer, line).takeIf { cornerAtEdge(it, margin = 0.02f) == null && it.all { p -> p.x in 0f..1f && p.y in 0f..1f } }
            ?.let { line to it }
    }

private fun Offset.toPixel() = com.courtcommander.court.Pixel(x.toDouble(), y.toDouble())
private fun com.courtcommander.court.Pixel.toOffset() = Offset(u.toFloat(), v.toFloat())

/** Where to drag the four circles for [line], as the setup screens say it. */
internal fun setupHint(line: com.courtcommander.court.NearLine): String =
    if (line == com.courtcommander.court.NearLine.CROSSINGS)
        "Pick a circle, tap the crossing it marks on the court diagram, then drag that circle onto the same crossing in the picture. " +
            "Do it for all four, choosing crossings you can see clearly and spread over the court. Exact lines are found later."
    else if (line == com.courtcommander.court.NearLine.SIDE_HALF)
        "Pick the half of the court that is fully in the picture. Drag 1 and 2 onto the two corners of its baseline, " +
            "1 the one nearer you. Drag 3 to the foot of the net post across from 2, and 4 to the foot of the post across from 1, " +
            "where the outer sidelines pass under the net. Exact lines are found later."
    else
        "Drag 3 and 4 onto the far outer corners of the doubles court, and 1 and 2 onto the ends of the " +
            "${line.label.lowercase()} line nearest you. Exact lines are found later."

/**
 * For a court found with no line whose two ends are in view (from beside it, say): four crossings
 * inside the picture, spread as widely as they go, to put the circles on. Null when fewer than four
 * crossings show.
 */
internal fun crossingsInView(outer: List<Offset>): List<Pair<Double, Double>>? {
    val all = com.courtcommander.court.CourtPoints.crossings()
    val seen = all.zip(com.courtcommander.court.CourtPoints.onFloor(outer.map { it.toPixel() }, all))
        .filter { (_, p) -> p.u in IN_VIEW_MARGIN..1 - IN_VIEW_MARGIN && p.v in IN_VIEW_MARGIN..1 - IN_VIEW_MARGIN }
    if (seen.size < 4) return null
    fun area(q: List<com.courtcommander.court.Pixel>): Double {
        // The largest triangle the four make: spread out, and no three of them in a line.
        val t = listOf(Triple(0, 1, 2), Triple(0, 1, 3), Triple(0, 2, 3), Triple(1, 2, 3))
        return t.minOf { (i, j, k) -> kotlin.math.abs((q[j].u - q[i].u) * (q[k].v - q[i].v) - (q[k].u - q[i].u) * (q[j].v - q[i].v)) }
    }
    var best: List<Int>? = null
    var bestArea = 0.0
    for (a in seen.indices) for (b in a + 1 until seen.size) for (c in b + 1 until seen.size) for (d in c + 1 until seen.size) {
        val q = listOf(a, b, c, d)
        val s = area(q.map { seen[it].second })
        if (s > bestArea) { bestArea = s; best = q }
    }
    return best?.map { seen[it].first }?.takeIf { com.courtcommander.court.CourtPoints.usable(it) }
}

// A crossing this close to the picture's edge is too easily half cut off to put a circle on.
private const val IN_VIEW_MARGIN = 0.03
