package com.courtcommander.court

import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.math.tan

/** An image position in pixels, origin at the top-left of the frame. */
data class Pixel(val u: Double, val v: Double)

/**
 * Pinhole camera recovered from the four court corners, with the principal
 * point at the image centre, square pixels and the lens's [bend] (see [LensBend]): every picture
 * point is straightened before the pinhole maths, and every projection bent back.
 *
 * The homography alone is enough for line calls, because the landing point
 * is on the floor; the full pose is what lets the coach say where the phone
 * is and predict the view from anywhere else.
 *
 * Mirrors courtcmd/camera.py (Camera, from_corners, look_at).
 */
class CameraPose internal constructor(
    val focalPx: Double,
    val width: Int,
    val height: Int,
    /** World to camera rotation; rows are the camera's right, down and forward axes in court metres. */
    internal val rotation: Mat3,
    /** World to camera translation. */
    internal val translation: Vec3,
    /** Straight picture to floor. */
    private val imageToFloorH: Mat3,
    /** How the lens bends straight lines, [LensBend]'s k; 0 for none. */
    val bend: Double = 0.0,
) {
    /** Camera centre in court metres. */
    val position: Vec3 get() = -(rotation.transpose() * translation)

    /** The camera's viewing direction in court metres. */
    val forward: Vec3 get() = rotation.row(2)

    /** The image's rightward direction in court metres. */
    val right: Vec3 get() = rotation.row(0)

    /** Depth of a world point along the optical axis; zero or negative means behind the camera. */
    fun depth(p: Vec3): Double = (rotation * p + translation).z

    /** Projects a world point, dividing by depth even when it is behind the camera, as OpenCV does. */
    fun project(p: Vec3): Pixel {
        val c = rotation * p + translation
        val straight = Pixel(focalPx * c.x / c.z + width / 2.0, focalPx * c.y / c.z + height / 2.0)
        return LensBend.bend(straight, bend, width, height)
    }

    /** The same camera behind a lens with [k] as its [LensBend]. */
    internal fun withBend(k: Double) = CameraPose(focalPx, width, height, rotation, translation, imageToFloorH, k)

    /** Floor point (x, y) in metres seen at an image pixel. */
    fun imageToFloor(u: Double, v: Double): Pair<Double, Double> {
        val s = LensBend.straighten(Pixel(u, v), bend, width, height)
        val q = imageToFloorH * Vec3(s.u, s.v, 1.0)
        return q.x / q.z to q.y / q.z
    }

    /** Unit direction, in court metres, of the line of sight through an image pixel. */
    fun ray(u: Double, v: Double): Vec3 {
        val s = LensBend.straighten(Pixel(u, v), bend, width, height)
        return (rotation.transpose() * Vec3((s.u - width / 2.0) / focalPx, (s.v - height / 2.0) / focalPx, 1.0)).normalized()
    }

    companion object {
        val NET_POST_TOPS: List<Vec3> = Sport.BADMINTON.netPostTops

        /**
         * corners: image points of the doubles corners in [Court.outline] order
         * (near-left, near-right, far-right, far-left as seen from behind the near baseline).
         *
         * Focal length, best source first: focalPx from the camera's metadata;
         * else the two net-post tops (left, right), whose height breaks the
         * flat-floor ambiguity; else the homography alone, which is fragile
         * (a fraction of a pixel of corner error can shift it by 20%).
         */
        fun fromCorners(
            corners: List<Pixel>,
            width: Int,
            height: Int,
            focalPx: Double? = null,
            postTops: List<Pixel>? = null,
            /** The lens's [LensBend] k: [corners] and [postTops] are as the bent picture shows them. */
            bend: Double = 0.0,
        ): CameraPose {
            require(corners.size == 4) { "Need the four doubles corners" }
            if (bend != 0.0) {
                val straight = fromCorners(
                    corners.map { LensBend.straighten(it, bend, width, height) }, width, height, focalPx,
                    postTops?.map { LensBend.straighten(it, bend, width, height) },
                )
                return CameraPose(straight.focalPx, width, height, straight.rotation, straight.translation, straight.imageToFloorH, bend)
            }
            val img = corners.map { it.u to it.v }
            val floorToImage = homography(Court.outline, img)
            val f = when {
                focalPx != null && focalPx > 0 -> focalPx
                postTops != null -> focalFromPosts(corners, postTops, width, height)
                else -> focalFromHomography(floorToImage, width, height)
            }
            val (r, t) = ippe(corners, f, width, height)
            return CameraPose(f, width, height, r, t, floorToImage.inverse())
        }

        /** A camera at position looking straight at target with no roll, as a level tripod would. */
        fun lookAt(position: Vec3, target: Vec3, width: Int, height: Int, hfovDeg: Double): CameraPose {
            val f = (width / 2.0) / tan(Math.toRadians(hfovDeg) / 2)
            val fwd = (target - position).normalized()
            val right = (fwd cross Vec3(0.0, 0.0, 1.0)).normalized()
            val down = fwd cross right
            val r = Mat3.fromRows(right, down, fwd)
            val t = -(r * position)
            // The floor plane z = 0 maps to the image through K [r1 r2 t].
            val k = intrinsics(f, width, height)
            val floorToImage = k * Mat3.fromCols(r.col(0), r.col(1), t)
            return CameraPose(f, width, height, r, t, floorToImage.inverse())
        }

        /** Zhang's orthonormality constraints with a known principal point and zero skew. */
        internal fun focalFromHomography(floorToImage: Mat3, width: Int, height: Int): Double {
            val shift = Mat3(doubleArrayOf(1.0, 0.0, -width / 2.0, 0.0, 1.0, -height / 2.0, 0.0, 0.0, 1.0))
            val hc = shift * floorToImage
            val (a1, b1, c1) = hc.col(0)
            val (a2, b2, c2) = hc.col(1)
            val estimates = buildList {
                if (abs(c1 * c2) > 1e-12) add(-(a1 * a2 + b1 * b2) / (c1 * c2))
                if (abs(c1 * c1 - c2 * c2) > 1e-12) add(-(a1 * a1 + b1 * b1 - a2 * a2 - b2 * b2) / (c1 * c1 - c2 * c2))
            }.filter { it > 0 }.sorted()
            require(estimates.isNotEmpty()) { "Cannot recover focal length from this view; pass focalPx explicitly." }
            val median = if (estimates.size == 2) (estimates[0] + estimates[1]) / 2 else estimates[0]
            return sqrt(median)
        }

        /** Picks the focal length whose floor-only pose best predicts the tapped post tops. */
        private fun focalFromPosts(corners: List<Pixel>, posts: List<Pixel>, width: Int, height: Int): Double {
            require(posts.size == 2) { "Need the left and right net-post tops" }
            val identity = Mat3(doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0))
            return minimizeBounded(0.3 * width, 3.0 * width, xatol = 0.5) { f ->
                val (r, t) = ippe(corners, f, width, height)
                val cam = CameraPose(f, width, height, r, t, identity)
                NET_POST_TOPS.indices.sumOf { i ->
                    val p = cam.project(NET_POST_TOPS[i])
                    val du = p.u - posts[i].u
                    val dv = p.v - posts[i].v
                    du * du + dv * dv
                }
            }
        }

        private fun intrinsics(f: Double, width: Int, height: Int) =
            Mat3(doubleArrayOf(f, 0.0, width / 2.0, 0.0, f, height / 2.0, 0.0, 0.0, 1.0))

        /**
         * Planar pose by IPPE (Collins and Bartoli, "Infinitesimal Plane-based
         * Pose Estimation"), as OpenCV's SOLVEPNP_IPPE computes it, so noisy taps
         * give the same pose as the Python. A plain homography decomposition
         * agrees only for exact corners: with a few pixels of tap error it
         * lands several centimetres away and reprojects 10 px or more off.
         *
         * The homography's first-order behaviour at the court centre fixes the
         * rotation up to a two-way flip; both candidates get a least-squares
         * translation and the one that reprojects the corners better wins.
         */
        private fun ippe(corners: List<Pixel>, f: Double, width: Int, height: Int): Pair<Mat3, Vec3> {
            val cx = Court.outline.sumOf { it.first } / 4
            val cy = Court.outline.sumOf { it.second } / 4
            val obj = Court.outline.map { (x, y) -> x - cx to y - cy }
            val img = corners.map { (it.u - width / 2.0) / f to (it.v - height / 2.0) / f }
            val h = homography(obj, img)
            val p = h[0, 2] / h[2, 2]
            val q = h[1, 2] / h[2, 2]
            val j00 = h[0, 0] / h[2, 2] - h[2, 0] / h[2, 2] * p
            val j01 = h[0, 1] / h[2, 2] - h[2, 1] / h[2, 2] * p
            val j10 = h[1, 0] / h[2, 2] - h[2, 0] / h[2, 2] * q
            val j11 = h[1, 1] / h[2, 2] - h[2, 1] / h[2, 2] * q

            // rv turns the optical axis onto the ray through the court centre.
            val s = sqrt(p * p + q * q + 1)
            val t = sqrt(p * p + q * q)
            val rv = if (t < 1e-12) {
                Mat3(doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0))
            } else {
                val cos = 1 / s
                val sin = sqrt(1 - 1 / (s * s))
                val k0 = p / t
                val k1 = q / t
                Mat3(
                    doubleArrayOf(
                        (cos - 1) * k0 * k0 + 1, k0 * k1 * (cos - 1), k0 * sin,
                        k0 * k1 * (cos - 1), (cos - 1) * k1 * k1 + 1, k1 * sin,
                        -k0 * sin, -k1 * sin, (cos - 1) * (k0 * k0 + k1 * k1) + 1,
                    ),
                )
            }
            val b00 = rv[0, 0] - p * rv[2, 0]
            val b01 = rv[0, 1] - p * rv[2, 1]
            val b10 = rv[1, 0] - q * rv[2, 0]
            val b11 = rv[1, 1] - q * rv[2, 1]
            val dtm = b00 * b11 - b10 * b01
            val a00 = (b11 * j00 - b01 * j10) / dtm
            val a01 = (b11 * j01 - b01 * j11) / dtm
            val a10 = (-b10 * j00 + b00 * j10) / dtm
            val a11 = (-b10 * j01 + b00 * j11) / dtm
            val ata00 = a00 * a00 + a01 * a01
            val ata01 = a00 * a10 + a01 * a11
            val ata11 = a10 * a10 + a11 * a11
            val gamma = sqrt(0.5 * (ata00 + ata11 + sqrt((ata00 - ata11) * (ata00 - ata11) + 4 * ata01 * ata01)))
            val r00 = a00 / gamma
            val r01 = a01 / gamma
            val r10 = a10 / gamma
            val r11 = a11 / gamma
            val c0 = sqrt(maxOf(0.0, 1 - r00 * r00 - r10 * r10))
            var c1 = sqrt(maxOf(0.0, 1 - r01 * r01 - r11 * r11))
            if (-r00 * r01 - r10 * r11 < 0) c1 = -c1

            fun candidate(sign: Double): Pair<Mat3, Vec3> {
                val col0 = Vec3(r00, r10, sign * c0)
                val col1 = Vec3(r01, r11, sign * c1)
                val r = rv * Mat3.fromCols(col0, col1, col0 cross col1)
                return r to translationFor(r, obj, img)
            }

            fun reprojection(pose: Pair<Mat3, Vec3>) = obj.indices.sumOf { i ->
                val c = pose.first * Vec3(obj[i].first, obj[i].second, 0.0) + pose.second
                val du = c.x / c.z - img[i].first
                val dv = c.y / c.z - img[i].second
                du * du + dv * dv
            }

            val first = candidate(1.0)
            val second = candidate(-1.0)
            val (r, tCentred) = if (reprojection(first) > reprojection(second)) second else first
            // Back from court-centred object points to the court frame.
            return r to tCentred - r * Vec3(cx, cy, 0.0)
        }

        /** Translation minimising the algebraic image error for a known rotation (a 3x3 linear solve). */
        private fun translationFor(r: Mat3, obj: List<Pair<Double, Double>>, img: List<Pair<Double, Double>>): Vec3 {
            val ata = Array(3) { DoubleArray(3) }
            val atb = DoubleArray(3)
            for (i in obj.indices) {
                val x = r * Vec3(obj[i].first, obj[i].second, 0.0)
                val (u, v) = img[i]
                // Rows of A: (1, 0, -u) and (0, 1, -v); right-hand sides u*x.z - x.x and v*x.z - x.y.
                val rows = listOf(doubleArrayOf(1.0, 0.0, -u) to u * x.z - x.x, doubleArrayOf(0.0, 1.0, -v) to v * x.z - x.y)
                for ((a, b) in rows) {
                    for (j in 0 until 3) {
                        atb[j] += a[j] * b
                        for (k in 0 until 3) ata[j][k] += a[j] * a[k]
                    }
                }
            }
            val t = solveLinear(ata, atb)
            return Vec3(t[0], t[1], t[2])
        }
    }
}
