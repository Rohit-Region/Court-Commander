package com.courtcommander.court

import kotlin.math.sqrt

/**
 * Which line across the court the two near circles sit on. From behind the
 * baseline a phone's slow-motion view is often too narrow for the near
 * corners: the court is 6.1 m wide right at the camera's feet. Where those
 * corners are out of view, the ends of a line further in mark the court just
 * as well, and the hidden corners follow from the court's shape.
 */
enum class NearLine(val label: String) {
    BASELINE("Baseline"),
    LONG_SERVICE("Long service"),
    SHORT_SERVICE("Short service"),
    /**
     * From beside the court the far baseline is usually out of the picture, while one whole half is in
     * it: circles on that half's baseline corners and where its sidelines pass under the net.
     */
    SIDE_HALF("Side view"),
    /** Any four places where painted lines cross, each picked on a court diagram: works from any camera spot. */
    CROSSINGS("Any 4 crossings"),
    ;

    /** Distance of the line from the near baseline, metres, to the middle of the paint. */
    fun y(sport: Sport = Sport.BADMINTON): Double = when (this) {
        BASELINE, SIDE_HALF, CROSSINGS -> 0.0
        // The across lines in the court's near half, nearest first: baseline, long service, short service.
        LONG_SERVICE -> nearHalfLines(sport).getOrElse(1) { 0.0 }
        SHORT_SERVICE -> nearHalfLines(sport).getOrElse(2) { 0.0 }
    }

    /** Where circles 3 and 4 sit, metres from the near baseline: the far baseline, or the net for a side view. */
    fun farY(sport: Sport = Sport.BADMINTON): Double = if (this == SIDE_HALF) sport.netY else sport.length

    private fun nearHalfLines(sport: Sport) =
        sport.lines.filter { it.x1 - it.x0 > sport.width * 0.9 && it.y1 <= sport.length / 2 }.map { (it.y0 + it.y1) / 2 }.sorted()
}

/** Converts between the four circles on screen and the court's four outer corners. */
object CourtPoints {
    /**
     * The outer corners (near left, near right, far right, far left) from circles on the ends of the
     * line [nearY] metres in and on the far outer corners. Corners may fall outside the picture.
     */
    fun outerFrom(points: List<Pixel>, nearY: Double, sport: Sport = Sport.BADMINTON, farY: Double = sport.length): List<Pixel> {
        if (nearY == 0.0 && farY == sport.length) return points
        val hm = homography(marked(nearY, farY, sport), points.map { it.u to it.v })
        return sport.outline.map { (x, y) -> map(hm, x, y) }
    }

    /** The inverse of [outerFrom]: where the circles go for outer corners already known. */
    fun pointsFrom(outer: List<Pixel>, nearY: Double, sport: Sport = Sport.BADMINTON, farY: Double = sport.length): List<Pixel> {
        if (nearY == 0.0 && farY == sport.length) return outer
        val hm = homography(sport.outline, outer.map { it.u to it.v })
        return marked(nearY, farY, sport).map { (x, y) -> map(hm, x, y) }
    }

    /**
     * Side-view circles in court order. Their pairs are taken as placed (1 and 2 on the baseline, 3
     * across from 2 and 4 across from 1, at the net): a half court is nearly square, so its shape
     * alone cannot say which side is the baseline. Only a mirror image is put right, by swapping
     * left and right.
     */
    fun sideOrder(points: List<Pixel>): List<Pixel> {
        require(points.size == 4) { "Need four circles" }
        val area = points.indices.sumOf { i -> val j = (i + 1) % 4; points[i].u * points[j].v - points[j].u * points[i].v }
        // Seen from above the floor, the outline order goes round with negative area, v pointing down.
        return if (area < 0) points else listOf(points[1], points[0], points[3], points[2])
    }

    /**
     * Where the short service lines meet the outer sidelines, middle of the paint: near left, near
     * right, far right, far left. Seen from a court corner they sit mid-picture, large and sharp,
     * where the far corners are small and squashed.
     */
    fun serviceEnds(sport: Sport = Sport.BADMINTON): List<Pair<Double, Double>> {
        val near = NearLine.SHORT_SERVICE.y(sport)
        val far = sport.length - near
        return listOf(0.0 to near, sport.width to near, sport.width to far, 0.0 to far)
    }

    /** What the extra points did: the better corners, and which extra taps were left out as off their spot. */
    data class Refit(val corners: List<Pixel>, val leftOut: List<Int>, val rmsPx: Double)

    /** An extra point further than this from where the corners put its spot is not on it. */
    const val EXTRA_MAX_PX = 60.0

    /**
     * The outer corners refitted through the tapped corners and the extra points together, so the
     * error of each tap averages out. [corners] are named in outline order; [extras] are taps on the
     * [serviceEnds] in any order, each matched to the nearest spot the corners predict.
     */
    fun refitWithExtras(corners: List<Pixel>, extras: List<Pixel>, sport: Sport = Sport.BADMINTON): Refit {
        val spots = serviceEnds(sport)
        val h0 = homography(sport.outline, corners.map { it.u to it.v })
        val predicted = spots.map { (x, y) -> map(h0, x, y) }
        val src = sport.outline.toMutableList()
        val dst = corners.map { it.u to it.v }.toMutableList()
        val leftOut = ArrayList<Int>()
        val taken = HashSet<Int>()
        for ((k, e) in extras.withIndex()) {
            val j = predicted.indices.filter { it !in taken }.minByOrNull { dist(predicted[it], e) }
            if (j == null || dist(predicted[j], e) > EXTRA_MAX_PX) {
                leftOut += k
                continue
            }
            taken += j
            src += spots[j]
            dst += e.u to e.v
        }
        if (src.size == 4) return Refit(corners, leftOut, 0.0)
        val h = homographyFit(src, dst)
        val rms = sqrt(src.indices.sumOf { i -> dist(map(h, src[i].first, src[i].second), Pixel(dst[i].first, dst[i].second)).let { it * it } } / src.size)
        return Refit(sport.outline.map { (x, y) -> map(h, x, y) }, leftOut, rms)
    }

    /**
     * Every place two painted lines cross, in court metres: the middle of the paint, or the outer edge
     * on the court's boundary lines, as the outer corners are. These are what a circle can mark.
     */
    fun crossings(sport: Sport = Sport.BADMINTON): List<Pair<Double, Double>> {
        val lw = sport.lineWidth
        fun mid(a: Double, b: Double, end: Double) = when {
            a <= 1e-6 -> 0.0
            b >= end - 1e-6 -> end
            else -> (a + b) / 2
        }
        val across = sport.lines.filter { it.x1 - it.x0 > it.y1 - it.y0 }
        val along = sport.lines.filter { it.y1 - it.y0 > it.x1 - it.x0 }
        val out = LinkedHashSet<Pair<Double, Double>>()
        for (a in across) for (l in along) {
            val y = mid(a.y0, a.y1, sport.length)
            val x = mid(l.x0, l.x1, sport.width)
            if (y in l.y0 - lw..l.y1 + lw && x in a.x0 - lw..a.x1 + lw) out += round(x) to round(y)
        }
        return out.sortedWith(compareBy({ it.second }, { it.first }))
    }

    private fun round(v: Double) = kotlin.math.round(v * 1000) / 1000

    /** Four marks a court can be fitted through: all different, and no three in a line (nearly). */
    fun usable(marks: List<Pair<Double, Double>>): Boolean =
        marks.size == 4 && marks.toSet().size == 4 && triples().all { (i, j, k) -> abs(area(marks[i], marks[j], marks[k])) > MIN_MARK_AREA_M2 }

    /**
     * [marks] as they must be for the circles [points] to be a court a camera could see. The court is
     * the same mirrored left to right and turned end to end, so a placement that reads as a mirror
     * image is mirrored back, and one that would put the camera at the far end is turned round:
     * scoring takes the near half as the camera's.
     */
    fun effectiveMarks(points: List<Pixel>, marks: List<Pair<Double, Double>>, sport: Sport = Sport.BADMINTON): List<Pair<Double, Double>> {
        if (!usable(marks) || points.size != 4) return marks
        val (i, j, k) = triples().maxBy { (a, b, c) -> abs(area(marks[a], marks[b], marks[c])) }
        val img = points.map { it.u to it.v }
        // A camera above the floor turns the court's way round over (v points down in a picture).
        var m = if (sign(area(marks[i], marks[j], marks[k])) == sign(area(img[i], img[j], img[k]))) marks.map { (x, y) -> sport.width - x to y } else marks
        // The baseline nearer the camera shows longer; when that is clearly the far one, turn the court round.
        val hm = homography(m, img)
        val near = dist(map(hm, 0.0, 0.0), map(hm, sport.width, 0.0))
        val far = dist(map(hm, 0.0, sport.length), map(hm, sport.width, sport.length))
        if (far > FAR_END_RATIO * near) m = m.map { (x, y) -> sport.width - x to sport.length - y }
        return m
    }

    /** The outer corners from circles on [marks] (court metres), each circle on its own mark. */
    fun outerFromMarks(points: List<Pixel>, marks: List<Pair<Double, Double>>, sport: Sport = Sport.BADMINTON): List<Pixel> {
        val m = effectiveMarks(points, marks, sport)
        if (!usable(m)) return points
        val hm = homography(m, points.map { it.u to it.v })
        return sport.outline.map { (x, y) -> map(hm, x, y) }
    }

    /**
     * Where the circles on [marks] go for outer corners already known; the inverse of [outerFromMarks].
     * The court looks the same mirrored or turned end to end, so of those readings of the marks the
     * one nearest the circles [near] (where they were before) is kept.
     */
    fun pointsFromMarks(outer: List<Pixel>, marks: List<Pair<Double, Double>>, sport: Sport = Sport.BADMINTON, near: List<Pixel>? = null): List<Pixel> {
        val hm = homography(sport.outline, outer.map { it.u to it.v })
        val w = sport.width
        val l = sport.length
        val readings = listOf(marks, marks.map { (x, y) -> w - x to y }, marks.map { (x, y) -> x to l - y }, marks.map { (x, y) -> w - x to l - y })
            .map { m -> m.map { (x, y) -> map(hm, x, y) } }
        if (near == null || near.size != marks.size) return readings[0]
        return readings.minBy { r -> r.indices.sumOf { dist(r[it], near[it]) } }
    }

    /** Where on the floor (court metres) picture point [p] lies, for the outer corners [outer]; null near or past the horizon. */
    fun toFloor(outer: List<Pixel>, p: Pixel, sport: Sport = Sport.BADMINTON): Pair<Double, Double>? {
        val q = homography(sport.outline, outer.map { it.u to it.v }).inverse() * Vec3(p.u, p.v, 1.0)
        if (kotlin.math.abs(q.z) < 1e-12) return null
        return (q.x / q.z to q.y / q.z).takeIf { it.first.isFinite() && it.second.isFinite() }
    }

    /** Points on the floor (court metres) where the outer corners [outer] put them in the picture. */
    fun onFloor(outer: List<Pixel>, points: List<Pair<Double, Double>>, sport: Sport = Sport.BADMINTON): List<Pixel> {
        val hm = homography(sport.outline, outer.map { it.u to it.v })
        return points.map { (x, y) -> map(hm, x, y) }
    }

    private fun triples() = listOf(Triple(0, 1, 2), Triple(0, 1, 3), Triple(0, 2, 3), Triple(1, 2, 3))

    private fun area(a: Pair<Double, Double>, b: Pair<Double, Double>, c: Pair<Double, Double>) =
        ((b.first - a.first) * (c.second - a.second) - (c.first - a.first) * (b.second - a.second)) / 2

    private fun sign(v: Double) = if (v < 0) -1 else 1

    private fun abs(v: Double) = kotlin.math.abs(v)

    // From beside the court both baselines show about as long, and either end may be the near one.
    private const val FAR_END_RATIO = 1.1

    // Three marks closer to a line than this, in square metres of triangle, fit the court too loosely.
    private const val MIN_MARK_AREA_M2 = 0.5

    private fun dist(a: Pixel, b: Pixel) = kotlin.math.hypot(a.u - b.u, a.v - b.v)

    private fun marked(nearY: Double, farY: Double, sport: Sport) =
        listOf(0.0 to nearY, sport.width to nearY, sport.width to farY, 0.0 to farY)

    private fun map(hm: Mat3, x: Double, y: Double): Pixel {
        val q = hm * Vec3(x, y, 1.0)
        return Pixel(q.x / q.z, q.y / q.z)
    }
}
