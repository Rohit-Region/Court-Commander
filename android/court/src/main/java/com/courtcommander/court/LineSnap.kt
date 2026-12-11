package com.courtcommander.court

import kotlin.math.hypot

/**
 * Snaps a court onto its painted lines working in the picture itself, for a court whose corners are
 * out of view. Along every drawn line, where it is in the picture, the paint is looked for a little to
 * either side (it is brighter than the floor); the court is then refitted through every piece of paint
 * found, and the search repeated, nearer each time. Lines out of view are simply never searched, so it
 * does not matter how far outside the picture the corners lie.
 *
 * The court can be fitted bent as well, through [LensBend]: a wide lens bows the lines away from the
 * picture's centre, and no straight court sits on them all. Then the camera itself is fitted (where it
 * stands, which way it looks, its focal length and its bend) rather than a flat court shape: a court
 * shape free to take any form soaks up the bend in ways no camera could see, while a camera can only
 * ever draw a court some camera could have filmed.
 */
object LineSnap {
    /** A court snapped onto bent paint: its corners as the bent picture shows them, and the lens's bend. */
    data class Bent(val corners: List<Pixel>, val bend: Double)

    // Search reach to either side of each drawn line, in pixels at 1080p: wide first, then closer.
    private val REACH_1080 = doubleArrayOf(28.0, 16.0, 9.0, 5.0)
    // A bent fit starts wider: a straight court drawn on bowed paint misses it most at the picture's edge.
    // A camera cannot twist one line onto another's paint as a free court shape can, so the wider
    // reach is safe for it.
    private val BENT_REACH_1080 = doubleArrayOf(60.0, 40.0, 28.0, 16.0, 9.0, 5.0)
    private const val SAMPLES_PER_LINE = 48
    // Paint must stand this far above the floor beside it, in grey levels, to be taken for paint.
    private const val MIN_CONTRAST = 18
    private const val EDGE_PX = 3.0
    private const val MIN_FOUND = 16
    private const val ROUNDS = 2
    private const val BENT_ROUNDS = 4
    // Floor sampled this far either side of a drawn line, in pixels at 1080p, to see the paint stand out.
    private const val SIDE_PX = 6.0
    // A snap must lift the lines' brightness over the floor by at least this, in grey levels.
    private const val MIN_GAIN = 0.5
    // Paint further off its fitted line than this counts less: a shoe or a shadow beside a line.
    private const val FIT_SCALE_PX = 2.0

    /**
     * The four corners snapped onto the paint (in [Sport.outline] order), or null when too little paint
     * was found or the snap did not put the drawn lines on brighter paint than the circles did.
     */
    fun snap(width: Int, height: Int, pixels: ByteArray, corners: List<Pixel>, sport: Sport = Sport.BADMINTON): List<Pixel>? =
        snapModel(width, height, pixels, corners, 0.0, false, sport)?.corners

    /**
     * Like [snap], but the lens's bend is fitted too, starting from [bend]; [corners] are as the bent
     * picture shows them. Null when the paint found does not lift the drawn lines onto brighter paint.
     */
    fun snapBent(width: Int, height: Int, pixels: ByteArray, corners: List<Pixel>, bend: Double = 0.0, sport: Sport = Sport.BADMINTON): Bent? =
        snapModel(width, height, pixels, corners, bend, true, sport)

    /** The court drawn into the picture by a handful of numbers, which the snap fits. */
    private abstract class Model(val width: Int, val height: Int) {
        /** Where floor point (x, y) shows in the picture, or null behind the camera. */
        abstract fun at(x: Double, y: Double): Pixel?
        abstract val params: DoubleArray
        abstract fun with(x: DoubleArray): Model
        /** How far each number is expected to move in a fit, for the solver's step sizes, and its bounds. */
        abstract val steps: DoubleArray
        abstract val lo: DoubleArray
        abstract val hi: DoubleArray
        open val bend: Double get() = 0.0
    }

    /** A flat court shape through a straight lens: the floor-to-picture homography's eight numbers. */
    private class Flat(val h: Mat3, width: Int, height: Int, override val bend: Double = 0.0) : Model(width, height) {
        override fun at(x: Double, y: Double): Pixel? = at(h, x, y)?.let { LensBend.bend(it, bend, width, height) }
        override val params get() = DoubleArray(8) { h.m[it] / h.m[8] }
        override fun with(x: DoubleArray): Model = Flat(Mat3(DoubleArray(9) { if (it < 8) x[it] else 1.0 }), width, height, bend)
        override val steps get() = DoubleArray(8) { kotlin.math.abs(params[it]).coerceAtLeast(1e-6) }
        override val lo get() = DoubleArray(8) { Double.NEGATIVE_INFINITY }
        override val hi get() = DoubleArray(8) { Double.POSITIVE_INFINITY }
    }

    /**
     * A camera with a bending lens: a turn from [base] (3 numbers, axis times angle), its translation
     * (3, metres), the log of its focal length in pixels, and its [LensBend] k.
     */
    private class Lens(val base: Mat3, val x: DoubleArray, width: Int, height: Int) : Model(width, height) {
        private val r = turn(x[0], x[1], x[2]) * base
        private val f = kotlin.math.exp(x[6])
        override val bend get() = x[7]

        override fun at(x: Double, y: Double): Pixel? {
            val c = r * Vec3(x, y, 0.0) + Vec3(this.x[3], this.x[4], this.x[5])
            if (c.z < MIN_DEPTH_M) return null
            return LensBend.bend(Pixel(f * c.x / c.z + width / 2.0, f * c.y / c.z + height / 2.0), bend, width, height)
        }

        override val params get() = x.copyOf()
        override fun with(x: DoubleArray): Model = Lens(base, x, width, height)
        override val steps get() = doubleArrayOf(0.01, 0.01, 0.01, 0.1, 0.1, 0.1, 0.05, 0.1)
        override val lo get() = doubleArrayOf(-1.0, -1.0, -1.0, -50.0, -50.0, -50.0, kotlin.math.ln(MIN_FOCAL_PER_SIZE * maxOf(width, height)), LensBend.MIN)
        override val hi get() = doubleArrayOf(1.0, 1.0, 1.0, 50.0, 50.0, 50.0, kotlin.math.ln(MAX_FOCAL_PER_SIZE * maxOf(width, height)), LensBend.MAX)

        companion object {
            fun of(cam: CameraPose) = Lens(
                cam.rotation,
                doubleArrayOf(0.0, 0.0, 0.0, cam.translation.x, cam.translation.y, cam.translation.z, kotlin.math.ln(cam.focalPx), cam.bend),
                cam.width, cam.height,
            )

            /** Rotation by axis-times-angle (a, b, c): Rodrigues' formula. */
            fun turn(a: Double, b: Double, c: Double): Mat3 {
                val t = kotlin.math.sqrt(a * a + b * b + c * c)
                if (t < 1e-12) return Mat3(doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0))
                val kx = a / t
                val ky = b / t
                val kz = c / t
                val s = kotlin.math.sin(t)
                val v = 1 - kotlin.math.cos(t)
                return Mat3(
                    doubleArrayOf(
                        1 - v * (ky * ky + kz * kz), -s * kz + v * kx * ky, s * ky + v * kx * kz,
                        s * kz + v * kx * ky, 1 - v * (kx * kx + kz * kz), -s * kx + v * ky * kz,
                        -s * ky + v * kx * kz, s * kx + v * ky * kz, 1 - v * (kx * kx + ky * ky),
                    ),
                )
            }
        }
    }

    // Floor points nearer the lens than this are left out of the fit; they project wildly.
    private const val MIN_DEPTH_M = 0.2
    // Phone lenses, from beyond a 0.5x ultra-wide to a 3x zoom, in focal pixels per picture's long side.
    private const val MIN_FOCAL_PER_SIZE = 0.15
    private const val MAX_FOCAL_PER_SIZE = 3.0

    private fun snapModel(width: Int, height: Int, pixels: ByteArray, corners: List<Pixel>, bend: Double, fitBend: Boolean, sport: Sport): Bent? {
        val straight = corners.map { LensBend.straighten(it, bend, width, height) }
        val start: Model = if (fitBend) {
            // The camera the circles give, or, when their homography has no focal length, one of a typical lens.
            val cam = runCatching { CameraPose.fromCorners(corners, width, height, null, null, bend) }.getOrNull()
                ?: runCatching { CameraPose.fromCorners(corners, width, height, TYPICAL_FOCAL_PER_SIZE * maxOf(width, height), null, bend) }.getOrNull()
                ?: return null
            Lens.of(cam)
        } else {
            runCatching { Flat(homography(sport.outline, straight.map { it.u to it.v }), width, height, bend) }.getOrNull() ?: return null
        }
        var best = start
        var bestScore = onPaint(best, pixels, sport) ?: return null
        // A second round from where the first one got to: the nearest paint is found more often from closer.
        repeat(if (fitBend) BENT_ROUNDS else ROUNDS) {
            val next = round(best, pixels, sport) ?: return@repeat
            val score = onPaint(next, pixels, sport) ?: return@repeat
            if (score > bestScore + MIN_GAIN) { best = next; bestScore = score }
        }
        if (best === start) return null
        return Bent(sport.outline.map { (x, y) -> best.at(x, y) ?: return null }, best.bend)
    }

    private const val TYPICAL_FOCAL_PER_SIZE = 0.8

    /**
     * How well a court sits on the paint: the brightness on its drawn lines, where they are in view,
     * above the floor a few pixels to either side. Null when too little of the court is in view.
     */
    internal fun onPaint(corners: List<Pixel>, width: Int, height: Int, pixels: ByteArray, sport: Sport = Sport.BADMINTON, bend: Double = 0.0): Double? =
        runCatching {
            Flat(homography(sport.outline, corners.map { LensBend.straighten(it, bend, width, height).let { p -> p.u to p.v } }), width, height, bend)
        }.getOrNull()?.let { onPaint(it, pixels, sport) }

    private fun onPaint(m: Model, pixels: ByteArray, sport: Sport): Double? {
        val width = m.width
        val height = m.height
        val k = maxOf(width, height) / 1920.0
        val side = SIDE_PX * k
        var sum = 0.0
        var n = 0
        for (line in sport.lines) {
            val along = kotlin.math.abs(line.x1 - line.x0) >= kotlin.math.abs(line.y1 - line.y0)
            val mid = if (along) (line.y0 + line.y1) / 2 else (line.x0 + line.x1) / 2
            val a = if (along) minOf(line.x0, line.x1) else minOf(line.y0, line.y1)
            val b = if (along) maxOf(line.x0, line.x1) else maxOf(line.y0, line.y1)
            for (i in 0..SAMPLES_PER_LINE) {
                val t = a + (b - a) * i / SAMPLES_PER_LINE
                val (x, y) = if (along) t to mid else mid to t
                val p = m.at(x, y) ?: continue
                if (p.u < EDGE_PX + side || p.v < EDGE_PX + side || p.u > width - 1 - EDGE_PX - side || p.v > height - 1 - EDGE_PX - side) continue
                val q = (if (along) m.at(x + 0.05, y) else m.at(x, y + 0.05)) ?: continue
                val len = hypot(q.u - p.u, q.v - p.v).takeIf { it > 1e-6 } ?: continue
                val nu = -(q.v - p.v) / len
                val nv = (q.u - p.u) / len
                val on = sample(pixels, width, p.u, p.v)
                val off = (sample(pixels, width, p.u + side * nu, p.v + side * nv) + sample(pixels, width, p.u - side * nu, p.v - side * nv)) / 2
                sum += on - off
                n++
            }
        }
        return if (n >= MIN_FOUND) sum / n else null
    }

    /** One snap from [h]: paint looked for nearer and nearer, the court refitted to it each time. */
    private fun round(start: Model, pixels: ByteArray, sport: Sport): Model? {
        var m = start
        val width = start.width
        val height = start.height
        val k = maxOf(width, height) / 1920.0
        for (reach1080 in if (start is Lens) BENT_REACH_1080 else REACH_1080) {
            val reach = reach1080 * k
            val floor = ArrayList<Pair<Double, Double>>()
            val paint = ArrayList<Pixel>()
            val normal = ArrayList<Pixel>()
            for (line in sport.lines) {
                // Along the middle of the painted strip, its long way.
                val along = kotlin.math.abs(line.x1 - line.x0) >= kotlin.math.abs(line.y1 - line.y0)
                val mid = if (along) (line.y0 + line.y1) / 2 else (line.x0 + line.x1) / 2
                val a = if (along) minOf(line.x0, line.x1) else minOf(line.y0, line.y1)
                val b = if (along) maxOf(line.x0, line.x1) else maxOf(line.y0, line.y1)
                for (i in 0..SAMPLES_PER_LINE) {
                    val t = a + (b - a) * i / SAMPLES_PER_LINE
                    val (x, y) = if (along) t to mid else mid to t
                    val p = m.at(x, y) ?: continue
                    if (p.u < EDGE_PX + reach || p.v < EDGE_PX + reach || p.u > width - 1 - EDGE_PX - reach || p.v > height - 1 - EDGE_PX - reach) continue
                    // Across the line in the picture: square to its drawn direction there.
                    val q = (if (along) m.at(x + 0.05, y) else m.at(x, y + 0.05)) ?: continue
                    val du = q.u - p.u
                    val dv = q.v - p.v
                    val len = hypot(du, dv).takeIf { it > 1e-6 } ?: continue
                    val nu = -dv / len
                    val nv = du / len
                    val found = brightest(pixels, width, p, nu, nv, reach) ?: continue
                    floor += x to y
                    paint += found
                    normal += Pixel(nu, nv)
                }
            }
            if (floor.size < MIN_FOUND) return null
            // Paint found beside a line says where the line is across its width, not which point along it:
            // the court is fitted by how far across each drawn line its paint lies, nothing else.
            val base = m
            val resid = { x: DoubleArray ->
                val trial = base.with(x)
                DoubleArray(floor.size) { i ->
                    val q = trial.at(floor[i].first, floor[i].second)
                    if (q == null) 1e3 else (q.u - paint[i].u) * normal[i].u + (q.v - paint[i].v) * normal[i].v
                }
            }
            val sol = runCatching { robustLeastSquares(resid, base.params, base.lo, base.hi, base.steps, FIT_SCALE_PX * k, 200) }.getOrNull() ?: return null
            m = base.with(sol.x)
        }
        return m
    }

    /**
     * The paint across the line nearest [p], within [reach]: the closest bright peak that stands out
     * from the floor beside it. Not simply the brightest: far down the court the singles and doubles
     * sidelines, or two service lines, are only a few pixels apart, and the brightest may be the other one.
     */
    private fun brightest(pixels: ByteArray, width: Int, p: Pixel, nu: Double, nv: Double, reach: Double): Pixel? {
        val steps = maxOf(2, (2 * reach).toInt())
        val values = DoubleArray(steps + 1) { i ->
            val s = -reach + i * (2 * reach / steps)
            sample(pixels, width, p.u + s * nu, p.v + s * nv)
        }
        val floorLevel = values.sorted()[values.size / 2]
        var bestI = -1
        for (i in 1 until steps) {
            val v = values[i]
            if (v - floorLevel < MIN_CONTRAST || v < values[i - 1] || v < values[i + 1]) continue
            if (bestI < 0 || kotlin.math.abs(i - steps / 2) < kotlin.math.abs(bestI - steps / 2)) bestI = i
        }
        if (bestI < 0) return null
        val s = -reach + bestI * (2 * reach / steps)
        return Pixel(p.u + s * nu, p.v + s * nv)
    }

    private fun sample(pixels: ByteArray, width: Int, u: Double, v: Double): Double {
        val x0 = u.toInt()
        val y0 = v.toInt()
        val ax = u - x0
        val ay = v - y0
        fun g(x: Int, y: Int) = (pixels[y * width + x].toInt() and 0xFF).toDouble()
        return (g(x0, y0) * (1 - ax) + g(x0 + 1, y0) * ax) * (1 - ay) + (g(x0, y0 + 1) * (1 - ax) + g(x0 + 1, y0 + 1) * ax) * ay
    }

    private fun at(h: Mat3, x: Double, y: Double): Pixel? {
        val q = h * Vec3(x, y, 1.0)
        if (q.z <= 1e-9) return null
        return Pixel(q.x / q.z, q.y / q.z)
    }
}
