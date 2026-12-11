package com.courtcommander.court

import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.ln1p
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Result of the drop self-check.
 *
 * gMeasured is the fall's acceleration with frames timed at fpsUsed; fpsSuggested
 * is the true capture rate when g is off by a clean factor (a 240 fps clip saved
 * as 30 fps falls 64x too gently). vt is the shuttle's terminal velocity at the
 * true rate, and rmsM the height residual of the drag fit.
 */
data class DropReport(
    val fpsUsed: Double,
    val gMeasured: Double,
    val fpsSuggested: Double?,
    val vt: Double,
    val vtSigma: Double,
    val rmsM: Double,
    val ok: Boolean,
    val message: String,
)

/**
 * Drop self-check: one shuttle dropped from rest in view at the start of a session.
 *
 * One camera gives no depth, but the drop is vertical and ends on the floor:
 * the resting point fixes (x, y) on the court, and every earlier pixel then
 * gives a height on that vertical line. Heights are fitted with the closed-form
 * vertical fall z(t) = z0 - (vt^2 / g) ln cosh(g (t - t0) / vt), first with g
 * free to check the clock (timestamps s times too slow look exactly like g / s^2
 * and vt / s), then with g fixed for vt.
 *
 * Mirrors courtcmd/selfcheck.py (fit_drop, until_rest).
 */
object SelfCheck {
    const val G_TOLERANCE = 0.10
    const val MIN_DROP_M = 0.9
    const val MIN_FALL_POINTS = 8
    const val MAX_RMS_M = 0.03
    const val MAX_VT_SIGMA = 0.3
    private const val FIT_SCALE_M = 0.03
    private val FEATHER_VT = 6.3..7.1
    private val STANDARD_FPS = doubleArrayOf(24.0, 25.0, 30.0, 48.0, 50.0, 60.0, 90.0, 100.0, 120.0, 180.0, 200.0, 240.0, 360.0, 480.0, 960.0)
    private val CLOCK_GUESSES = doubleArrayOf(1.0 / 8, 1.0 / 4, 1.0 / 2, 1.0, 2.0, 4.0, 8.0)

    /**
     * track: the shuttle from before release until it lies on the floor; the last
     * point must be the resting one (see [untilRest]). Its fps times the frames.
     */
    fun check(track: ShuttleTrack, camera: CameraPose): DropReport {
        val fps = track.fps
        if (track.size < MIN_FALL_POINTS + 2) {
            return fail(fps, "The shuttle was tracked in too few frames. Drop it in clear view of the camera.")
        }
        val zAll = heights(track, camera)
        val t = ArrayList<Double>()
        val z = ArrayList<Double>()
        for (i in 0 until track.size - 1) {
            // The last airborne frames can already be touching the floor.
            if (zAll[i] > 0.02) {
                t.add((track.frames[i] - track.frames[0]) / fps)
                z.add(zAll[i])
            }
        }
        val ts = t.toDoubleArray()
        val zs = z.toDoubleArray()
        if (ts.size < MIN_FALL_POINTS) {
            return fail(fps, "The shuttle was tracked in too few frames. Drop it in clear view of the camera.")
        }

        val gMeasured = bestFit(ts, zs, null).x[3]
        val clockOk = abs(gMeasured / Physics.G - 1) < G_TOLERANCE
        val fpsSuggested = if (clockOk) null else standardRate(fps * sqrt(Physics.G / gMeasured))
        val scale = fps / (fpsSuggested ?: fps)
        val scaled = DoubleArray(ts.size) { ts[it] * scale }
        val fixed = bestFit(scaled, zs, Physics.G)
        val vt = fixed.x[2]
        val rms = sqrt(fixed.f.sumOf { it * it } / fixed.f.size)
        val nFall = scaled.count { it > fixed.x[1] }
        val drop = fixed.x[0] - zs.min()
        return verdict(fps, gMeasured, fpsSuggested, clockOk, vt, sigma(fixed, 2), rms, nFall, drop)
    }

    /**
     * The track up to the first frame of the shuttle lying on the floor, or null.
     * The rest is found from the end, because the shuttle held before release is
     * also still.
     */
    fun untilRest(track: ShuttleTrack, stillPx: Double = 1.0, stillFrames: Int = 4): ShuttleTrack? {
        if (track.size < stillFrames + 2) return null
        var i = track.size - 1
        while (i > 0 && step(track, i - 1) < stillPx) i--
        if (track.size - 1 - i < stillFrames) return null
        return ShuttleTrack(track.frames.copyOf(i + 1), track.u.copyOf(i + 1), track.v.copyOf(i + 1), track.fps)
    }

    private fun step(track: ShuttleTrack, i: Int): Double {
        val du = track.u[i + 1] - track.u[i]
        val dv = track.v[i + 1] - track.v[i]
        return sqrt(du * du + dv * dv)
    }

    /** Height of each pixel on the vertical line above the last (resting) pixel: the point of that line closest to the pixel's ray. */
    internal fun heights(track: ShuttleTrack, camera: CameraPose): DoubleArray {
        val last = track.size - 1
        val (x, y) = camera.imageToFloor(track.u[last], track.v[last])
        val w = camera.position - Vec3(x, y, 0.0)
        return DoubleArray(track.size) { i ->
            val d = camera.ray(track.u[i], track.v[i])
            (w.z - d.z * (d dot w)) / (1 - d.z * d.z)
        }
    }

    /** Distance fallen after time t from rest, straight down, in the drag model of [Physics]. */
    fun fallDistance(t: Double, vt: Double, g: Double = Physics.G): Double {
        val a = abs(g * t / vt)
        // ln cosh a, written so that long falls do not overflow.
        return vt * vt / g * (a + ln1p(exp(-2 * a)) - ln(2.0))
    }

    private fun model(p: DoubleArray, t: Double, g: Double?): Double =
        p[0] - fallDistance(max(t - p[1], 0.0), p[2], g ?: p[3])

    /**
     * Least squares over (z0, t0, vt[, g]), started from every plausible clock
     * error, because a 64x error in g is far outside the reach of a local fit.
     */
    private fun bestFit(t: DoubleArray, z: DoubleArray, g: Double?): LsqResult {
        val span = t.last() - t.first()
        val z0 = z.copyOf(minOf(3, z.size)).sorted().let { if (it.size % 2 == 1) it[it.size / 2] else (it[it.size / 2 - 1] + it[it.size / 2]) / 2 }
        // Release: the last frame still within 2 cm of the hold height.
        val t0 = t[z.indices.last { z[it] > z0 - 0.02 }]
        var best: LsqResult? = null
        for (s in if (g != null) doubleArrayOf(1.0) else CLOCK_GUESSES) {
            val vt0 = Physics.DEFAULT_VT / s
            val lower = mutableListOf(0.2, t.first() - span, 0.05)
            val upper = mutableListOf(5.0, t.last(), 200.0)
            val start = mutableListOf(z0, t0, vt0)
            val xScale = mutableListOf(0.1, span / 10, vt0)
            if (g == null) {
                lower.add(0.01)
                upper.add(10_000.0)
                start.add(Physics.G / (s * s))
                xScale.add(Physics.G / (s * s))
            }
            val x0 = DoubleArray(start.size) { start[it].coerceIn(lower[it], upper[it]) }
            val fit = robustLeastSquares(
                residuals = { p -> DoubleArray(t.size) { model(p, t[it], g) - z[it] } },
                x0 = x0,
                lower = lower.toDoubleArray(),
                upper = upper.toDoubleArray(),
                xScale = xScale.toDoubleArray(),
                fScale = FIT_SCALE_M,
            )
            if (best == null || fit.cost < best.cost) best = fit
        }
        return best!!
    }

    private fun sigma(fit: LsqResult, i: Int): Double {
        val m = fit.jac.size
        val n = fit.x.size
        if (m <= n) return Double.POSITIVE_INFINITY
        val jtj = Array(n) { a -> DoubleArray(n) { b -> fit.jac.sumOf { it[a] * it[b] } } }
        val unit = DoubleArray(n).also { it[i] = 1.0 }
        val col = try {
            solveLinear(jtj, unit)
        } catch (e: IllegalArgumentException) {
            return Double.POSITIVE_INFINITY
        }
        return sqrt(max(col[i] * 2 * fit.cost / (m - n), 0.0))
    }

    private fun standardRate(fps: Double): Double? {
        val best = STANDARD_FPS.minBy { abs(it / fps - 1) }
        return if (abs(best / fps - 1) < 0.04) best else null
    }

    private fun verdict(
        fps: Double,
        g: Double,
        fpsSuggested: Double?,
        clockOk: Boolean,
        vt: Double,
        vtSigma: Double,
        rms: Double,
        nFall: Int,
        drop: Double,
    ): DropReport {
        fun report(ok: Boolean, msg: String) = DropReport(fps, g, fpsSuggested, vt, vtSigma, rms, ok, msg)

        if (nFall < MIN_FALL_POINTS || drop < MIN_DROP_M) {
            return report(
                false,
                fmt(
                    "The fall was too short to measure (%.1f m seen). Drop the shuttle from about 2 m, held at arm's length above your head.",
                    drop,
                ),
            )
        }
        if (rms > MAX_RMS_M) {
            return report(
                false,
                fmt(
                    "The fall does not fit a falling shuttle (%.0f cm off). Drop it straight down from rest, away from players and other movement.",
                    rms * 100,
                ),
            )
        }
        var vtText = fmt("Shuttle terminal speed %.1f m/s", vt)
        if (vt in FEATHER_VT) vtText += " (feather)"
        if (!clockOk) {
            if (fpsSuggested == null) {
                return report(
                    false,
                    fmt(
                        "The shuttle fell at %.1f m/s^2 instead of ${Physics.G}. Check the court corners in the calibration and repeat the drop.",
                        g,
                    ),
                )
            }
            val s = fpsText(fpsSuggested)
            return report(
                false,
                "Frame rate wrong: the video says ${fpsText(fps)} fps but the shuttle fell as if filmed at $s fps. " +
                    "Use $s fps for this phone. $vtText at $s fps.",
            )
        }
        if (vtSigma > MAX_VT_SIGMA) {
            return report(
                false,
                fmt(
                    "Frame rate confirmed: ${fpsText(fps)} fps. Terminal speed uncertain (%.1f +/- %.1f m/s); drop from higher, nearer the camera.",
                    vt, vtSigma,
                ),
            )
        }
        return report(true, "Frame rate confirmed: ${fpsText(fps)} fps. $vtText.")
    }

    /** As Python's "%g": no trailing zeros, so 240.0 reads "240". */
    private fun fpsText(fps: Double): String =
        fmt("%.6g", fps).let { if ('.' in it && 'e' !in it) it.trimEnd('0').trimEnd('.') else it }

    // Messages read the same whatever the phone's language: no decimal commas.
    private fun fmt(pattern: String, vararg args: Any) = String.format(Locale.ROOT, pattern, *args)

    private fun fail(fps: Double, msg: String) =
        DropReport(fps, Double.NaN, null, Double.NaN, Double.NaN, Double.NaN, false, msg)
}
