package com.courtcommander.court

import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * The court found from a slow sweep of the phone on its tripod, placed in the
 * view the phone is left at for play.
 *
 * Turning on a tripod head keeps the lens in one place, so any two frames of
 * the sweep differ by a turn alone, and one frame maps onto another exactly
 * through the turn. The turn between frames is measured from the pictures
 * themselves (no gyro, so no sensor clock to line up), chained over the
 * sweep, and used to paint one wide picture looking where the final view
 * looks. [CourtFinder] finds the court in that wide picture, and its corners
 * carry into the final view unchanged in direction: corners the final view
 * cannot see still land where they really are, just outside the picture.
 *
 * Frames are given in order with [add]; the last one given is the playing
 * view. A sweep that cannot be followed (too fast, or the phone was carried
 * rather than turned) throws [Lost].
 */
class SweepScan(
    /** Full frame size, as stored. */
    private val width: Int,
    private val height: Int,
    /** Focal length in full-frame pixels. */
    private val focalPx: Double,
) {
    class Lost(val frame: Int) : Exception("The sweep could not be followed at frame $frame: turn more slowly, and turn the phone on the tripod rather than carrying it")

    class NoCourt : Exception("No court found in the sweep")

    class Result(
        /** Outer court corners in the playing view's pixels, in [Sport.outline] order; some may lie outside it. */
        val corners: List<Pixel>,
        /** Share of the court drawn over the wide picture that landed on paint. */
        val score: Double,
        /** The wide picture the court was found in, for a look when a scan goes wrong. */
        val mosaic: GrayFrame,
        /** Degrees covered across and up and down, in the stored frame's axes. */
        val acrossDeg: Double,
        val downDeg: Double,
    )

    private class Level(val w: Int, val h: Int, val px: FloatArray, val f: Double)
    private class Key(val w: Int, val h: Int, val px: ByteArray, val f: Double, val rotation: Mat3)

    private var previous: List<Level>? = null
    /** Turn from the first frame to the latest. */
    private var turned = IDENTITY
    /** Turn between the last two frames: the guess for the next, as a steady sweep keeps its pace. */
    private var step = IDENTITY
    private val keys = ArrayList<Key>()
    private var lastFrame: GrayFrame? = null
    private var count = 0

    /** Turn from the first frame to the latest, for tests. */
    internal val turnSoFar: Mat3 get() = turned

    fun add(frame: GrayFrame) {
        require(frame.width == width && frame.height == height) { "every frame must be the full frame size" }
        val levels = pyramid(frame)
        val prev = previous
        if (prev != null) {
            step = turnBetween(prev, levels, step) ?: throw Lost(count)
            turned = step * turned
        }
        previous = levels
        lastFrame = frame
        if (keys.isEmpty() || angleDeg(keys.last().rotation, turned) >= KEY_DEG) keys += key(frame, turned)
        count++
    }

    /** The court in the last frame added; [uprightDegrees] is how far stored frames turn to stand upright. */
    fun finish(uprightDegrees: Int, sport: Sport = Sport.BADMINTON): Result {
        val last = lastFrame ?: throw NoCourt()
        if (angleDeg(keys.last().rotation, turned) > 0.01) keys += key(last, turned)
        val toFinal = turned
        // Each keyframe's turn from the final view, and where it looks in the final view's axes.
        val fromFinal = keys.map { it.rotation * toFinal.transpose() }
        val looks = fromFinal.map { it.transpose() * Vec3(0.0, 0.0, 1.0) }

        // The wide picture spans every keyframe, up to a limit no flat picture can pass.
        val reach = tan(Math.toRadians(MAX_HALF_ANGLE_DEG))
        var x0 = Double.MAX_VALUE; var x1 = -Double.MAX_VALUE; var y0 = Double.MAX_VALUE; var y1 = -Double.MAX_VALUE
        for ((k, key) in keys.withIndex()) {
            for ((cu, cv) in listOf(0.0 to 0.0, key.w.toDouble() to 0.0, 0.0 to key.h.toDouble(), key.w.toDouble() to key.h.toDouble())) {
                val r = fromFinal[k].transpose() * Vec3((cu - key.w / 2.0) / key.f, (cv - key.h / 2.0) / key.f, 1.0)
                if (r.z <= 0.1) { x0 = -reach; x1 = reach; y0 = min(y0, -reach); y1 = max(y1, reach); continue }
                x0 = min(x0, (r.x / r.z).coerceIn(-reach, reach)); x1 = max(x1, (r.x / r.z).coerceIn(-reach, reach))
                y0 = min(y0, (r.y / r.z).coerceIn(-reach, reach)); y1 = max(y1, (r.y / r.z).coerceIn(-reach, reach))
            }
        }
        val keyF = keys.last().f
        // A first wide picture of everything swept, to find the court in.
        val wide = Patch(x0, y0, minOf(MOSAIC_SIZE / (x1 - x0), MOSAIC_SIZE / (y1 - y0), keyF), x1 - x0, y1 - y0)
        val mosaic = paint(wide, fromFinal, looks)
        val found = CourtFinder.findTurned(wide.w, wide.h, mosaic, uprightDegrees, sport) ?: throw NoCourt()
        // Then a sharper one of the court alone: the whole court is in it, so every line can pull
        // its corners into place, which the playing view cannot do for corners it does not see.
        val rays = found.corners.map { wide.ray(it) }
        val rx0 = rays.minOf { it.first }; val rx1 = rays.maxOf { it.first }
        val ry0 = rays.minOf { it.second }; val ry1 = rays.maxOf { it.second }
        val pad = 0.08 * max(rx1 - rx0, ry1 - ry0)
        val sharp = Patch(rx0 - pad, ry0 - pad, minOf(FINE_SIZE / (rx1 - rx0 + 2 * pad), FINE_SIZE / (ry1 - ry0 + 2 * pad), keyF), rx1 - rx0 + 2 * pad, ry1 - ry0 + 2 * pad)
        val fine = paint(sharp, fromFinal, looks)
        val start = rays.map { sharp.pixel(it) }
        val settled = CourtRefine.refineCorners(sharp.w, sharp.h, fine, start, sport, System.nanoTime() + REFINE_LIMIT_NS)
        val corners = settled.map { p -> sharp.ray(p).let { (rx, ry) -> Pixel(focalPx * rx + width / 2.0, focalPx * ry + height / 2.0) } }
        val across = looks.map { Math.toDegrees(kotlin.math.atan2(it.x, it.z)) }
        val down = looks.map { Math.toDegrees(kotlin.math.atan2(it.y, it.z)) }
        return Result(corners, found.score, GrayFrame(wide.w, wide.h, mosaic), across.max() - across.min(), down.max() - down.min())
    }

    /**
     * A flat picture looking where the playing view looks: tangents [x0]..[x0]+[spanX] across and
     * [y0]..[y0]+[spanY] down, at [f] pixels per unit tangent.
     */
    private class Patch(val x0: Double, val y0: Double, val f: Double, spanX: Double, spanY: Double) {
        val w = ceil(spanX * f).toInt().coerceAtLeast(2)
        val h = ceil(spanY * f).toInt().coerceAtLeast(2)
        fun ray(p: Pixel) = (p.u / f + x0) to (p.v / f + y0)
        fun pixel(r: Pair<Double, Double>) = Pixel((r.first - x0) * f, (r.second - y0) * f)
    }

    private fun paint(patch: Patch, fromFinal: List<Mat3>, looks: List<Vec3>): ByteArray {
        val out = ByteArray(patch.w * patch.h)
        val seen = BooleanArray(out.size)
        for (v in 0 until patch.h) {
            val ry = (v + 0.5) / patch.f + patch.y0
            for (u in 0 until patch.w) {
                val rx = (u + 0.5) / patch.f + patch.x0
                // From the keyframe looking most nearly this way: its least stretched part.
                var best = -1
                var bestDot = -Double.MAX_VALUE
                for (k in looks.indices) {
                    val d = looks[k].x * rx + looks[k].y * ry + looks[k].z
                    if (d > bestDot) { bestDot = d; best = k }
                }
                val key = keys[best]
                val r = fromFinal[best] * Vec3(rx, ry, 1.0)
                if (r.z <= 0) continue
                val ku = key.f * r.x / r.z + key.w / 2.0 - 0.5
                val kv = key.f * r.y / r.z + key.h / 2.0 - 0.5
                if (ku < 0 || kv < 0 || ku > key.w - 1.001 || kv > key.h - 1.001) continue
                out[v * patch.w + u] = bilinear(key.px, key.w, ku, kv).roundToInt().coerceIn(0, 255).toByte()
                seen[v * patch.w + u] = true
            }
        }
        // What the sweep never saw is left at the average grey, not black: black would read as dark
        // floor and argue with the lines when they are settled.
        var sum = 0L
        var n = 0
        for (i in out.indices) if (seen[i]) { sum += out[i].toInt() and 0xFF; n++ }
        val fill = (if (n > 0) sum / n else 0L).toInt().toByte()
        for (i in out.indices) if (!seen[i]) out[i] = fill
        return out
    }

    private fun key(frame: GrayFrame, rotation: Mat3): Key {
        val kw = min(KEY_WIDTH, width)
        val kh = (height.toLong() * kw / width).toInt()
        val px = resize(frame, kw, kh)
        return Key(kw, kh, ByteArray(px.size) { px[it].roundToInt().coerceIn(0, 255).toByte() }, focalPx * kw / width, rotation)
    }

    private fun pyramid(frame: GrayFrame): List<Level> {
        val w0 = min(TRACK_WIDTH, width)
        val h0 = (height.toLong() * w0 / width).toInt()
        val fine = Level(w0, h0, resize(frame, w0, h0), focalPx * w0 / width)
        val levels = arrayListOf(fine)
        while (levels.size < 3) {
            val l = levels.last()
            val w = l.w / 2
            val h = l.h / 2
            val px = FloatArray(w * h) { i ->
                val x = 2 * (i % w)
                val y = 2 * (i / w)
                (l.px[y * l.w + x] + l.px[y * l.w + x + 1] + l.px[(y + 1) * l.w + x] + l.px[(y + 1) * l.w + x + 1]) / 4
            }
            levels += Level(w, h, px, l.f / 2)
        }
        return levels // finest first
    }

    /**
     * The turn taking frame [a]'s view to frame [b]'s, or null when the two cannot be matched. A
     * rough search on the smallest pictures, then least squares on the grey levels, finer each time.
     */
    private fun turnBetween(a: List<Level>, b: List<Level>, guess: Mat3): Mat3? {
        var r = roughSearch(a.last(), b.last(), guess)
        for (level in a.indices.reversed()) r = refine(a[level], b[level], r)
        val fit = mismatch(a.first(), b.first(), r) ?: return null
        return if (fit.overlap >= MIN_OVERLAP && fit.median <= MAX_MISMATCH && correlation(a.first(), b.first(), r) >= MIN_CORRELATION) r else null
    }

    private fun roughSearch(a: Level, b: Level, guess: Mat3): Mat3 {
        var best = guess
        var bestCost = mismatch(a, b, guess, every = 2)?.takeIf { it.overlap >= MIN_OVERLAP }?.mean ?: Double.MAX_VALUE
        val stepDeg = Math.toDegrees(1.0 / a.f) // a pixel of the smallest picture
        val n = (ROUGH_DEG / stepDeg).roundToInt()
        for (i in -n..n) for (j in -n..n) {
            val r = rotation(Vec3(Math.toRadians(j * stepDeg), Math.toRadians(i * stepDeg), 0.0)) * guess
            val m = mismatch(a, b, r, every = 2) ?: continue
            if (m.overlap >= MIN_OVERLAP && m.mean < bestCost) { bestCost = m.mean; best = r }
        }
        return best
    }

    /** Gauss-Newton on the three turn angles, with outliers (a player walking past) given less say. */
    private fun refine(a: Level, b: Level, start: Mat3): Mat3 {
        var r = start
        val delta = 0.5 / a.f
        repeat(8) {
            val base = residuals(a, b, r) ?: return r
            val shifted = (0 until 3).map { k ->
                val e = DoubleArray(3).also { it[k] = delta }
                residuals(a, b, rotation(Vec3(e[0], e[1], e[2])) * r, base.points) ?: return r
            }
            val jtj = DoubleArray(9)
            val jtr = DoubleArray(3)
            for (i in base.values.indices) {
                val ri = base.values[i]
                if (ri.isNaN()) continue
                val j = DoubleArray(3) { k -> (shifted[k].values[i] - ri) / delta }
                if (j.any { it.isNaN() }) continue
                val w = if (abs(ri) <= HUBER) 1.0 else HUBER / abs(ri)
                for (p in 0 until 3) {
                    jtr[p] += w * j[p] * ri
                    for (q in 0 until 3) jtj[p * 3 + q] += w * j[p] * j[q]
                }
            }
            for (p in 0 until 3) jtj[p * 4] *= 1.0 + 1e-6
            val d = solve3(jtj, jtr) ?: return r
            r = rotation(Vec3(-d[0], -d[1], -d[2])) * r
            if (sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2]) * a.f < 0.02) return r
        }
        return r
    }

    private class Residuals(val points: IntArray, val values: DoubleArray)

    /**
     * Grey difference of [b], seen through turn [r], against [a] at the sampled points of [a]
     * ([points], or picked here where the picture has detail), less their mean, so a change of
     * exposure during the sweep is not taken for a turn. NaN where the point leaves [b].
     */
    private fun residuals(a: Level, b: Level, r: Mat3, points: IntArray? = null): Residuals? {
        val pts = points ?: run {
            val list = ArrayList<Int>()
            val every = if (a.w <= 100) 1 else 2
            for (y in 2 until a.h - 2 step every) for (x in 2 until a.w - 2 step every) {
                val gx = a.px[y * a.w + x + 1] - a.px[y * a.w + x - 1]
                val gy = a.px[(y + 1) * a.w + x] - a.px[(y - 1) * a.w + x]
                if (a.w <= 100 || abs(gx) + abs(gy) >= MIN_DETAIL) list += y * a.w + x
            }
            list.toIntArray()
        }
        if (pts.size < 30) return null
        val h = homography(r, a.f, a.w, a.h, b.f, b.w, b.h)
        val values = DoubleArray(pts.size) { Double.NaN }
        var sum = 0.0
        var n = 0
        for ((i, p) in pts.withIndex()) {
            val x = (p % a.w).toDouble()
            val y = (p / a.w).toDouble()
            val z = h[6] * x + h[7] * y + h[8]
            if (z <= 0) continue
            val u = (h[0] * x + h[1] * y + h[2]) / z
            val v = (h[3] * x + h[4] * y + h[5]) / z
            if (u < 0 || v < 0 || u > b.w - 1.001 || v > b.h - 1.001) continue
            values[i] = bilinear(b.px, b.w, u, v) - a.px[p]
            sum += values[i]
            n++
        }
        if (n == 0) return null
        val mean = sum / n
        for (i in values.indices) if (!values[i].isNaN()) values[i] -= mean
        return Residuals(pts, values)
    }

    private class Fit(val mean: Double, val median: Double, val overlap: Double)

    private fun mismatch(a: Level, b: Level, r: Mat3, every: Int = 1): Fit? {
        val res = residuals(a, b, r) ?: return null
        val vals = res.values.filterIndexed { i, x -> i % every == 0 && !x.isNaN() }.map { abs(it) }
        if (vals.isEmpty()) return null
        return Fit(vals.average(), vals.sorted()[vals.size / 2], vals.size.toDouble() * every / res.values.size)
    }

    /**
     * How alike the two pictures are where they overlap, -1..1. Two views of the same floor can
     * differ little in grey level and still not be the same place; matching detail cannot.
     */
    private fun correlation(a: Level, b: Level, r: Mat3): Double {
        val res = residuals(a, b, r) ?: return 0.0
        var sa = 0.0; var sb = 0.0; var saa = 0.0; var sbb = 0.0; var sab = 0.0; var n = 0
        for ((i, p) in res.points.withIndex()) {
            if (res.values[i].isNaN()) continue
            val x = a.px[p].toDouble()
            val y = x + res.values[i] // the mean difference was taken out, which correlation ignores anyway
            sa += x; sb += y; saa += x * x; sbb += y * y; sab += x * y; n++
        }
        if (n < 30) return 0.0
        val cov = sab / n - sa / n * (sb / n)
        val va = saa / n - (sa / n) * (sa / n)
        val vb = sbb / n - (sb / n) * (sb / n)
        return if (va <= 0 || vb <= 0) 0.0 else cov / sqrt(va * vb)
    }

    companion object {
        /** Width the turn between frames is measured at; the two smaller levels halve it again. */
        const val TRACK_WIDTH = 640

        /** Width keyframes are kept at for the wide picture: court lines stay a pixel or two wide. */
        const val KEY_WIDTH = 960

        /** A keyframe each time the view has turned this far. */
        const val KEY_DEG = 4.0

        /** Longest side of the wide picture. */
        const val MOSAIC_SIZE = 1800.0

        /** Longest side of the sharp picture of the court alone. */
        const val FINE_SIZE = 2600.0

        /** Settling the corners on the sharp picture gives up after this and keeps what the wide one found. */
        const val REFINE_LIMIT_NS = 15_000_000_000L

        /** A flat picture stretches without limit towards 90 degrees off its centre; it stops here. */
        const val MAX_HALF_ANGLE_DEG = 68.0

        /** Turn searched round the guess before refining: a fast sweep's step between sampled frames. */
        const val ROUGH_DEG = 8.0

        /** Grey levels past which a difference counts as an outlier. */
        const val HUBER = 10.0

        /** Grey-level step that marks detail worth matching on, at the finer levels. */
        const val MIN_DETAIL = 6f

        /** Two matched frames must share this much of the picture. */
        const val MIN_OVERLAP = 0.3

        /** Median grey difference after matching beyond which the match is not believed. */
        const val MAX_MISMATCH = 14.0

        /** Least correlation of the matched detail for a match to be believed. */
        const val MIN_CORRELATION = 0.7

        private val IDENTITY = Mat3(doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0))

        internal fun rotation(w: Vec3): Mat3 {
            val t = sqrt(w.x * w.x + w.y * w.y + w.z * w.z)
            if (t < 1e-12) return IDENTITY
            val kx = w.x / t; val ky = w.y / t; val kz = w.z / t
            val c = cos(t); val s = sin(t); val v = 1 - c
            return Mat3(doubleArrayOf(
                c + kx * kx * v, kx * ky * v - kz * s, kx * kz * v + ky * s,
                ky * kx * v + kz * s, c + ky * ky * v, ky * kz * v - kx * s,
                kz * kx * v - ky * s, kz * ky * v + kx * s, c + kz * kz * v,
            ))
        }

        internal fun angleDeg(a: Mat3, b: Mat3): Double {
            val m = a * b.transpose()
            val c = ((m[0, 0] + m[1, 1] + m[2, 2] - 1) / 2).coerceIn(-1.0, 1.0)
            return Math.toDegrees(kotlin.math.acos(c))
        }

        /** Pixel of [a] to pixel of [b] for a pure turn [r] from a's view to b's. */
        private fun homography(r: Mat3, fa: Double, wa: Int, ha: Int, fb: Double, wb: Int, hb: Int): DoubleArray {
            val ka = Mat3(doubleArrayOf(1 / fa, 0.0, -wa / 2.0 / fa, 0.0, 1 / fa, -ha / 2.0 / fa, 0.0, 0.0, 1.0))
            val kb = Mat3(doubleArrayOf(fb, 0.0, wb / 2.0, 0.0, fb, hb / 2.0, 0.0, 0.0, 1.0))
            return (kb * r * ka).m
        }

        private fun bilinear(px: FloatArray, w: Int, u: Double, v: Double): Double {
            val x = u.toInt(); val y = v.toInt()
            val fx = u - x; val fy = v - y
            val i = y * w + x
            return (px[i] * (1 - fx) + px[i + 1] * fx) * (1 - fy) + (px[i + w] * (1 - fx) + px[i + w + 1] * fx) * fy
        }

        private fun bilinear(px: ByteArray, w: Int, u: Double, v: Double): Double {
            val x = u.toInt(); val y = v.toInt()
            val fx = u - x; val fy = v - y
            val i = y * w + x
            fun g(k: Int) = (px[k].toInt() and 0xFF).toDouble()
            return (g(i) * (1 - fx) + g(i + 1) * fx) * (1 - fy) + (g(i + w) * (1 - fx) + g(i + w + 1) * fx) * fy
        }

        /** Area average down to [w] x [h]. */
        private fun resize(g: GrayFrame, w: Int, h: Int): FloatArray {
            val out = FloatArray(w * h)
            for (y in 0 until h) {
                val sy0 = y * g.height / h
                val sy1 = max(sy0 + 1, (y + 1) * g.height / h)
                for (x in 0 until w) {
                    val sx0 = x * g.width / w
                    val sx1 = max(sx0 + 1, (x + 1) * g.width / w)
                    var s = 0
                    for (sy in sy0 until sy1) for (sx in sx0 until sx1) s += g.pixels[sy * g.width + sx].toInt() and 0xFF
                    out[y * w + x] = s.toFloat() / ((sy1 - sy0) * (sx1 - sx0))
                }
            }
            return out
        }

        private fun solve3(a: DoubleArray, b: DoubleArray): DoubleArray? {
            val det = a[0] * (a[4] * a[8] - a[5] * a[7]) - a[1] * (a[3] * a[8] - a[5] * a[6]) + a[2] * (a[3] * a[7] - a[4] * a[6])
            if (abs(det) < 1e-18) return null
            fun d(c: Int): Double {
                val m = a.copyOf()
                for (r in 0 until 3) m[r * 3 + c] = b[r]
                return m[0] * (m[4] * m[8] - m[5] * m[7]) - m[1] * (m[3] * m[8] - m[5] * m[6]) + m[2] * (m[3] * m[7] - m[4] * m[6])
            }
            return doubleArrayOf(d(0) / det, d(1) / det, d(2) / det)
        }

        /** How to aim the phone, from the court's corners in the playing view. */
        fun aim(corners: List<Pixel>, width: Int, height: Int, focalPx: Double, uprightDegrees: Int): Aim {
            val turn = ((uprightDegrees % 360) + 360) % 360
            val sideways = turn % 180 != 0
            val uw = if (sideways) height else width
            val uh = if (sideways) width else height
            // Each corner's direction as tangents across and down the upright picture.
            val dirs = corners.map { p ->
                val x = (p.u - width / 2.0) / focalPx
                val y = (p.v - height / 2.0) / focalPx
                when (turn) {
                    90 -> -y to x
                    180 -> -x to -y
                    270 -> y to -x
                    else -> x to y
                }
            }
            val across = dirs.map { Math.toDegrees(atan(it.first)) }
            val down = dirs.map { Math.toDegrees(atan(it.second)) }
            val seeAcross = 2 * Math.toDegrees(atan(uw / 2.0 / focalPx))
            val seeDown = 2 * Math.toDegrees(atan(uh / 2.0 / focalPx))
            val margin = 0.97
            val inView = dirs.all { (x, y) -> abs(x) <= uw / 2.0 / focalPx * margin && abs(y) <= uh / 2.0 / focalPx * margin }
            val spanAcross = across.max() - across.min()
            val spanDown = down.max() - down.min()
            val fits = spanAcross <= seeAcross * 0.94 && spanDown <= seeDown * 0.94
            val turnAcross = (across.max() + across.min()) / 2
            val turnDown = (down.max() + down.min()) / 2
            val text = when {
                inView -> "All four corners are in view. Leave the tripod as it is and start."
                fits -> {
                    val parts = listOfNotNull(
                        "turn the phone ${if (turnAcross > 0) "right" else "left"} about ${abs(turnAcross).roundToInt()}°".takeIf { abs(turnAcross) >= 1 },
                        "tilt it ${if (turnDown > 0) "down" else "up"} about ${abs(turnDown).roundToInt()}°".takeIf { abs(turnDown) >= 1 },
                    )
                    "The whole court fits from here: " + parts.joinToString(" and ").ifEmpty { "centre it a little" } + ", then scan again."
                }
                spanAcross <= seeDown * 0.94 && spanDown <= seeAcross * 0.94 ->
                    "The whole court fits if you stand the phone the other way (${if (uw > uh) "upright" else "sideways"}), then scan again."
                else -> "From here the court spans ${spanAcross.roundToInt()}° across and ${spanDown.roundToInt()}° up and down; " +
                    "the camera sees ${seeAcross.roundToInt()}° by ${seeDown.roundToInt()}°. Move the tripod back, film from a corner of the court, " +
                    "or fit the wide lens. Lines in view are called as usual; landings outside the view can only be predicted."
            }
            return Aim(text, inView, fits)
        }
    }

    /** Aiming advice: [inView] when all four corners are in the picture, [fits] when they could be from here. */
    class Aim(val text: String, val inView: Boolean, val fits: Boolean)
}
