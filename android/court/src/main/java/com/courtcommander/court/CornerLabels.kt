package com.courtcommander.court

import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * Which tapped point is which court corner, from wherever the camera stands.
 *
 * Seen from behind a baseline the two lowest points are the near corners, but from a court corner
 * the court is a diamond and that guess turns it sideways: width and length swap and every call is
 * wrong. Instead every way of naming the four points around the court is tried, the camera pose is
 * solved for each, and the one a real camera could have taken is kept: in front of all four corners,
 * above the floor, outside the court, and fitting the lens, which a court turned sideways does not.
 *
 * The court looks the same turned half way round, so two namings always fit equally well; the one
 * that puts the camera on the near side is kept, so "near" stays the half closest to the phone.
 */
object CornerLabels {
    /**
     * [corners] and [posts] are indices into the tapped points, in [Court.outline] and left-right post
     * order. [sure] is false when the court turned a quarter round fits nearly as well, as it can from
     * beside the court with the lens unknown: the net posts then tell which way the court runs.
     */
    data class Labelled(val corners: List<Int>, val posts: List<Int>?, val camera: Vec3, val errorPx: Double, val sure: Boolean = true)

    /** A tripod is at least this high; a pose with the camera lower is a mirror image of the court. */
    private const val MIN_CAMERA_HEIGHT_M = 0.3

    /**
     * Another naming within this of the best is too close to choose between: taps are a few pixels
     * off, and a court turned a quarter round can fit within that from some spots.
     */
    private const val SURE_RATIO = 2.0
    private const val SURE_MARGIN_PX = 2.0

    /** Phone main cameras see from about 100 degrees across (0.4) to about 28 degrees zoomed in (2.0). */
    private const val MIN_FOCAL_PER_WIDTH = 0.4
    private const val MAX_FOCAL_PER_WIDTH = 2.0

    /** No tripod or balcony is higher than this. */
    private const val MAX_CAMERA_HEIGHT_M = 12.0

    /**
     * [points]: the four corners as tapped, in any order. [posts]: the two net-post tops, in any order,
     * or null. [focalPx]: the lens from the phone, or null to measure it from the posts or the court.
     * Null when no naming gives a camera that could exist: a point is not on a corner.
     */
    fun label(
        points: List<Pixel>, width: Int, height: Int, focalPx: Double? = null, posts: List<Pixel>? = null,
        sport: Sport = Sport.BADMINTON,
        /** The lens's [LensBend] k; the points are straightened with it, and [Labelled.errorPx] is in the straightened picture. */
        bend: Double = 0.0,
    ): Labelled? = labelStraight(
        points.map { LensBend.straighten(it, bend, width, height) }, width, height, focalPx,
        posts?.map { LensBend.straighten(it, bend, width, height) }, sport,
    )

    private fun labelStraight(points: List<Pixel>, width: Int, height: Int, focalPx: Double?, posts: List<Pixel>?, sport: Sport): Labelled? {
        require(points.size == 4) { "Need four corners" }
        require(posts == null || posts.size == 2) { "Need two post tops" }
        val ring = aroundCentre(points)
        // Seen from above the floor, the court's corners in outline order always go round the picture
        // the same way (negative area with v pointing down); the other way round is its mirror image.
        val r = if (signedArea(ring.map { points[it] }) < 0) ring else ring.reversed()
        val candidates = List(4) { start -> List(4) { r[(start + it) % 4] } }
        val fits = candidates.mapNotNull { order -> fit(order, points, width, height, focalPx, posts, sport) }
        val best = fits.minByOrNull { it.errorPx } ?: return null
        // Its half-turn twin fits the same; keep whichever has the camera on the near side.
        val twinOrder = List(4) { best.corners[(it + 2) % 4] }
        val twin = fits.firstOrNull { it.corners == twinOrder }
        val rival = fits.filter { it.corners != best.corners && it.corners != twinOrder }.minOfOrNull { it.errorPx }
        val sure = rival == null || rival > SURE_RATIO * best.errorPx + SURE_MARGIN_PX
        return (if (twin != null && twin.camera.y < best.camera.y) twin else best).copy(sure = sure)
    }

    /** Indices of the points in order round their centre: a court's corners as the picture shows them. */
    private fun aroundCentre(points: List<Pixel>): List<Int> {
        val cu = points.sumOf { it.u } / points.size
        val cv = points.sumOf { it.v } / points.size
        return points.indices.sortedBy { atan2(points[it].v - cv, points[it].u - cu) }
    }

    private fun fit(order: List<Int>, points: List<Pixel>, width: Int, height: Int, focalPx: Double?, posts: List<Pixel>?, sport: Sport): Labelled? {
        val corners = order.map { points[it] }
        val postOrders = if (posts == null) listOf(null) else listOf(listOf(0, 1), listOf(1, 0))
        return postOrders.mapNotNull { po ->
            val tops = po?.map { posts!![it] }
            val cam = runCatching { CameraPose.fromCorners(corners, width, height, focalPx, tops) }.getOrNull() ?: return@mapNotNull null
            // A lens measured from the court alone must be one a phone has: a court turned a quarter
            // round can fit from beside it, but only through a telephoto no phone's main camera is.
            if (focalPx == null && cam.focalPx / width !in MIN_FOCAL_PER_WIDTH..MAX_FOCAL_PER_WIDTH) return@mapNotNull null
            val at = cam.position
            if (at.z !in MIN_CAMERA_HEIGHT_M..MAX_CAMERA_HEIGHT_M) return@mapNotNull null
            if (at.x in 0.0..sport.width && at.y in 0.0..sport.length) return@mapNotNull null
            val world = sport.outline.map { (x, y) -> Vec3(x, y, 0.0) }
            if (world.any { cam.depth(it) <= 0 }) return@mapNotNull null
            var sq = world.indices.sumOf { i -> cam.project(world[i]).let { p -> sqDist(p, corners[i]) } }
            var n = 4
            if (tops != null) {
                sq += sport.netPostTops.indices.sumOf { i -> cam.project(sport.netPostTops[i]).let { p -> sqDist(p, tops[i]) } }
                n += 2
            }
            Labelled(order, po, at, sqrt(sq / n))
        }.minByOrNull { it.errorPx }
    }

    private fun signedArea(p: List<Pixel>): Double =
        p.indices.sumOf { i -> val j = (i + 1) % p.size; p[i].u * p[j].v - p[j].u * p[i].v } / 2

    private fun sqDist(a: Pixel, b: Pixel): Double {
        val du = a.u - b.u
        val dv = a.v - b.v
        return du * du + dv * dv
    }
}
