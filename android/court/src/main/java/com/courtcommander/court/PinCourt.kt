package com.courtcommander.court

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A court set by dragging its crossings onto the picture: a real camera (where it stands, how high,
 * where it points) and a real wide lens (width, bend, outer bend, centre), fitted to the pinned
 * crossings and judged by how well every line sits on bright paint.
 *
 * Four pins on the near half cannot tell a wider lens from a stronger bend, and each guess throws the
 * far half somewhere else. So with near pins only the lens is held at a measured value, and
 * [matchFar] then walks every lens that keeps the pins in place until the far half lies on its paint.
 *
 * Works on a picture about 960 px wide; the lens figures are shares of its width, so they hold at
 * any size the same frame is shown at.
 */
object PinCourt {
    const val W = 6.1
    const val L = 13.4
    private val XS = doubleArrayOf(0.0, 0.46, 3.05, 5.64, 6.1)
    private val YS = doubleArrayOf(0.0, 0.76, 4.72, 8.68, 12.64, 13.4)
    private const val D = PI / 180

    /** Every painted line, as x0, y0, x1, y1 in court metres. */
    val SEGS: List<DoubleArray> = buildList {
        for (x in doubleArrayOf(0.0, 0.46, 5.64, 6.1)) add(doubleArrayOf(x, 0.0, x, L))
        for (y in YS) add(doubleArrayOf(0.0, y, W, y))
        add(doubleArrayOf(3.05, 0.0, 3.05, 4.72))
        add(doubleArrayOf(3.05, 8.68, 3.05, L))
    }

    /** Every place two painted lines meet; each one is a handle that can be dragged and pinned. */
    val CROSSINGS: List<Pair<Double, Double>> = buildList { for (y in YS) for (x in XS) add(x to y) }

    /** A handle in the middle of a line: across the court between crossings, and on the centre line. */
    data class Mid(val seg: Int, val t: Double)

    /** Where a 0.5x lens bows a line, its middle is what shows the bend. */
    val MIDS: List<Mid> = buildList {
        SEGS.forEachIndexed { seg, s ->
            val across = s[1] == s[3]
            val centre = s[0] == 3.05 && s[2] == 3.05
            if (!across && !centre) return@forEachIndexed
            val cuts = when {
                across -> XS.map { it / W }
                s[3] <= 4.72 -> listOf(0.0, 0.76 / 4.72, 1.0)
                else -> listOf(0.0, (12.64 - 8.68) / (L - 8.68), 1.0)
            }
            for (k in 0 until cuts.size - 1) add(Mid(seg, (cuts[k] + cuts[k + 1]) / 2))
        }
    }

    /** A measured lens: focal length as a share of the picture width, its bend, and its centre offset as shares of the width. */
    data class Lens(val f: Double, val k1: Double, val k2: Double, val ox: Double = 0.0, val oy: Double = 0.0)

    /** The Razr's 0.5x lens, measured on court. */
    val RAZR_HALF = Lens(0.57, -0.28, 0.04)

    class Picture(val w: Int, val h: Int, private val luma: ByteArray) {
        val cx = w / 2.0
        val cy = h / 2.0
        val r = hypot(w.toDouble(), h.toDouble()) / 2

        fun at(x: Double, y: Double): Int {
            val xi = x.toInt()
            val yi = y.toInt()
            if (x < 0 || y < 0 || xi >= w || yi >= h) return -1
            return luma[yi * w + xi].toInt() and 0xFF
        }

        /** Where the lens shows a straight-picture point, or null where the bend folds back on itself. */
        fun distort(u: Double, v: Double, k1: Double, ox: Double, oy: Double, k2: Double): Pixel? {
            val ccx = cx + ox
            val ccy = cy + oy
            val nx = (u - ccx) / r
            val ny = (v - ccy) / r
            val r2 = nx * nx + ny * ny
            // Where the bent radius stops growing, the bend folds back: no real lens shows those points.
            if (1 + 3 * k1 * r2 + 5 * k2 * r2 * r2 <= 0.05) return null
            if (k1 < 0 && k2 <= 0 && r2 > 1 / (-3 * k1)) return null
            val s = 1 + k1 * r2 + k2 * r2 * r2
            return Pixel(ccx + nx * s * r, ccy + ny * s * r)
        }

        fun undistort(x: Double, y: Double, k1: Double, ox: Double, oy: Double, k2: Double): Pixel {
            val ccx = cx + ox
            val ccy = cy + oy
            val dx = (x - ccx) / r
            val dy = (y - ccy) / r
            var nx = dx
            var ny = dy
            repeat(30) {
                val r2 = nx * nx + ny * ny
                val s = 1 + k1 * r2 + k2 * r2 * r2
                nx = dx / s
                ny = dy / s
            }
            return Pixel(ccx + nx * r, ccy + ny * r)
        }

        /** Half the size each way, for fitting a full-size frame at the size the lens figures were measured on. */
        fun halved(): Picture {
            val hw = w / 2
            val hh = h / 2
            val out = ByteArray(hw * hh)
            for (y in 0 until hh) for (x in 0 until hw) {
                val i = 2 * y * w + 2 * x
                val s = (luma[i].toInt() and 0xFF) + (luma[i + 1].toInt() and 0xFF) + (luma[i + w].toInt() and 0xFF) + (luma[i + w + 1].toInt() and 0xFF)
                out[y * hw + x] = (s / 4).toByte()
            }
            return Picture(hw, hh, out)
        }

        companion object {
            fun of(frame: GrayFrame) = Picture(frame.width, frame.height, frame.pixels)
        }
    }

    /**
     * A camera: x, y, z in court metres (z up, y from the near baseline to the far one), yaw (0 looks down
     * the court), pitch (down is positive), roll, f in pixels, k1 and k2 the lens bend, ox and oy the lens
     * centre's offset in pixels.
     */
    class Cam(val v: DoubleArray) {
        val x get() = v[X]
        val y get() = v[Y]
        val z get() = v[Z]
        val yaw get() = v[YAW]
        val pitch get() = v[PITCH]
        val roll get() = v[ROLL]
        val f get() = v[F]
        val k1 get() = v[K1]
        val ox get() = v[OX]
        val oy get() = v[OY]
        val k2 get() = v[K2]

        private val fwd: DoubleArray
        private val right: DoubleArray
        private val down: DoubleArray
        private val cr = cos(roll)
        private val sr = sin(roll)

        init {
            val cy = cos(yaw)
            val sy = sin(yaw)
            val cp = cos(pitch)
            val sp = sin(pitch)
            fwd = doubleArrayOf(sy * cp, cy * cp, -sp)
            right = doubleArrayOf(cy, -sy, 0.0)
            down = doubleArrayOf(
                fwd[1] * right[2] - fwd[2] * right[1],
                fwd[2] * right[0] - fwd[0] * right[2],
                fwd[0] * right[1] - fwd[1] * right[0],
            )
        }

        fun with(k: Int, value: Double) = Cam(v.copyOf().also { it[k] = value })
        fun nudged(k: Int, by: Double) = with(k, v[k] + by)

        internal fun straight(img: Picture, X: Double, Y: Double, Z: Double): Pixel? {
            val d0 = X - x
            val d1 = Y - y
            val d2 = Z - z
            val zc = d0 * fwd[0] + d1 * fwd[1] + d2 * fwd[2]
            if (zc < 0.05) return null
            val xc = d0 * right[0] + d1 * right[1]
            val yc = d0 * down[0] + d1 * down[1] + d2 * down[2]
            val xr = xc * cr - yc * sr
            val yr = xc * sr + yc * cr
            return Pixel(img.cx + ox + f * xr / zc, img.cy + oy + f * yr / zc)
        }

        /** Scaled for the same frame shown [by] times larger. */
        fun scaled(by: Double) = Cam(v.copyOf().also { it[F] *= by; it[OX] *= by; it[OY] *= by })

        companion object {
            const val X = 0
            const val Y = 1
            const val Z = 2
            const val YAW = 3
            const val PITCH = 4
            const val ROLL = 5
            const val F = 6
            const val K1 = 7
            const val OX = 8
            const val OY = 9
            const val K2 = 10

            fun of(x: Double, y: Double, z: Double, yaw: Double, pitch: Double, roll: Double, f: Double, k1: Double, ox: Double = 0.0, oy: Double = 0.0, k2: Double = 0.0) =
                Cam(doubleArrayOf(x, y, z, yaw, pitch, roll, f, k1, ox, oy, k2))
        }
    }

    private val KEYS = intArrayOf(Cam.X, Cam.Y, Cam.Z, Cam.YAW, Cam.PITCH, Cam.ROLL, Cam.F, Cam.K1)
    // The lens centre is only worth moving once everything else has settled; early on it chases noise.
    private val KEYS_FINE = KEYS + intArrayOf(Cam.OX, Cam.OY, Cam.K2)
    private val POSE_KEYS = intArrayOf(Cam.X, Cam.Y, Cam.Z, Cam.YAW, Cam.PITCH, Cam.ROLL)
    private val LENS_KEYS = intArrayOf(Cam.F, Cam.K1, Cam.K2, Cam.OX, Cam.OY)

    private fun steps(img: Picture, scale: Double) = DoubleArray(11).also {
        it[Cam.X] = 0.25 * scale; it[Cam.Y] = 0.25 * scale; it[Cam.Z] = 0.1 * scale
        it[Cam.YAW] = 1.2 * D * scale; it[Cam.PITCH] = 1.2 * D * scale; it[Cam.ROLL] = 0.8 * D * scale
        it[Cam.F] = img.w * 0.03 * scale; it[Cam.K1] = 0.02 * scale
        it[Cam.OX] = img.w * 0.01 * scale; it[Cam.OY] = img.w * 0.01 * scale; it[Cam.K2] = 0.02 * scale
    }

    fun project(img: Picture, p: Cam, X: Double, Y: Double, Z: Double = 0.0): Pixel? {
        val u = p.straight(img, X, Y, Z) ?: return null
        if (abs(u.u - img.cx) > img.w * 3 || abs(u.v - img.cy) > img.h * 3) return null
        return img.distort(u.u, u.v, p.k1, p.ox, p.oy, p.k2)
    }

    fun plausible(img: Picture, p: Cam): Boolean {
        // A tripod on the court would be in the players' way: the phone stands off it, or at its very edge.
        if (p.x > 0.4 && p.x < W - 0.4 && p.y > 0.4 && p.y < L - 0.4) return false
        return p.z > 0.3 && p.z < 4 && p.f > img.w * 0.12 && p.f < img.w * 2.5 && p.k1 <= 0.05 && p.k1 >= -0.6 &&
            abs(p.k2) < 0.4 && abs(p.ox) < img.w * 0.08 && abs(p.oy) < img.h * 0.08 &&
            abs(p.roll) < 25 * D && p.pitch > -10 * D && p.pitch < 80 * D
    }

    /** A camera behind the near baseline looking down the court, to start dragging from. */
    fun startPose(img: Picture): Cam {
        val z = 1.3
        return Cam.of(3.05, -2.0, z, 0.0, atan2(z, 8.7), 0.0, img.w * RAZR_HALF.f, RAZR_HALF.k1, k2 = RAZR_HALF.k2)
    }

    fun crossings(img: Picture, p: Cam): List<Pixel?> = CROSSINGS.map { (X, Y) -> project(img, p, X, Y) }
    fun mids(img: Picture, p: Cam): List<Pixel?> = MIDS.map { m -> midPoint(m).let { (X, Y) -> project(img, p, X, Y) } }
    fun midPoint(m: Mid): Pair<Double, Double> = SEGS[m.seg].let { s -> s[0] + (s[2] - s[0]) * m.t to s[1] + (s[3] - s[1]) * m.t }

    /** Each line as a run of picture points; null breaks a line where it leaves what the lens can show. */
    fun polylines(img: Picture, p: Cam): List<List<Pixel?>> = SEGS.map { s ->
        buildList {
            for (i in 0..64) {
                val t = i / 64.0
                val q = project(img, p, s[0] + (s[2] - s[0]) * t, s[1] + (s[3] - s[1]) * t)
                if (q != null) add(q) else if (isNotEmpty() && last() != null) add(null)
            }
        }
    }

    /** Net post feet and tops, 1.55 m tall, for a check by eye. */
    fun posts(img: Picture, p: Cam): List<Pair<Pixel?, Pixel?>> =
        listOf(-0.05, W + 0.05).map { X -> project(img, p, X, L / 2, 0.0) to project(img, p, X, L / 2, 1.55) }

    // ---- How well the lines sit on the paint ----

    /** Points along every line, about [stepPx] apart on the picture: X, Y and the line's direction. */
    private fun samples(img: Picture, p: Cam, stepPx: Double): List<DoubleArray> {
        val out = ArrayList<DoubleArray>(1500)
        for (s in SEGS) {
            val a = project(img, p, s[0], s[1])
            val b = project(img, p, s[2], s[3])
            val m = project(img, p, (s[0] + s[2]) / 2, (s[1] + s[3]) / 2)
            val len = if (a != null && b != null && m != null) hypot(m.u - a.u, m.v - a.v) + hypot(b.u - m.u, b.v - m.v) else 2000.0
            val n = max(16, min(240, ceil(len / stepPx).toInt()))
            for (i in 0..n) {
                val t = i.toDouble() / n
                out += doubleArrayOf(s[0] + (s[2] - s[0]) * t, s[1] + (s[3] - s[1]) * t, s[2] - s[0], s[3] - s[1])
            }
        }
        return out
    }

    data class Score(val n: Int, val hits: Int, val net: Double) {
        val share get() = if (n > 0) hits.toDouble() / n else 0.0
    }

    /**
     * A ridge is a point brighter than both points [gap] px either side across the line; [give] px of
     * slack covers a line drawn a little off. A line on paint earns and a line on bare floor costs, so a
     * few lines that fit cannot beat the whole court.
     */
    private fun score(img: Picture, p: Cam, pts: List<DoubleArray>, give: Int = 2, dx: Double = 0.0, dy: Double = 0.0): Score {
        val gap = 5.0 * img.h / 540
        val need = 12
        var n = 0
        var hits = 0
        var net = 0.0
        for (s in pts) {
            val q0 = project(img, p, s[0], s[1]) ?: continue
            val x = q0.u + dx
            val y = q0.v + dy
            if (x < gap + give + 2 || y < gap + give + 2 || x > img.w - gap - give - 3 || y > img.h - gap - give - 3) continue
            val q = project(img, p, s[0] + s[2] * 0.002, s[1] + s[3] * 0.002) ?: continue
            var tx = q.u - q0.u
            var ty = q.v - q0.v
            val tl = hypot(tx, ty).takeIf { it > 0 } ?: 1.0
            tx /= tl; ty /= tl
            val nx = -ty
            val ny = tx
            // The lens hood and black edges carry no paint either way.
            if (img.at(x, y) < 30 && img.at(x + nx * 8, y + ny * 8) < 30 && img.at(x - nx * 8, y - ny * 8) < 30) continue
            n++
            var best = -255
            for (g in -give..give) {
                val sx = x + nx * g
                val sy = y + ny * g
                val r = img.at(sx, sy) - max(img.at(sx + nx * gap, sy + ny * gap), img.at(sx - nx * gap, sy - ny * gap))
                if (r > best) best = r
            }
            if (best > need) hits++
            net += min(40, max(0, best)) / 40.0 - 0.3
        }
        return Score(n, hits, net)
    }

    /** Share of the lines on paint, against the same lines slid off it, as the user is shown. */
    data class Verdict(val share: Double, val off: Double)

    fun judge(img: Picture, p: Cam): Verdict {
        val pts = samples(img, p, 5.0)
        val s = score(img, p, pts)
        val sh = 14.0 * img.h / 540
        val off = listOf(sh to 0.0, -sh to 0.0, 0.0 to sh, 0.0 to -sh).sumOf { (dx, dy) -> score(img, p, pts, dx = dx, dy = dy).share } / 4
        return Verdict(s.share, off)
    }

    // ---- Fitting ----

    /**
     * A pin: a crossing ([crossing] index), the middle of a line ([mid] index), or a point anywhere on
     * a line that a finger traced along ([traced]), held at a picture point. A point on a line holds
     * the line there but may slide along it.
     */
    data class Pin(val at: Pixel, val crossing: Int = -1, val mid: Int = -1, val traced: Mid? = null) {
        val onLine get() = mid >= 0 || traced != null
        /** The line and roughly where along it, for a pin on a line. */
        fun along(): Mid = traced ?: MIDS[mid]
    }

    /** The lines Trace the lines asks for, in order, nearest first: what each one is called on screen. */
    val TRACE: List<Pair<Int, String>> = listOf(
        5 to "the long service line nearest you",
        0 to "the left outer sideline, from you to the net",
        3 to "the right outer sideline, from you to the net",
        6 to "the short service line on your side",
    )

    /**
     * A finger's stroke along line [seg] as points held on that line, [n] of them spread along the
     * stroke. Where along the line each one lies is only a guess, from its place in the stroke: lines
     * across the court run left to right in the picture, sidelines from the near end up to the net.
     * The fit lets each point slide a quarter of the line either way.
     */
    fun tracedPins(seg: Int, stroke: List<Pixel>, n: Int = 10): List<Pin> {
        if (stroke.size < 2) return emptyList()
        val s = SEGS[seg]
        val across = s[1] == s[3]
        val ordered = if (across) stroke.sortedBy { it.u } else stroke.sortedByDescending { it.v }
        return (0 until n).map { k ->
            val share = k / (n - 1.0)
            val p = ordered[Math.round(share * (ordered.size - 1)).toInt()]
            Pin(p, traced = Mid(seg, if (across) 0.05 + 0.9 * share else 0.02 + 0.43 * share))
        }
    }

    /**
     * The court from traced lines, far half matched to its paint. Whole lines carry the lens's bend
     * in their curve, so the lens is fitted to them as well as held at the measured one, and the
     * court that then sits better on the paint is kept.
     */
    fun fromTrace(img: Picture, pins: List<Pin>): Cam =
        listOf(RAZR_HALF, null).map { lens ->
            matchFar(img, fromPins(img, startPose(img), pins, thorough = true, lens = lens).first, pins)
        }.maxBy { judge(img, it).share }

    /**
     * Whether [seg] runs the length of the court, a sideline. In the picture its two halves are set
     * apart: the near half can sit on its paint while the far half, fixed by the lens, does not, so
     * each half is held and dragged on its own.
     */
    fun isLong(seg: Int) = SEGS[seg][1] == 0.0 && SEGS[seg][3] == L
    private fun holds(p: Pin, seg: Int, far: Boolean) = p.onLine && p.along().let { it.seg == seg && (!isLong(seg) || (it.t >= 0.5) == far) }

    /**
     * The pins that hold line [seg] where the court now has it, for dragging the whole line: the
     * points already on it (a traced line's), or else nine points along it where [cam] draws it in
     * the picture. Moved together, they shift the line without turning it. On a sideline, [far]
     * picks the half past the net.
     */
    fun holdLine(img: Picture, cam: Cam, pins: List<Pin>, seg: Int, far: Boolean = false): List<Pin> {
        val own = pins.filter { holds(it, seg, far) }
        if (own.isNotEmpty()) return own
        val s = SEGS[seg]
        return (1..9).mapNotNull { k ->
            val t = if (!isLong(seg)) k / 10.0 else if (far) 0.52 + 0.05 * k else 0.03 + 0.05 * k
            project(img, cam, s[0] + (s[2] - s[0]) * t, s[1] + (s[3] - s[1]) * t)
                ?.takeIf { it.u in 0.0..img.w.toDouble() && it.v in 0.0..img.h.toDouble() }
                ?.let { Pin(it, traced = Mid(seg, t)) }
        }
    }

    /**
     * [pins] with line [seg] (on a sideline, its [far] or near half) moved [du], [dv] pixels: its held
     * points shift together and every other pin stays where it is.
     */
    fun moveLine(img: Picture, cam: Cam, pins: List<Pin>, seg: Int, du: Double, dv: Double, far: Boolean = false): List<Pin> {
        val held = holdLine(img, cam, pins, seg, far)
        // A corner pinned on the moved part would hold it back: the line, once dragged, says where that corner is.
        val others = pins.filter { p ->
            held.none { it === p } && !(p.crossing >= 0 && CROSSINGS[p.crossing].let { c -> onSeg(seg, c) && (!isLong(seg) || (c.second > L / 2) == far) })
        }
        return others + held.map { it.copy(at = Pixel(it.at.u + du, it.at.v + dv)) }
    }

    /** Whether court point [c] lies on line [seg]. */
    fun onSeg(seg: Int, c: Pair<Double, Double>): Boolean {
        val s = SEGS[seg]
        val dx = s[2] - s[0]
        val dy = s[3] - s[1]
        val cross = (c.first - s[0]) * dy - (c.second - s[1]) * dx
        val t = ((c.first - s[0]) * dx + (c.second - s[1]) * dy) / (dx * dx + dy * dy)
        return abs(cross) < 1e-6 && t in -1e-6..1 + 1e-6
    }

    /** Whether the pins reach past the net: only then do they say anything about the lens. */
    fun reachesFar(pins: List<Pin>) = pins.any { pin ->
        val y = if (pin.onLine) midPoint(pin.along()).second else CROSSINGS[pin.crossing].second
        y > L / 2
    }

    private class LineHold(val seg: Int, val t: Double, val at: Pixel, val w: Double)

    /** Moves the camera, over [keys], until the court points land where they are held. */
    private fun fitPoints(
        img: Picture, p: Cam, court: List<Pair<Double, Double>>, taps: List<Pixel>, keys: IntArray,
        weights: DoubleArray? = null, lines: List<LineHold> = emptyList(), heights: DoubleArray? = null,
    ): Pair<Cam, Double> {
        fun err(q: Cam): Double {
            if (!plausible(img, q)) return 1e12
            var e = 0.0
            // A point held on a line may slide along it: only the distance across counts.
            for (ln in lines) {
                val s = SEGS[ln.seg]
                var d = Double.MAX_VALUE
                var t = max(0.0, ln.t - 0.25)
                while (t <= min(1.0, ln.t + 0.25)) {
                    project(img, q, s[0] + (s[2] - s[0]) * t, s[1] + (s[3] - s[1]) * t)?.let { r ->
                        d = min(d, (r.u - ln.at.u) * (r.u - ln.at.u) + (r.v - ln.at.v) * (r.v - ln.at.v))
                    }
                    t += 0.0125
                }
                if (d == Double.MAX_VALUE) return 1e12
                e += d * ln.w
            }
            for (i in court.indices) {
                val r = project(img, q, court[i].first, court[i].second, heights?.get(i) ?: 0.0) ?: return 1e12
                e += ((r.u - taps[i].u) * (r.u - taps[i].u) + (r.v - taps[i].v) * (r.v - taps[i].v)) * (weights?.get(i) ?: 1.0)
            }
            return e
        }
        var best = p
        var bestE = err(best)
        for (sc in doubleArrayOf(1.0, 0.5, 0.25, 0.1, 0.05, 0.02)) {
            val st = steps(img, sc)
            for (round in 0 until 30) {
                var moved = false
                for (k in keys) for (sg in intArrayOf(1, -1)) {
                    val c = best.nudged(k, sg * st[k])
                    val e = err(c)
                    if (e < bestE) { best = c; bestE = e; moved = true }
                }
                if (!moved) break
            }
        }
        return best to sqrt(bestE / max(1, court.size + lines.size))
    }

    /**
     * The camera that puts every pin where the user left it. The one being dragged weighs most, so it
     * stays under the finger. With pins on the near half only, the lens is taken from [lens] and only
     * the camera moves: the far half then follows from the near corners as the real court does. Once a
     * pin reaches past the net, the lens is fitted too.
     */
    fun fromPins(img: Picture, start: Cam, pins: List<Pin>, dragged: Int = -1, thorough: Boolean = false, lens: Lens? = RAZR_HALF): Pair<Cam, Double> {
        var p = start
        var keys: IntArray? = null
        if (lens != null && !reachesFar(pins)) {
            p = Cam(p.v.copyOf().also {
                it[Cam.F] = lens.f * img.w; it[Cam.K1] = lens.k1; it[Cam.K2] = lens.k2; it[Cam.OX] = lens.ox * img.w; it[Cam.OY] = lens.oy * img.w
            })
            keys = POSE_KEYS
        }
        val points = pins.withIndex().filter { !it.value.onLine }
        val lines = pins.withIndex().filter { it.value.onLine }.map { (i, q) ->
            val m = q.along()
            LineHold(m.seg, m.t, q.at, if (i == dragged) 25.0 else 1.0)
        }
        val court = points.map { CROSSINGS[it.value.crossing] }
        val pix = points.map { it.value.at }
        val weights = DoubleArray(points.size) { if (points[it].index == dragged) 25.0 else 1.0 }
        val useKeys = keys ?: if (pins.size >= 6) KEYS_FINE else KEYS
        var best = fitPoints(img, p, court, pix, useKeys, weights, lines)
        if (!thorough) return best
        // Dragging one pin can walk the camera into a dead end; on letting go, fresh starts are tried too.
        val bends = if (keys != null) listOf(p.k1) else listOf(-0.1, -0.2, -0.3)
        for (y in doubleArrayOf(-1.0, -3.0)) for (z in doubleArrayOf(1.3, 2.0)) for (k1 in bends) {
            val st = Cam.of(W / 2, y, z, 0.0, atan2(z, 6.7 - y), 0.0, if (keys != null) p.f else img.w * 0.45, k1, p.ox, p.oy, p.k2)
            val f = fitPoints(img, st, court, pix, useKeys, weights, lines)
            if (f.second < best.second) best = f
        }
        return best
    }

    /** Nudges the camera while the court's lines sit better on the paint; [keys] null moves everything. */
    fun snap(img: Picture, p: Cam, keys: IntArray? = null): Cam {
        var best = p
        var pts = samples(img, best, 7.0)
        for (sc in doubleArrayOf(0.5, 0.25, 0.12)) {
            val st = steps(img, sc)
            // Far off, a narrow search across each line finds nothing to climb towards: it starts wide.
            val give = max(2, (4 * sc).roundToInt())
            fun value(q: Cam): Double {
                if (!plausible(img, q)) return -1e9
                val s = score(img, q, pts, give)
                return if (s.n < 60) -1e9 else s.net
            }
            var bestV = value(best)
            for (round in 0 until 5) {
                var moved = false
                for (k in keys ?: if (sc <= 0.5) KEYS_FINE else KEYS) for (sg in intArrayOf(1, -1)) {
                    val c = best.nudged(k, sg * st[k])
                    val v = value(c)
                    if (v > bestV + 1e-6) { best = c; bestV = v; moved = true }
                }
                if (!moved) break
                pts = samples(img, best, 7.0)
                bestV = value(best)
            }
        }
        return best
    }

    /** Snap that leaves the measured lens alone while every pin is on the near half. */
    fun snapKeepingLens(img: Picture, p: Cam, pins: List<Pin>, lensHeld: Boolean): Cam =
        snap(img, p, if (lensHeld && !reachesFar(pins)) POSE_KEYS else null)

    /**
     * The user's pins are right and the rest of the court is off. The pins stay where they are, within a
     * few pixels, while the camera and the whole lens move to lay every unpinned line on its paint, the
     * far half above all. Pins on one half cannot tell lens width from bend; the paint can.
     */
    fun matchFar(img: Picture, p: Cam, pins: List<Pin>): Cam {
        val points = pins.filter { !it.onLine }
        val lines = pins.filter { it.onLine }.map { q -> q.along().let { LineHold(it.seg, it.t, q.at, 1.0) } }
        val court = points.map { CROSSINGS[it.crossing] }
        val at = points.map { it.at }
        fun pinErr(q: Cam): Double {
            var m = 0.0
            for (i in court.indices) {
                val r = project(img, q, court[i].first, court[i].second) ?: return Double.MAX_VALUE
                m = max(m, hypot(r.u - at[i].u, r.v - at[i].v))
            }
            for (ln in lines) {
                val s = SEGS[ln.seg]
                var d = Double.MAX_VALUE
                var t = max(0.0, ln.t - 0.25)
                while (t <= min(1.0, ln.t + 0.25)) {
                    project(img, q, s[0] + (s[2] - s[0]) * t, s[1] + (s[3] - s[1]) * t)?.let { r -> d = min(d, hypot(r.u - ln.at.u, r.v - ln.at.v)) }
                    t += 0.0125
                }
                m = max(m, d)
            }
            return m
        }
        fun hold(q: Cam) = fitPoints(img, q, court, at, POSE_KEYS, null, lines).first
        class Pts(val all: List<DoubleArray>, val far: List<DoubleArray>)
        fun sampleOf(q: Cam): Pts = samples(img, q, 7.0).let { all -> Pts(all, all.filter { it[1] > L / 2 + 0.01 }) }

        var best = hold(p)
        if (pinErr(best) > pinErr(p)) best = p
        // Pins put by hand rarely agree to the pixel; the worst one sets how far any pin may stray.
        val slack = max(3.0 * img.w / 960, pinErr(best) + 1.5 * img.w / 960)
        // The far half counts double: it is the part the pins leave loose.
        fun value(q: Cam, pts: Pts, give: Int): Double {
            if (!plausible(img, q) || pinErr(q) > slack) return -1e9
            val far = score(img, q, pts.far, give)
            return if (far.n < 30) -1e9 else far.net + score(img, q, pts.all, give).net
        }

        // Wide first: every lens width and bend that can still hold the pins, judged with generous slack
        // across each line, since far lines can start well off their paint.
        var pts = sampleOf(best)
        var top = best
        var topV = value(best, pts, 4)
        var fs = 0.46
        while (fs <= 0.76) {
            var k1 = -0.42
            while (k1 <= 0.02) {
                val c = hold(best.with(Cam.F, fs * img.w).with(Cam.K1, k1))
                val v = value(c, sampleOf(c), 4)
                if (v > topV) { top = c; topV = v }
                k1 += 0.03
            }
            fs += 0.015
        }
        best = top
        pts = sampleOf(best)
        for (sc in doubleArrayOf(1.0, 0.5, 0.25, 0.12)) {
            val st = steps(img, sc)
            val give = max(2, (4 * sc).roundToInt())
            var bestV = value(best, pts, give)
            for (round in 0 until 6) {
                var moved = false
                for (k in LENS_KEYS) for (sg in intArrayOf(1, -1)) {
                    // A lens change alone drags the pins; the camera is refitted to hold them, so the search
                    // walks only through cameras that keep every pin in place.
                    val c = hold(best.nudged(k, sg * st[k]))
                    val v = value(c, pts, give)
                    if (v > bestV + 1e-6) { best = c; bestV = v; moved = true }
                }
                if (!moved) break
                pts = sampleOf(best)
                bestV = value(best, pts, give)
            }
        }
        return best
    }

    /**
     * The court found with no help from the user: cameras behind the near baseline, at many places,
     * heights and aims, each slid towards the stripes in the picture; the few whose courts then land
     * on the most paint are settled onto it, and the one whose lines sit there best is kept. Null
     * when nothing fits.
     *
     * The lens is held at [lens] while the camera is searched for: a free lens can bend a court onto
     * almost any set of lines, the court next door included.
     */
    fun findCourt(img: Picture, lens: Lens = RAZR_HALF): Cam? {
        val stripes = stripes(img)
        // Sliding towards the nearest stripes is cheap and reaches far, but clutter fools it; how much
        // paint each slid court then lands on picks the few worth settling with care.
        val few = courtStarts(img, lens, stripes).map { slide(img, stripes, it) }
            .map { it to onPaint(img, it, 9.0, 3) }.filter { it.second > -1e8 }
            .sortedByDescending { it.second }.take(12)
        if (few.isEmpty()) return null
        // A court slid one line over can sit on paint as well as the true one; held against the same
        // court slid off, only the true one stands out. One that barely does is no court at all.
        return few.map { settle(img, it.first) }.map { it to judge(img, it).let { v -> v.share - v.off } }
            .maxBy { it.second }.takeIf { it.second > 0.15 }?.first
    }

    /** A net post as the picture shows it: its column and the rows of its top and its foot. */
    data class Post(val x: Double, val top: Double, val foot: Double)

    /**
     * The net posts in the picture: bright poles standing upright, as tall as a post seen from behind
     * the court, in pairs at the same height joined at their tops by the white net tape. Pairs come
     * nearest-to-the-middle first: a hall's other courts have posts too.
     */
    fun posts(img: Picture): List<Pair<Post, Post>> {
        val w = img.w
        val h = img.h
        val gap = max(3.0, 4.0 * w / 960)
        // Brighter than the picture beside it on both sides: a pole, not the edge of a bright wall.
        fun pole(x: Double, y: Double) = img.at(x, y) - max(img.at(x - gap, y), img.at(x + gap, y)) > POLE_CONTRAST
        fun tape(x: Double, y: Double) = (-3..3).any { d -> val yy = y + d; img.at(x, yy) - max(img.at(x, yy - gap), img.at(x, yy + gap)) > POLE_CONTRAST }
        val y0 = (0.2 * h).toInt()
        val y1 = (0.9 * h).toInt()
        val minRun = POST_MIN_SHARE * h
        val found = ArrayList<Post>()
        for (xi in (gap.toInt() + 1) until (w - gap.toInt() - 1)) {
            val x = xi.toDouble()
            var runStart = -1
            var lastHit = -10
            var best: Post? = null
            for (y in y0..y1) {
                // A pole can lean a pixel either way through a wide lens.
                val hit = pole(x, y.toDouble()) || pole(x - 1, y.toDouble()) || pole(x + 1, y.toDouble())
                if (hit) {
                    if (y - lastHit > 3) runStart = y
                    lastHit = y
                    if (y - runStart >= minRun && (best == null || y - runStart > best.foot - best.top)) best = Post(x, runStart.toDouble(), y.toDouble())
                }
            }
            best?.let { found += it }
        }
        // One per pole: the tallest of neighbouring columns.
        val poles = ArrayList<Post>()
        for (p in found.sortedByDescending { it.foot - it.top }) if (poles.none { abs(it.x - p.x) < 8.0 * w / 960 }) poles += p
        val pairs = ArrayList<Pair<Post, Post>>()
        for (a in poles) for (b in poles) {
            if (b.x - a.x !in 0.15 * w..0.85 * w) continue
            val ha = a.foot - a.top
            val hb = b.foot - b.top
            if (abs(a.top - b.top) > 0.05 * h || abs(a.foot - b.foot) > 0.06 * h || max(ha, hb) > 1.5 * min(ha, hb)) continue
            // The tape runs between their tops: most of the way along it a bright band lies across.
            val n = ((b.x - a.x) / 4).toInt().coerceAtLeast(8)
            val onTape = (1 until n).count { i -> val t = i.toDouble() / n; tape(a.x + (b.x - a.x) * t, a.top + (b.top - a.top) * t) }
            if (onTape < TAPE_SHARE * (n - 1)) continue
            pairs += a to b
        }
        return pairs.sortedBy { (a, b) -> abs((a.x + b.x) / 2 - img.cx) }.take(MAX_POST_PAIRS)
    }

    /**
     * The court from the net posts found in the picture, the pair whose court sits best on the paint
     * and is framed as a filming phone frames it; null when no pair gives one. For courts whose far
     * half is too dark for the lines alone to place (2 Dec: the line search took the net tape and the
     * wall's rails for court lines), while both posts stand out.
     */
    fun courtFromPosts(img: Picture): Cam? = posts(img).flatMap { (a, b) ->
        val c = runCatching { fromPosts(img, listOf(Pixel(a.x, a.top), Pixel(a.x, a.foot), Pixel(b.x, b.top), Pixel(b.x, b.foot))) }.getOrNull()
            ?: return@flatMap emptyList()
        // Four points on two poles hardly tell how much the lens bends, and the snap stays near the bend
        // it starts from: on 2 Dec it kept an almost straight lens and laid the near left corner 32 px
        // off. So the paint is also let pull it from stronger bends, and the best-judged is kept.
        listOf(c) + POST_BENDS.map { k1 -> snap(img, Cam(c.v.copyOf().also { it[Cam.K1] = k1 }), null) }
    }.filter { plausible(img, it) && framed(img, it) }.maxByOrNull { judge(img, it).let { v -> v.share - v.off } }

    private val POST_BENDS = doubleArrayOf(-0.1, -0.2, -0.3)

    // A pole stands out from beside it by this much grey; the tape from above and below it the same.
    private const val POLE_CONTRAST = 20.0
    // A post seen from behind the court is at least this share of the picture's height.
    private const val POST_MIN_SHARE = 0.07
    // Of the points between two post tops, this share must lie on a bright band: the tape.
    private const val TAPE_SHARE = 0.5
    private const val MAX_POST_PAIRS = 6

    /**
     * For every pixel, how far it is to the nearest bright thin stripe, no further than a cap: [flat]
     * for stripes that run across the picture, [steep] for those that run up it. A court that is off
     * by some pixels then still learns which way its paint is, where the ridge test alone sees nothing.
     */
    internal class Stripes(val w: Int, val h: Int, val cap: Float, private val flat: FloatArray, private val steep: FloatArray) {
        fun at(x: Double, y: Double, runsAcross: Boolean): Float? {
            val xi = x.toInt()
            val yi = y.toInt()
            if (x < 0 || y < 0 || xi >= w || yi >= h) return null
            return (if (runsAcross) flat else steep)[yi * w + xi]
        }
    }

    internal fun stripes(img: Picture): Stripes {
        val w = img.w
        val h = img.h
        val cap = 24f * h / 540
        val gap = 5.0 * h / 540
        val flat = BooleanArray(w * h)
        val steep = BooleanArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val xd = x.toDouble()
            val yd = y.toDouble()
            val c = img.at(xd, yd)
            steep[y * w + x] = c - max(img.at(xd - gap, yd), img.at(xd + gap, yd)) > 25
            flat[y * w + x] = c - max(img.at(xd, yd - gap), img.at(xd, yd + gap)) > 25
        }
        // Painted lines are thin and far apart; a wall's ribs or a mural is stripes packed close together.
        val sum = IntArray((w + 1) * (h + 1))
        for (y in 0 until h) {
            var row = 0
            for (x in 0 until w) {
                if (flat[y * w + x] || steep[y * w + x]) row++
                sum[(y + 1) * (w + 1) + x + 1] = sum[y * (w + 1) + x + 1] + row
            }
        }
        val r = (15 * h / 540).coerceAtLeast(4)
        fun busy(x: Int, y: Int): Boolean {
            val x0 = max(0, x - r); val x1 = min(w, x + r + 1); val y0 = max(0, y - r); val y1 = min(h, y + r + 1)
            val n = sum[y1 * (w + 1) + x1] - sum[y0 * (w + 1) + x1] - sum[y1 * (w + 1) + x0] + sum[y0 * (w + 1) + x0]
            return n > 0.22 * (x1 - x0) * (y1 - y0)
        }
        fun spread(mask: BooleanArray): FloatArray {
            val d = FloatArray(w * h) { i -> if (mask[i] && !busy(i % w, i / w)) 0f else cap }
            // Two sweeps, each pixel taking the nearest of its neighbours' distances: close enough to the true distance.
            val g = 1.4142f
            for (y in 0 until h) for (x in 0 until w) {
                val i = y * w + x
                var v = d[i]
                if (x > 0) v = min(v, d[i - 1] + 1f)
                if (y > 0) {
                    v = min(v, d[i - w] + 1f)
                    if (x > 0) v = min(v, d[i - w - 1] + g)
                    if (x < w - 1) v = min(v, d[i - w + 1] + g)
                }
                d[i] = v
            }
            for (y in h - 1 downTo 0) for (x in w - 1 downTo 0) {
                val i = y * w + x
                var v = d[i]
                if (x < w - 1) v = min(v, d[i + 1] + 1f)
                if (y < h - 1) {
                    v = min(v, d[i + w] + 1f)
                    if (x < w - 1) v = min(v, d[i + w + 1] + g)
                    if (x > 0) v = min(v, d[i + w - 1] + g)
                }
                d[i] = v
            }
            return d
        }
        return Stripes(w, h, cap, spread(flat), spread(steep))
    }

    /**
     * How far, on average, the court's lines lie from stripes running the same way: lower is better.
     * A line point outside the picture counts half the cap, so a court pushed out of view to dodge
     * the clutter does not win.
     */
    internal fun stripeGap(img: Picture, st: Stripes, q: Cam): Double {
        if (!plausible(img, q) || !framed(img, q)) return 1e9
        var sum = 0.0
        var seen = 0
        var n = 0
        for (s in SEGS) {
            var prev: Pixel? = null
            for (i in 0..40) {
                val t = i / 40.0
                n++
                val p = project(img, q, s[0] + (s[2] - s[0]) * t, s[1] + (s[3] - s[1]) * t)
                val v = if (p != null && prev != null) st.at(p.u, p.v, abs(p.u - prev.u) > abs(p.v - prev.v)) else null
                prev = p
                if (v == null) { sum += st.cap / 2; continue }
                sum += v
                seen++
            }
        }
        return if (seen < n / 3) 1e9 else sum / n
    }

    /**
     * Whether the court is where a filming phone has it: its middle near the middle of the picture,
     * and reaching a fair way up it. A camera at floor height sees the court edge on, squashed into
     * one stripe, and the net's tape alone would then pass for a court; and off to a side, a wall's
     * clutter can pass for one too.
     */
    private fun framed(img: Picture, q: Cam): Boolean {
        if (q.pitch < -3 * D) return false
        val mid = project(img, q, W / 2, L / 2) ?: return false
        if (abs(mid.u - img.cx) > 0.25 * img.w || mid.v < 0.3 * img.h || mid.v > 0.8 * img.h) return false
        var lo = Double.MAX_VALUE
        var hi = -Double.MAX_VALUE
        for ((X, Y) in CROSSINGS) {
            val p = project(img, q, X, Y) ?: continue
            if (p.u < 0 || p.u > img.w || p.v < 0 || p.v > img.h) continue
            lo = min(lo, p.v); hi = max(hi, p.v)
        }
        return hi - lo > 0.3 * img.h
    }

    /** Cameras behind the near baseline aimed at the court, those that see it as a filming phone would. */
    internal fun courtStarts(img: Picture, lens: Lens, stripes: Stripes): List<Cam> {
        val starts = ArrayList<Cam>()
        for (y in doubleArrayOf(-0.5, -1.5, -3.0, -5.0)) for (x in doubleArrayOf(-1.5, 0.0, 1.5, 3.05, 4.6, 6.1, 7.6)) for (z in doubleArrayOf(0.9, 1.4, 2.1)) {
            // Aimed at points on the court rather than at angles: every start then has the court in view.
            for (tx in doubleArrayOf(1.0, 3.05, 5.1)) for (ty in doubleArrayOf(3.5, 6.7, 10.0)) {
                val c = Cam.of(x, y, z, atan2(tx - x, ty - y), atan2(z, hypot(tx - x, ty - y)), 0.0, lens.f * img.w, lens.k1, lens.ox * img.w, lens.oy * img.w, lens.k2)
                if (stripeGap(img, stripes, c) < 1e8) starts += c
            }
        }
        return starts
    }

    /** The camera walked, lens held, until its lines lie nearest the stripes. */
    internal fun slide(img: Picture, stripes: Stripes, p: Cam): Cam {
        var best = p
        var bestV = stripeGap(img, stripes, best)
        for (sc in doubleArrayOf(2.0, 1.0, 0.5, 0.25, 0.12)) {
            val st = steps(img, sc)
            for (round in 0 until 20) {
                var moved = false
                for (k in POSE_KEYS) for (sg in intArrayOf(1, -1)) {
                    val c = best.nudged(k, sg * st[k])
                    val v = stripeGap(img, stripes, c)
                    if (v < bestV - 1e-9) { best = c; bestV = v; moved = true }
                }
                if (!moved) break
            }
        }
        return best
    }

    /** How much of the court lands on paint, each line point looked for [give] px either side. */
    internal fun onPaint(img: Picture, q: Cam, stepPx: Double, give: Int, pts: List<DoubleArray>? = null): Double {
        if (!plausible(img, q) || !framed(img, q)) return -1e9
        val s = score(img, q, pts ?: samples(img, q, stepPx), give)
        return if (s.n < 80) -1e9 else s.net
    }

    /** The camera walked, lens held, until its lines sit on the paint. */
    internal fun settle(img: Picture, p: Cam): Cam {
        var best = p
        for (sc in doubleArrayOf(2.0, 1.0, 0.5, 0.25, 0.12)) {
            val st = steps(img, sc)
            val give = max(2, (3 * sc).roundToInt())
            var pts = samples(img, best, 9.0)
            var bestV = onPaint(img, best, 9.0, give, pts)
            for (round in 0 until 8) {
                var moved = false
                for (k in POSE_KEYS) for (sg in intArrayOf(1, -1)) {
                    val c = best.nudged(k, sg * st[k])
                    val v = onPaint(img, c, 9.0, give, pts)
                    if (v > bestV + 1e-6) { best = c; bestV = v; moved = true }
                }
                if (!moved) break
                pts = samples(img, best, 9.0)
                bestV = onPaint(img, best, 9.0, give, pts)
            }
        }
        return best
    }

    /**
     * The near service box corners, which a camera behind the baseline nearly always sees: near left,
     * near right, net side right, net side left.
     */
    val BOX: List<Pair<Double, Double>> = listOf(0.0 to 0.76, W to 0.76, W to 4.72, 0.0 to 4.72)

    /** Pins on the near service box corners, [at] in [BOX] order. */
    fun boxPins(at: List<Pixel>): List<Pin> = at.mapIndexed { k, q -> Pin(q, crossing = CROSSINGS.indexOf(BOX[k])) }

    /**
     * Where two painted lines cross near a roughly dropped corner, from the picture alone. Through each
     * point within [reach] a short run in each of 16 directions is scored by how much brighter it is
     * than the floor beside it; the point whose two best directions, well apart, are both bright is the
     * crossing. Both must be bright: one strong line alone would pull the corner along it. 12 px of
     * reach at the fitting size: next to a near corner, the singles line crosses about 30 px away.
     */
    fun magnetise(img: Picture, at: Pixel, reach: Int = 12): Pixel {
        val n = 16
        val dirs = List(n) { a -> (a * PI / n).let { cos(it) to sin(it) } }
        fun ridge(x: Double, y: Double, nx: Double, ny: Double) =
            img.at(x, y) - max(img.at(x + nx * 4, y + ny * 4), img.at(x - nx * 4, y - ny * 4))
        var best = at
        var bestS = -1e9
        val runs = DoubleArray(n)
        for (dy in -reach..reach) for (dx in -reach..reach) {
            val x = at.u + dx
            val y = at.v + dy
            for ((a, d) in dirs.withIndex()) {
                val nx = -d.second
                val ny = d.first
                var s = 0.0
                var k = 2
                while (k <= 16) {
                    s += max(-20, ridge(x + d.first * k, y + d.second * k, nx, ny)) + max(-20, ridge(x - d.first * k, y - d.second * k, nx, ny))
                    k += 2
                }
                runs[a] = s
            }
            var s2 = -1e9
            for (i in 0 until n) for (j in i + 3..minOf(i + n - 3, n - 1)) s2 = max(s2, min(runs[i], runs[j]))
            if (s2 > bestS) { bestS = s2; best = Pixel(x, y) }
        }
        return best
    }

    /** Net post tops and feet: they stand on the doubles sidelines at the net, 1.55 m tall. Left top, left foot, right top, right foot. */
    private val POSTS = listOf(Triple(0.0, L / 2, 1.55), Triple(0.0, L / 2, 0.0), Triple(W, L / 2, 1.55), Triple(W, L / 2, 0.0))

    /**
     * The court from four taps on the net posts, in [POSTS] order. Nothing to read or choose: the posts
     * fix where the phone is and how high, and the paint then settles the lens bend and the last pixels.
     */
    fun fromPosts(img: Picture, taps: List<Pixel>): Cam {
        require(taps.size == 4) { "Four post taps" }
        val court = POSTS.map { it.first to it.second }
        val heights = DoubleArray(4) { POSTS[it].third }
        var best: Pair<Cam, Double>? = null
        for (k1 in doubleArrayOf(-0.05, -0.15, -0.25, -0.35)) for (y in doubleArrayOf(-3.0, -1.0)) for (z in doubleArrayOf(1.2, 2.0)) {
            val start = Cam.of(W / 2, y, z, 0.0, atan2(z, L / 2 - y), 0.0, img.w * 0.45, k1)
            val f = fitPoints(img, start, court, taps, KEYS, heights = heights)
            if (best == null || f.second < best.second) best = f
        }
        return snap(img, best!!.first)
    }

    /**
     * The court from two players standing on the near corners of the service box, [left] and [right]
     * their feet. Two points leave the camera loose, so the measured lens is held and the paint
     * places the rest, far half included.
     */
    fun fromFeet(img: Picture, left: Pixel, right: Pixel): Pair<Cam, List<Pin>> {
        val pins = boxPins(listOf(left, right))
        // The court found from the paint, when there is one, is a far better start than a guess: the
        // feet then only say which of its crossings are the near corners.
        val starts = listOfNotNull(findCourt(img), startPose(img))
        val cam = starts.map { s ->
            val lens = if (s === starts.last()) RAZR_HALF else lensOf(img, s)
            val c = snapKeepingLens(img, fromPins(img, s, pins, thorough = s === starts.last(), lens = lens).first, pins, lensHeld = true)
            matchFar(img, c, pins)
        }.maxBy { judge(img, it).let { v -> v.share - v.off } }
        return cam to pins
    }

    /** The lens a matched camera was fitted with, to hold while near pins are dragged again. */
    fun lensOf(img: Picture, p: Cam) = Lens(p.f / img.w, p.k1, p.k2, p.ox / img.w, p.oy / img.w)

    // ---- Into the app's court ----

    /**
     * The court as the Play screen keeps it: the four outer corners (near left, near right, far right,
     * far left), the two post tops when they help, in pixels of a [w] by [h] frame, and the [LensBend]
     * bend. The app's lens has a single bend term about the picture centre, so the bend (and whether
     * the posts set the lens width) is chosen by how closely the court the app draws from these corners
     * follows this one, over the lines in the picture. [meanPx] is that distance.
     */
    data class AppCourt(val corners: List<Pixel>, val postTops: List<Pixel>?, val bend: Double, val meanPx: Double)

    fun toApp(img: Picture, p: Cam, w: Int, h: Int): AppCourt {
        val by = w.toDouble() / img.w
        fun at(X: Double, Y: Double, Z: Double = 0.0): Pixel? = project(img, p, X, Y, Z)?.let { Pixel(it.u * by, it.v * by) }
        val tops = listOf(-0.05, W + 0.05).map { X -> at(X, L / 2, 1.55) }.takeIf { t -> t.all { it != null } }?.map { it!! }
        val checks = SEGS.flatMap { s -> (0..20).map { i -> val t = i / 20.0; s[0] + (s[2] - s[0]) * t to s[1] + (s[3] - s[1]) * t } }
            .mapNotNull { (X, Y) -> at(X, Y)?.takeIf { it.u in 0.0..w.toDouble() && it.v in 0.0..h.toDouble() }?.let { Triple(X, Y, it) } }
        require(checks.size >= 8) { "Too little of the court is in the picture" }
        // The outer corners through every line point in view, straightened with the app's bend: a corner
        // past the picture edge, or past where this lens can show anything, still has a place then.
        fun cornersFor(k: Double): List<Pixel> {
            val hm = homographyFit(checks.map { (X, Y) -> X to Y }, checks.map { (_, _, q) -> LensBend.straighten(q, k, w, h).let { it.u to it.v } })
            return listOf(0.0 to 0.0, W to 0.0, W to L, 0.0 to L).map { (X, Y) ->
                val v = hm * Vec3(X, Y, 1.0)
                LensBend.bend(Pixel(v.x / v.z, v.y / v.z), k, w, h)
            }
        }
        fun meanOff(c: List<Pixel>, k: Double, posts: List<Pixel>?): Double = runCatching {
            val cam = CameraPose.fromCorners(c, w, h, null, posts, k)
            checks.sumOf { (X, Y, q) -> cam.project(Vec3(X, Y, 0.0)).let { hypot(it.u - q.u, it.v - q.v) } } / checks.size
        }.getOrDefault(Double.MAX_VALUE).let { if (it.isNaN()) Double.MAX_VALUE else it }
        var best = AppCourt(emptyList(), null, 0.0, Double.MAX_VALUE)
        for (posts in listOf(null, tops).distinct()) {
            fun tryK(k: Double) {
                val c = runCatching { cornersFor(k) }.getOrNull() ?: return
                val e = meanOff(c, k, posts)
                if (e < best.meanPx) best = AppCourt(c, posts, (k * 1000).roundToInt() / 1000.0, e)
            }
            var k = LensBend.MIN
            while (k <= 0.05) { tryK(k); k += 0.01 }
            val c0 = best.bend
            var f = c0 - 0.01
            while (f <= c0 + 0.01) { tryK(f); f += 0.001 }
        }
        require(best.corners.size == 4) { "No camera the app knows can draw this court" }
        // The app's one-term lens cannot follow this one everywhere; moving its corners a little spreads
        // the difference over the whole court instead of leaving it all at the edges.
        var cs = best.corners
        var bend = best.bend
        fun off(c: List<Pixel>, k: Double): Double = runCatching {
            val cam = CameraPose.fromCorners(c, w, h, null, best.postTops, k)
            checks.sumOf { (X, Y, q) -> cam.project(Vec3(X, Y, 0.0)).let { hypot(it.u - q.u, it.v - q.v) } } / checks.size
        }.getOrDefault(Double.MAX_VALUE).let { if (it.isNaN()) Double.MAX_VALUE else it }
        var e = off(cs, bend)
        for (step in doubleArrayOf(8.0, 4.0, 2.0, 1.0, 0.5).map { it * w / 1920 }) {
            for (round in 0 until 20) {
                var moved = false
                for (i in 0 until 8) for (sg in intArrayOf(1, -1)) {
                    val c = cs.toMutableList()
                    c[i / 2] = if (i % 2 == 0) Pixel(c[i / 2].u + sg * step, c[i / 2].v) else Pixel(c[i / 2].u, c[i / 2].v + sg * step)
                    val ce = off(c, bend)
                    if (ce < e) { cs = c; e = ce; moved = true }
                }
                for (sg in intArrayOf(1, -1)) {
                    val k = bend + sg * 0.002
                    val ke = off(cs, k)
                    if (ke < e) { bend = k; e = ke; moved = true }
                }
                if (!moved) break
            }
        }
        return AppCourt(cs, best.postTops, (bend * 1000).roundToInt() / 1000.0, e)
    }

    /** Where this camera stands and points, in a few words, for the screen. */
    fun describe(p: Cam): String {
        val back = if (p.y < 0) "%.1f m behind the near baseline".format(-p.y) else "%.1f m down the court".format(p.y)
        return "Phone %.1f m up, %s, tilted %d° down".format(p.z, back, (p.pitch / D).roundToInt())
    }
}
