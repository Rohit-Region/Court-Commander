package com.courtcommander.court

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.ceil

/** Tripod reach. A phone already above maxHeightM is evidently allowed to stay there. */
data class Limits(
    val maxHeightM: Double = 2.0,
    val minHeightM: Double = 1.0,
    /** Largest move to consider in one suggestion. */
    val maxMoveM: Double = 3.0,
)

data class Assessment(
    val position: Vec3,
    val rollDeg: Double,
    /** Negative means looking down. */
    val pitchDeg: Double,
    /** Names from [Coach.REQUIRED] that are behind the camera or outside the frame margin. */
    val missing: List<String>,
    /** Worst floor centimetres per image pixel across each line in [Coach.LINES], by line name. */
    val cmPerPx: Map<String, Double>,
) {
    val worstCmPerPx: Double get() = cmPerPx.values.max()
    val framed: Boolean get() = missing.isEmpty()
}

/** now: "landscape" or "portrait"; suggest: the way to turn the phone, or null to keep it. */
data class OrientationAdvice(val now: String, val suggest: String?, val text: String)

/** predicted: the view after the suggested move and re-aim, or null when nothing within reach works. */
data class Advice(val now: Assessment, val steps: List<String>, val predicted: Assessment?)

/**
 * Placement coach: where is the phone, how good is the view, and where should it go.
 *
 * The court is a known-size object, so its four corners give the camera's
 * position in court metres. From there the coach predicts what any other
 * position would see with the same lens, and suggests the move that most
 * improves the lines.
 *
 * Quality is floor centimetres per image pixel across each boundary line,
 * because that is what limits a line call. The score is roughly how often the
 * app would have to say TOO CLOSE, with both sidelines counted as the worse of
 * the two so neither side of the net is favoured. A view only counts if the
 * whole court, a strip of floor outside it (to see OUT landings) and both
 * net-post tops (for the focal length) are in frame.
 *
 * Meant to run live on the preview: move, re-check, repeat. Moves are rounded
 * to STEP_M because the position estimate is only good to 10 to 20 cm.
 *
 * Mirrors courtcmd/coach.py; both must give the same advice.
 */
object Coach {
    const val FRAME_MARGIN = 0.03 // fraction of the frame kept clear at every edge
    const val OUT_ZONE_M = 0.2 // floor beyond the lines that must be visible (the line edge plus blur)
    const val STEP_M = 0.25
    const val CLEARANCE_M = 1.5 // players run this far outside the lines
    const val GOOD_ENOUGH = 0.9 // a move must cut the score by 10% to be worth suggesting
    const val MAX_ROLL_DEG = 1.5
    const val NEAR_TIE = 0.05

    private val W = Sport.BADMINTON.width
    private val L = Sport.BADMINTON.length
    private const val Z = OUT_ZONE_M

    val REQUIRED: List<Pair<String, Vec3>> = listOf(
        "near-left corner" to Vec3(-Z, -Z, 0.0),
        "near-right corner" to Vec3(W + Z, -Z, 0.0),
        "far-right corner" to Vec3(W + Z, L + Z, 0.0),
        "far-left corner" to Vec3(-Z, L + Z, 0.0),
        "left net-post top" to CameraPose.NET_POST_TOPS[0],
        "right net-post top" to CameraPose.NET_POST_TOPS[1],
    )

    /** A doubles boundary line from (ax, ay) to (bx, by); (nx, ny) is its normal on the floor. */
    data class Line(
        val name: String,
        val ax: Double, val ay: Double,
        val bx: Double, val by: Double,
        val nx: Double, val ny: Double,
    )

    val LINES = listOf(
        Line("near baseline", 0.0, 0.0, W, 0.0, 0.0, 1.0),
        Line("far baseline", 0.0, L, W, L, 0.0, 1.0),
        Line("left sideline", 0.0, 0.0, 0.0, L, 1.0, 0.0),
        Line("right sideline", W, 0.0, W, L, 1.0, 0.0),
    )

    fun assess(cam: CameraPose): Assessment = Assessment(
        position = cam.position,
        rollDeg = asinDeg(cam.right.z),
        pitchDeg = asinDeg(cam.forward.z),
        missing = missing(cam),
        cmPerPx = LINES.associate { it.name to 100 * acrossLine(cam, it) },
    )

    fun advise(cam: CameraPose, limits: Limits = Limits()): Advice {
        val now = assess(cam)
        val steps = mutableListOf<String>()
        if (abs(now.rollDeg) > MAX_ROLL_DEG) {
            val side = if (now.rollDeg > 0) "left" else "right"
            steps += "Level the phone: it leans ${wholeDegrees(abs(now.rollDeg))}° to the $side."
        }

        val hfov = 2 * Math.toDegrees(atan(cam.width / 2.0 / cam.focalPx))
        val here = bestAim(now.position, cam.width, cam.height, hfov)
        val best = bestPosition(now.position, cam.width, cam.height, hfov, limits)
        if (best == null) {
            steps += "No position within reach frames the whole court with this lens. " +
                "Move further back or higher than the limits allow, or use a wider lens."
            return Advice(now, steps, null)
        }

        val stay = here != null && score(here) * GOOD_ENOUGH <= best.score
        val target = if (stay) here!! else best.cam
        if (!stay) steps += moveWords(now.position, best.position, cam)

        // Re-aiming only matters when the current aim misses part of the court.
        val tilt = pitch(target) - now.pitchDeg
        if ((!stay || !now.framed) && abs(tilt) >= 2) {
            steps += "Tilt ${if (tilt > 0) "up" else "down"} about ${wholeDegrees(abs(tilt))}°, " +
                "so the court sits centred in the frame."
        }
        if (stay && !now.framed && abs(tilt) < 2) steps += "Turn the phone to face the middle of the court."
        if (steps.isEmpty()) steps += "Placement is good. Lock the tripod."
        return Advice(now, steps, if (stay && now.framed) now else assess(target))
    }

    /**
     * Whether the phone should be held the other way round from where it stands.
     *
     * Turning the phone keeps the lens, so a line costs the same centimetres per pixel either
     * way wherever both framings fit; what changes is the field of view. Portrait is narrower,
     * so it only fits the court from further back or higher up, where it can gain a little on
     * the far lines.
     */
    fun orientation(cam: CameraPose, limits: Limits = Limits()): OrientationAdvice {
        val landscape = cam.width >= cam.height
        val now = if (landscape) "landscape" else "portrait"
        val other = if (landscape) "portrait" else "landscape"
        val position = cam.position

        fun reach(width: Int, height: Int): Pair<Double?, Double?> {
            val hfov = 2 * Math.toDegrees(atan(width / 2.0 / cam.focalPx))
            val here = bestAim(position, width, height, hfov)?.let(::score)
            return here to bestPosition(position, width, height, hfov, limits)?.score
        }

        val (hereNow, bestNow) = reach(cam.width, cam.height)
        val (hereOther, bestOther) = reach(cam.height, cam.width)
        if (hereNow == null && hereOther != null) {
            return OrientationAdvice(now, other, "Turn the phone to $other: from this spot only $other fits the whole court.")
        }
        if (bestOther != null && (bestNow == null || bestOther < bestNow * GOOD_ENOUGH)) {
            val why = if (bestNow == null) "it fits the court within reach"
            else "lines come out about ${Math.round(100 * (1 - bestOther / bestNow))}% sharper within reach"
            return OrientationAdvice(now, other, "Turn the phone to $other: $why.")
        }
        if (bestNow == null) return OrientationAdvice(now, null, "Neither way round fits the court from here.")
        if (hereOther == null) return OrientationAdvice(now, null, "Keep it $now: $other would not fit the court from here.")
        return OrientationAdvice(now, null, "${now.replaceFirstChar { it.uppercase() }} is right here; $other calls the lines just as well.")
    }

    // --- geometry -------------------------------------------------------------

    private fun asinDeg(s: Double) = Math.toDegrees(asin(s.coerceIn(-1.0, 1.0)))

    private fun pitch(cam: CameraPose) = asinDeg(cam.forward.z)

    /** Python's "%.0f": round half to even on the exact value. */
    private fun wholeDegrees(d: Double) = Math.rint(d).toLong().toString()

    private fun missing(cam: CameraPose): List<String> {
        val mx = FRAME_MARGIN * cam.width
        val my = FRAME_MARGIN * cam.height
        return REQUIRED.filter { (_, p) ->
            val uv = cam.project(p)
            val inside = mx <= uv.u && uv.u <= cam.width - mx && my <= uv.v && uv.v <= cam.height - my
            cam.depth(p) <= 0 || !inside
        }.map { it.first }
    }

    /** Worst floor metres moved across the line by a one-pixel image error, sampled along the line. */
    private fun acrossLine(cam: CameraPose, line: Line, samples: Int = 9): Double {
        var worst = 0.0
        for (i in 0 until samples) {
            val s = i.toDouble() / (samples - 1)
            val p = Vec3(line.ax + s * (line.bx - line.ax), line.ay + s * (line.by - line.ay), 0.0)
            val (u, v) = cam.project(p)
            val (x0, y0) = cam.imageToFloor(u, v)
            val (xu, yu) = cam.imageToFloor(u + 1, v)
            val (xv, yv) = cam.imageToFloor(u, v + 1)
            // Floor motion across the line per pixel step in u and in v.
            val du = (xu - x0) * line.nx + (yu - y0) * line.ny
            val dv = (xv - x0) * line.nx + (yv - y0) * line.ny
            worst = maxOf(worst, Math.hypot(du, dv))
        }
        return worst
    }

    private fun score(cam: CameraPose): Double {
        if (missing(cam).isNotEmpty()) return Double.POSITIVE_INFINITY
        // A line's share of TOO CLOSE results grows with its cm/px. Both
        // sidelines count as the worse one, so a view that favours one side of
        // the court never wins.
        val (near, far, left, right) = LINES.map { acrossLine(cam, it) }
        return near + far + 2 * maxOf(left, right)
    }

    /** Aims at the court's centre line, at the depth that frames the court with the most slack. */
    private fun bestAim(position: Vec3, width: Int, height: Int, hfov: Double): CameraPose? {
        var best: CameraPose? = null
        var bestSlack = 0.0
        for (y in arange(0.0, L + 0.01, 1.0)) {
            val cam = CameraPose.lookAt(position, Vec3(W / 2, y, 0.0), width, height, hfov)
            if (missing(cam).isNotEmpty()) continue
            val s = slack(cam)
            if (best == null || s > bestSlack) {
                best = cam
                bestSlack = s
            }
        }
        return best
    }

    private fun slack(cam: CameraPose): Double {
        val uv = REQUIRED.map { cam.project(it.second) }
        val w = cam.width.toDouble()
        val h = cam.height.toDouble()
        return minOf(
            minOf(uv.minOf { it.u } / w, 1 - uv.maxOf { it.u } / w),
            minOf(uv.minOf { it.v } / h, 1 - uv.maxOf { it.v } / h),
        )
    }

    private fun offCourt(p: Vec3): Boolean {
        val c = CLEARANCE_M
        return !(-c < p.x && p.x < W + c && -c < p.y && p.y < L + c)
    }

    private class Option(val position: Vec3, val cam: CameraPose, val score: Double)

    private fun bestPosition(start: Vec3, width: Int, height: Int, hfov: Double, limits: Limits): Option? {
        val span = arange(-limits.maxMoveM, limits.maxMoveM + 1e-9, 2 * STEP_M)
        val lift = arange(-limits.maxMoveM, limits.maxMoveM + 1e-9, STEP_M)
        val top = maxOf(limits.maxHeightM, start.z) + 1e-6
        val options = mutableListOf<Option>()
        for (dx in span) for (dy in span) for (dz in lift) {
            val p = start + Vec3(dx, dy, dz)
            if (!(limits.minHeightM - 1e-6 <= p.z && p.z <= top) || !offCourt(p)) continue
            val aimed = bestAim(p, width, height, hfov) ?: continue
            options += Option(p, aimed, score(aimed))
        }
        if (options.isEmpty()) return null
        // Scores within NEAR_TIE are the same in practice (the position estimate
        // and the model are not that precise), so pick the smallest move among them.
        val bestScore = options.minOf { it.score }
        return options.filter { it.score <= bestScore * (1 + NEAR_TIE) }.minBy { (it.position - start).norm() }
    }

    /** The move from the phone's point of view: forward/back, left/right, up/down. */
    private fun moveWords(start: Vec3, target: Vec3, cam: CameraPose): List<String> {
        val f = cam.forward
        val fwd = Vec3(f.x, f.y, 0.0).normalized()
        val right = Vec3(fwd.y, -fwd.x, 0.0)
        val d = target - start
        val words = mutableListOf<String>()
        val moves = listOf(
            Triple(-(d dot fwd), "back (away from the court)", "forward (towards the court)"),
            Triple(d dot right, "right", "left"),
            Triple(d.z, "higher", "lower"),
        )
        for ((amount, pos, neg) in moves) {
            val r = Math.rint(abs(amount) / STEP_M) * STEP_M
            if (r < STEP_M) continue
            val metres = if (r == Math.floor(r)) r.toLong().toString() else r.toString()
            words += when (if (amount > 0) pos else neg) {
                "higher" -> "Raise the phone $metres m."
                "lower" -> "Lower the phone $metres m."
                else -> "Move the tripod ${if (amount > 0) pos else neg} $metres m."
            }
        }
        return words
    }

    /** numpy.arange: start + i * step for every i that stays below stop. */
    private fun arange(start: Double, stop: Double, step: Double): List<Double> =
        List(ceil((stop - start) / step).toInt().coerceAtLeast(0)) { start + it * step }
}
