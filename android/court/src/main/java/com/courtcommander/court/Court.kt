package com.courtcommander.court

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Court frame and in/out classification. Dimensions come from [Sport]; the
 * names on [Court] are the badminton ones.
 *
 * Court frame (metres): origin at the outer corner of the doubles sideline and
 * the near baseline. x runs across the court (0..6.10), y along it (0..13.40),
 * z up. BWF dimensions run to the outer edges of the lines, and a line belongs
 * to the area it bounds, so a shuttle whose base touches a boundary line is IN.
 *
 * Mirrors courtcmd/court.py; both must give the same answers.
 */
object Court {
    // Badminton names kept for callers that predate [Sport]; the values live in [Sport.BADMINTON].
    val LENGTH: Double = Sport.BADMINTON.length
    val DOUBLES_WIDTH: Double = Sport.BADMINTON.width
    val SINGLES_INSET: Double = Sport.BADMINTON.bounds(Mode.SINGLES).xMin // outer doubles sideline edge to outer singles sideline edge
    val LINE_WIDTH: Double = Sport.BADMINTON.lineWidth
    val NET_Y: Double = Sport.BADMINTON.netY
    val NET_POST_HEIGHT: Double = Sport.BADMINTON.netHeightAtPostsM

    /** Doubles corners in the order calibration expects: near-left, near-right, far-right, far-left. */
    val outline: List<Pair<Double, Double>> = Sport.BADMINTON.outline
}

enum class Mode { SINGLES, DOUBLES }

enum class Verdict(val label: String) {
    IN("IN"),
    OUT("OUT"),
    TOO_CLOSE("TOO CLOSE TO CALL"),
    NO_CALL("NO CALL"),
}

/** marginM: signed distance to the nearest boundary edge, positive inside. */
data class Call(val verdict: Verdict, val marginM: Double, val sigmaM: Double)

/** Landing uncertainty as a symmetric 2x2 covariance in square metres. */
data class Covariance2(val xx: Double, val xy: Double, val yy: Double) {
    /** Standard deviation along a unit direction (nx, ny). */
    fun sigmaAlong(nx: Double, ny: Double): Double =
        sqrt(nx * nx * xx + 2 * nx * ny * xy + ny * ny * yy)

    companion object {
        val ZERO = Covariance2(0.0, 0.0, 0.0)
    }
}

data class Bounds(val xMin: Double, val xMax: Double, val yMin: Double, val yMax: Double)

fun rallyBounds(mode: Mode, sport: Sport = Sport.BADMINTON): Bounds = sport.bounds(mode)

private data class Boundary(val margin: Double, val nx: Double, val ny: Double)

private fun nearestBoundary(x: Double, y: Double, mode: Mode, sport: Sport): Boundary {
    val b = rallyBounds(mode, sport)
    return listOf(
        Boundary(x - b.xMin, 1.0, 0.0),
        Boundary(b.xMax - x, 1.0, 0.0),
        Boundary(y - b.yMin, 0.0, 1.0),
        Boundary(b.yMax - y, 0.0, 1.0),
    ).minBy { it.margin }
}

fun signedMargin(x: Double, y: Double, mode: Mode, sport: Sport = Sport.BADMINTON): Double =
    nearestBoundary(x, y, mode, sport).margin

/**
 * Call IN/OUT, refusing when the landing is within kSigma of a line edge.
 *
 * Only the uncertainty across the nearest line matters: sliding along a
 * sideline cannot change the call. Refusing is deliberate, because a wrong
 * confident call costs more trust than no call.
 */
fun classify(
    x: Double,
    y: Double,
    mode: Mode,
    cov: Covariance2,
    kSigma: Double = 2.0,
    sport: Sport = Sport.BADMINTON,
): Call {
    val b = nearestBoundary(x, y, mode, sport)
    val sigma = cov.sigmaAlong(b.nx, b.ny)
    val verdict = when {
        abs(b.margin) < kSigma * sigma -> Verdict.TOO_CLOSE
        b.margin >= 0 -> Verdict.IN
        else -> Verdict.OUT
    }
    return Call(verdict, b.margin, sigma)
}
