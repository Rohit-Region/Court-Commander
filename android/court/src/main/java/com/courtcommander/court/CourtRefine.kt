package com.courtcommander.court

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * Snaps four roughly tapped doubles corners onto the painted lines.
 *
 * Hand taps are only good to a few pixels, which is several centimetres at the
 * far end of the court. Fitting every painted line at once, rather than four
 * corners, pins the homography far more tightly: the frame is warped to a
 * top-down view with the tapped homography, and an ECC image alignment
 * (Evangelidis and Psarakis, 2008) finds the small homography that best
 * overlays the ideal court lines. Coarse-to-fine blurring widens the capture
 * range to roughly 10 cm.
 *
 * Mirrors courtcmd/camera.py (refine_corners) on top of OpenCV's
 * findTransformECC, warpPerspective and GaussianBlur, reproduced step for step
 * (including OpenCV's fixed-point blur of 8-bit images) so the corners agree
 * with the Python to a small fraction of a pixel.
 */
object CourtRefine {
    private const val PX_PER_M = 100.0
    private const val MARGIN_M = 0.5
    private val BLURS = intArrayOf(15, 7, 3)
    private const val MAX_ITERATIONS = 200
    private const val EPS = 1e-6

    /**
     * corners: tapped image points in [Sport.outline] order; pixels: row-major
     * 8-bit luma of an empty-court frame. Returns the refined corners, or the
     * taps unchanged when the alignment fails, so a bad frame never makes the
     * calibration worse than the user's own taps. sport supplies the lines to fit.
     */
    fun refineCorners(
        width: Int,
        height: Int,
        pixels: ByteArray,
        corners: List<Pixel>,
        sport: Sport = Sport.BADMINTON,
        /**
         * System.nanoTime() after which the taps are kept as they are. Taps far from the lines can
         * take every iteration at every blur, minutes on a phone; taps near them settle in seconds.
         */
        giveUpAtNanos: Long = Long.MAX_VALUE,
    ): List<Pixel> {
        require(corners.size == 4) { "Need the four doubles corners" }
        require(pixels.size == width * height) { "pixels must be width * height bytes" }
        // The top-down alignment below needs the whole court in the picture: with corners out of view most
        // of its picture is empty and it settles on nonsense. Then the lines in view are followed instead.
        if (corners.any { it.u !in 0.0..width.toDouble() || it.v !in 0.0..height.toDouble() }) {
            return LineSnap.snap(width, height, pixels, corners, sport)?.takeIf { r -> plausible(r, corners, width, height, sport) } ?: corners
        }
        val aligned = try {
            align(width, height, pixels, corners, sport, giveUpAtNanos).takeIf { r -> plausible(r, corners, width, height, sport) }
        } catch (e: EccFailure) {
            null
        } catch (e: IllegalArgumentException) {
            null // singular homography or Hessian
        }
        // Kept only when its lines sit on brighter paint than the taps' do: taps too far off for the
        // alignment's reach can make it settle on the wrong lines. The line-following snap, which
        // looks for the nearest paint, is tried then.
        // Both are tried and the one whose lines sit on the brightest paint wins: a court shifted by a line
        // lands partly on other paint and can look better than the taps, but never as good as the real fit,
        // which puts every line in view on paint.
        val before = LineSnap.onPaint(corners, width, height, pixels, sport) ?: return aligned ?: corners
        val followed = LineSnap.snap(width, height, pixels, corners, sport)?.takeIf { plausible(it, corners, width, height, sport) }
        return listOfNotNull(aligned, followed)
            .map { it to (LineSnap.onPaint(it, width, height, pixels, sport) ?: Double.NEGATIVE_INFINITY) }
            .filter { it.second > before }
            .maxByOrNull { it.second }?.first ?: corners
    }

    /**
     * [refineCorners], then the lens's bend fitted on top: a wide lens bows the lines, and the court
     * that sits on bowed paint is a bent one. The bent court is kept only when its lines sit on
     * brighter paint than the straight one's, so a lens with no bend keeps 0. [corners] and the
     * result are as the bent picture shows them; [bend] is where the fit starts.
     */
    fun refineBent(
        width: Int,
        height: Int,
        pixels: ByteArray,
        corners: List<Pixel>,
        bend: Double = 0.0,
        sport: Sport = Sport.BADMINTON,
        giveUpAtNanos: Long = Long.MAX_VALUE,
    ): LineSnap.Bent {
        val straight = if (bend == 0.0) refineCorners(width, height, pixels, corners, sport, giveUpAtNanos) else corners
        val start = LineSnap.Bent(straight, bend)
        val startScore = LineSnap.onPaint(straight, width, height, pixels, sport, bend) ?: return start
        // From the circles as well as from the straight snap: on bowed paint the straight snap stretches
        // the court to follow it, and a camera started from that stretched court can miss the real one.
        val bent = listOf(straight, corners).distinct()
            .mapNotNull { from -> LineSnap.snapBent(width, height, pixels, from, bend, sport) }
            .filter { it.corners.all { p -> p.u.isFinite() && p.v.isFinite() } }
            // Phone lenses bend barrel-wise or not at all. A fit that bent the other way, or ran to the
            // end of the range, locked onto other lines (the next court, a wall) and drew the court off
            // the paint; the straight court is the safer one.
            .filter { it.bend <= 0.0 && it.bend > LensBend.MIN + PINNED_BEND }
            // Corners pulled together lay every side of the court along one painted line, which reads
            // as strong paint; a real court keeps its corners well apart in the picture.
            .filter { !collapsed(it.corners, width, height) }
            .mapNotNull { b -> LineSnap.onPaint(b.corners, width, height, pixels, sport, b.bend)?.let { b to it } }
            .maxByOrNull { it.second } ?: return start
        return if (bent.second > startScore + MIN_BEND_GAIN) bent.first else start
    }

    // A bent court must lift its lines onto paint by this much more, in grey levels, than the straight one.
    private const val MIN_BEND_GAIN = 1.0

    // Two corners closer than this share of the picture's diagonal is a court folded onto one line.
    private const val MIN_CORNER_GAP_SHARE = 0.05

    private fun collapsed(c: List<Pixel>, width: Int, height: Int): Boolean {
        val gap = MIN_CORNER_GAP_SHARE * kotlin.math.hypot(width.toDouble(), height.toDouble())
        return c.indices.any { i -> (i + 1 until c.size).any { j -> kotlin.math.hypot(c[i].u - c[j].u, c[i].v - c[j].v) < gap } }
    }

    // A fitted bend this close to the end of the allowed range was stopped by the range, not the paint.
    private const val PINNED_BEND = 0.01

    private class EccFailure(message: String) : Exception(message)

    /** Snapping nudges taps onto nearby lines; more than this share of the picture means it locked onto something else. */
    private const val MAX_MOVE_SHARE = 0.08

    /**
     * Refined corners that jumped far from the taps came from lines that are not the court (or no
     * court at all), and are worse than the taps themselves. A corner in view must stay in view and
     * move little. A corner out of view is judged by the court lines that are in view instead: placed
     * far outside the picture, it swings a long way for a small, right correction of what is seen.
     */
    private fun plausible(r: List<Pixel>, taps: List<Pixel>, width: Int, height: Int, sport: Sport): Boolean {
        val reach = MAX_MOVE_SHARE * kotlin.math.hypot(width.toDouble(), height.toDouble())
        fun inView(p: Pixel) = p.u in 0.0..width.toDouble() && p.v in 0.0..height.toDouble()
        if (r.any { !it.u.isFinite() || !it.v.isFinite() }) return false
        for (i in r.indices) {
            if (!inView(taps[i])) continue
            if (!inView(r[i]) || kotlin.math.hypot(r[i].u - taps[i].u, r[i].v - taps[i].v) > reach) return false
        }
        if (taps.all(::inView)) return true
        val before = homography(sport.outline, taps.map { it.u to it.v })
        val after = homography(sport.outline, r.map { it.u to it.v })
        fun at(m: Mat3, x: Double, y: Double): Pixel = (m * Vec3(x, y, 1.0)).let { Pixel(it.x / it.z, it.y / it.z) }
        var seen = 0
        for (line in sport.lines) for (k in 0..LINE_SAMPLES) {
            val t = k.toDouble() / LINE_SAMPLES
            val x = line.x0 + (line.x1 - line.x0) * t
            val y = line.y0 + (line.y1 - line.y0) * t
            val a = at(before, x, y)
            if (!inView(a)) continue
            val b = at(after, x, y)
            if (!b.u.isFinite() || kotlin.math.hypot(b.u - a.u, b.v - a.v) > reach) return false
            seen++
        }
        // Too little of the court in view to judge a snap by: keep the taps.
        return seen >= MIN_SEEN_SAMPLES
    }

    private const val LINE_SAMPLES = 20
    private const val MIN_SEEN_SAMPLES = 12

    private fun align(width: Int, height: Int, pixels: ByteArray, corners: List<Pixel>, sport: Sport, giveUpAtNanos: Long): List<Pixel> {
        val floorToImage = homography(sport.outline, corners.map { it.u to it.v })
        val tmpl = template(sport)
        val s = scale()
        val imageToTemplate = s * floorToImage.inverse()
        val warped = warpBytes(Gray(width, height, pixels.toUnsignedInts()), imageToTemplate.inverse(), tmpl.width, tmpl.height)
        val w = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
        for (k in BLURS) ecc(gaussianBlur(tmpl, k), gaussianBlur(warped, k), w, giveUpAtNanos)
        // Template x maps to the warped frame at W x, which is the image at M^-1 W x, and template x = S floor.
        val corrected = imageToTemplate.inverse() * Mat3(DoubleArray(9) { w[it].toDouble() }) * s
        return sport.outline.map { (x, y) ->
            val q = corrected * Vec3(x, y, 1.0)
            Pixel(q.x / q.z, q.y / q.z)
        }
    }

    /** An 8-bit grey image held as ints 0..255. */
    private class Gray(val width: Int, val height: Int, val v: IntArray)

    private fun ByteArray.toUnsignedInts() = IntArray(size) { this[it].toInt() and 0xff }

    private fun scale() = Mat3(doubleArrayOf(PX_PER_M, 0.0, PX_PER_M * MARGIN_M, 0.0, PX_PER_M, PX_PER_M * MARGIN_M, 0.0, 0.0, 1.0))

    /** Ideal court lines as a top-down 8-bit image, drawn as cv2.rectangle fills them (both corners inclusive). */
    private fun template(sport: Sport): Gray {
        val w = Math.rint((sport.width + 2 * MARGIN_M) * PX_PER_M).toInt()
        val h = Math.rint((sport.length + 2 * MARGIN_M) * PX_PER_M).toInt()
        val img = IntArray(w * h)
        fun px(m: Double) = Math.rint(PX_PER_M * m + PX_PER_M * MARGIN_M).toInt()
        for ((x0, y0, x1, y1) in sport.lines) {
            val c0 = maxOf(0, minOf(px(x0), px(x1)))
            val c1 = minOf(w - 1, maxOf(px(x0), px(x1)))
            val r0 = maxOf(0, minOf(px(y0), px(y1)))
            val r1 = minOf(h - 1, maxOf(px(y0), px(y1)))
            for (r in r0..r1) for (c in c0..c1) img[r * w + c] = 255
        }
        return Gray(w, h, img)
    }

    /**
     * warpPerspective with INTER_LINEAR on 8-bit input: dst(x, y) = src(map (x, y)),
     * zero outside the source, rounded to the nearest grey level.
     */
    private fun warpBytes(src: Gray, map: Mat3, w: Int, h: Int): Gray {
        val out = IntArray(w * h)
        val m = map.m
        for (y in 0 until h) for (x in 0 until w) {
            val d = m[6] * x + m[7] * y + m[8]
            val sx = (m[0] * x + m[1] * y + m[2]) / d
            val sy = (m[3] * x + m[4] * y + m[5]) / d
            val fx = floor(sx)
            val fy = floor(sy)
            if (fx < -1 || fy < -1 || fx >= src.width || fy >= src.height) continue
            val x0 = fx.toInt()
            val y0 = fy.toInt()
            val ax = sx - fx
            val ay = sy - fy
            fun at(c: Int, r: Int) = if (c < 0 || r < 0 || c >= src.width || r >= src.height) 0.0 else src.v[r * src.width + c].toDouble()
            val top = at(x0, y0) * (1 - ax) + at(x0 + 1, y0) * ax
            val bottom = at(x0, y0 + 1) * (1 - ax) + at(x0 + 1, y0 + 1) * ax
            out[y * w + x] = Math.rint(top * (1 - ay) + bottom * ay).toInt().coerceIn(0, 255)
        }
        return Gray(w, h, out)
    }

    /**
     * cv2.GaussianBlur(img, (n, n), 0) on 8-bit input, bit for bit. OpenCV blurs
     * 8-bit images in fixed point with a kernel quantised to 1/256. Measured
     * against OpenCV 5.0: up to 7 taps it rounds once after both passes; larger
     * kernels round the vertical pass to whole grey levels before the
     * horizontal one. Borders reflect without repeating the edge pixel.
     */
    private fun gaussianBlur(img: Gray, n: Int): Gray {
        if (n == 1) return img
        val k = fixedPointKernel(n)
        val r = n / 2
        val w = img.width
        val h = img.height
        val roundBetween = n > 7
        val vertical = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var acc = 0
            for (i in 0 until n) acc += k[i] * img.v[reflect101(y + i - r, h) * w + x]
            vertical[y * w + x] = if (roundBetween) (acc + 128) shr 8 else acc
        }
        val out = IntArray(w * h)
        val shift = if (roundBetween) 8 else 16
        val half = 1 shl (shift - 1)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var acc = 0
                for (i in 0 until n) acc += k[i] * vertical[row + reflect101(x + i - r, w)]
                out[row + x] = minOf(255, (acc + half) shr shift)
            }
        }
        return Gray(w, h, out)
    }

    private fun reflect101(i: Int, n: Int) = when {
        i < 0 -> -i
        i >= n -> 2 * n - 2 - i
        else -> i
    }

    /**
     * OpenCV's sigma-0 Gaussian kernel in units of 1/256: fixed tables up to 7
     * taps, otherwise sigma = 0.3 ((n - 1) / 2 - 1) + 0.8. The quantisation
     * carries each tap's rounding error outward-in to the next, and the centre
     * takes whatever makes the taps sum to exactly 256.
     */
    internal fun fixedPointKernel(n: Int): IntArray {
        require(n % 2 == 1 && n > 0) { "Kernel size must be odd" }
        val exact: DoubleArray = when (n) {
            1 -> doubleArrayOf(1.0)
            3 -> doubleArrayOf(0.25, 0.5, 0.25)
            5 -> doubleArrayOf(0.0625, 0.25, 0.375, 0.25, 0.0625)
            7 -> doubleArrayOf(0.03125, 0.109375, 0.21875, 0.28125, 0.21875, 0.109375, 0.03125)
            else -> {
                val sigma = n * 0.15 + 0.35
                val scale2 = -0.125 / (sigma * sigma)
                // x steps in twos from 1 - n, i.e. twice the offset from the centre.
                val side = DoubleArray(n / 2) { i -> val x = 1 - n + 2 * i; exp((x * x) * scale2) }
                val sum = 2 * side.sum() + 1.0
                DoubleArray(n) { i -> if (i == n / 2) 1.0 / sum else side[minOf(i, n - 1 - i)] / sum }
            }
        }
        val out = IntArray(n)
        var err = 0.0
        var sum = 0
        for (i in 0 until n / 2) {
            val adj = exact[i] * 256 + err
            val v = Math.rint(adj).toInt()
            err = adj - v
            out[i] = v
            out[n - 1 - i] = v
            sum += v
        }
        out[n / 2] = 256 - 2 * sum
        return out
    }

    /**
     * OpenCV's findTransformECC with MOTION_HOMOGRAPHY, no mask and no extra
     * blur, refining w (row-major, w[8] fixed at 1) in place.
     *
     * Each iteration warps the input and its central-difference gradient back
     * onto the template, normalises both to zero mean over the pixels that
     * land inside the input, and takes the closed-form step that maximises the
     * correlation coefficient rho; lambda rescales the template so a change in
     * brightness or contrast is not mistaken for misalignment. It stops after
     * MAX_ITERATIONS or when rho changes by less than EPS, still applying the
     * step of the final iteration, as OpenCV does.
     *
     * Sums that OpenCV forms over whole images are accumulated in one pass:
     * zero-meaning only touches masked pixels, so each projection splits into
     * a raw sum minus the mean times a masked sum.
     */
    private fun ecc(template: Gray, input: Gray, w: FloatArray, giveUpAtNanos: Long) {
        val ws = template.width
        val hs = template.height
        val wi = input.width
        val hi = input.height
        val img = FloatArray(wi * hi) { input.v[it].toFloat() }
        val gx = FloatArray(wi * hi)
        val gy = FloatArray(wi * hi)
        for (y in 0 until hi) for (x in 0 until wi) {
            val l = img[y * wi + reflect101(x - 1, wi)]
            val r = img[y * wi + reflect101(x + 1, wi)]
            val u = img[reflect101(y - 1, hi) * wi + x]
            val d = img[reflect101(y + 1, hi) * wi + x]
            gx[y * wi + x] = 0.5f * r - 0.5f * l
            gy[y * wi + x] = 0.5f * d - 0.5f * u
        }

        val hess = Array(8) { DoubleArray(8) }
        val jImg = DoubleArray(8) // sum over all pixels of J * warped
        val jMask = DoubleArray(8) // sum over masked pixels of J
        val jTmpl = DoubleArray(8) // sum over masked pixels of J * template
        val j = DoubleArray(8)
        var rho = -1.0
        var lastRho = -EPS
        var iteration = 0
        while (iteration < MAX_ITERATIONS && abs(rho - lastRho) >= EPS) {
            iteration++
            if (System.nanoTime() > giveUpAtNanos) throw EccFailure("ran out of time")
            for (a in 0 until 8) {
                hess[a].fill(0.0)
                jImg[a] = 0.0
                jMask[a] = 0.0
                jTmpl[a] = 0.0
            }
            var count = 0L
            var sumI = 0.0
            var sumII = 0.0
            var sumT = 0.0
            var sumTT = 0.0
            var sumTI = 0.0
            val h = DoubleArray(9) { w[it].toDouble() }
            for (y in 0 until hs) for (x in 0 until ws) {
                val den = h[6] * x + h[7] * y + h[8]
                val sx = (h[0] * x + h[1] * y + h[2]) / den
                val sy = (h[3] * x + h[4] * y + h[5]) / den
                val fx = floor(sx)
                val fy = floor(sy)
                var iv = 0.0
                var gxv = 0.0
                var gyv = 0.0
                if (fx >= -1 && fy >= -1 && fx < wi && fy < hi) {
                    val x0 = fx.toInt()
                    val y0 = fy.toInt()
                    val ax = sx - fx
                    val ay = sy - fy
                    for (c in 0 until 4) {
                        val cx = x0 + (c and 1)
                        val cy = y0 + (c shr 1)
                        if (cx < 0 || cy < 0 || cx >= wi || cy >= hi) continue
                        val wt = (if (c and 1 == 1) ax else 1 - ax) * (if (c shr 1 == 1) ay else 1 - ay)
                        val idx = cy * wi + cx
                        iv += wt * img[idx]
                        gxv += wt * gx[idx]
                        gyv += wt * gy[idx]
                    }
                }
                val nx = Math.rint(sx)
                val ny = Math.rint(sy)
                val inMask = nx >= 0 && ny >= 0 && nx < wi && ny < hi

                // The Jacobian of the warped image with respect to the eight homography
                // entries, in OpenCV's parameter order (column-major, h22 fixed).
                val g1 = gxv / den
                val g2 = gyv / den
                val hatX = -sx
                val hatY = -sy
                val t = hatX * g1 + hatY * g2
                j[0] = g1 * x; j[1] = g2 * x; j[2] = t * x
                j[3] = g1 * y; j[4] = g2 * y; j[5] = t * y
                j[6] = g1; j[7] = g2
                for (a in 0 until 8) {
                    val ja = j[a]
                    jImg[a] += ja * iv
                    val row = hess[a]
                    for (b in a until 8) row[b] += ja * j[b]
                }
                if (inMask) {
                    val tv = template.v[y * ws + x].toDouble()
                    count++
                    sumI += iv
                    sumII += iv * iv
                    sumT += tv
                    sumTT += tv * tv
                    sumTI += tv * iv
                    for (a in 0 until 8) {
                        jMask[a] += j[a]
                        jTmpl[a] += j[a] * tv
                    }
                }
            }
            if (count == 0L) throw EccFailure("No overlap")
            for (a in 0 until 8) for (b in 0 until a) hess[a][b] = hess[b][a]
            val meanI = sumI / count
            val meanT = sumT / count
            val imgNorm2 = maxOf(0.0, sumII - count * meanI * meanI)
            val tmplNorm2 = maxOf(0.0, sumTT - count * meanT * meanT)
            val correlation = sumTI - count * meanT * meanI
            lastRho = rho
            rho = correlation / (sqrt(imgNorm2) * sqrt(tmplNorm2))
            if (rho.isNaN()) throw EccFailure("NaN encountered")

            val imageProjection = DoubleArray(8) { jImg[it] - meanI * jMask[it] }
            val templateProjection = DoubleArray(8) { jTmpl[it] - meanT * jMask[it] }
            val ipHess = solveLinear(hess, imageProjection)
            val lambdaN = imgNorm2 - dot(imageProjection, ipHess)
            val lambdaD = correlation - dot(templateProjection, ipHess)
            if (lambdaD <= 0.0) throw EccFailure("Correlation would be minimised; images uncorrelated or not overlapping")
            val lambda = lambdaN / lambdaD
            val errorProjection = DoubleArray(8) { lambda * templateProjection[it] - imageProjection[it] }
            val dp = solveLinear(hess, errorProjection)
            for (a in 0 until 8) w[PARAM_INDEX[a]] = w[PARAM_INDEX[a]] + dp[a].toFloat()
        }
    }

    /** Where each ECC parameter lives in the row-major 3x3 warp. */
    private val PARAM_INDEX = intArrayOf(0, 3, 6, 1, 4, 7, 2, 5)

    private fun dot(a: DoubleArray, b: DoubleArray) = a.indices.sumOf { a[it] * b[it] }
}
