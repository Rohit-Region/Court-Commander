package com.courtcommander.court

import kotlin.math.acos
import kotlin.math.hypot

/** Where a followed path turns sharply in the picture: at a racket hit, or the top of a high shot seen end on. */
internal object Turns {
    /**
     * Indices of the sharp turns in a path: the direction over [k] points before against [k] after
     * differs by more than [turnDeg], both within [maxWindow] frames. Each turn is at least [minApart]
     * points after the one before it and after the start, so a part between two is long enough to fit.
     */
    fun at(
        frames: IntArray,
        u: DoubleArray,
        v: DoubleArray,
        turnDeg: Double,
        k: Int = 3,
        maxWindow: Int = 12,
        minApart: Int = FlightFit.MIN_FRAMES,
    ): List<Int> {
        val n = frames.size
        val out = ArrayList<Int>()
        var last = 0
        var i = k
        while (i < n - k) {
            if (frames[i + k] - frames[i - k] <= maxWindow) {
                val ax = u[i] - u[i - k]
                val ay = v[i] - v[i - k]
                val bx = u[i + k] - u[i]
                val by = v[i + k] - v[i]
                val la = hypot(ax, ay)
                val lb = hypot(bx, by)
                if (la >= 1.5 && lb >= 1.5) {
                    val turn = Math.toDegrees(acos(((ax * bx + ay * by) / (la * lb)).coerceIn(-1.0, 1.0)))
                    if (turn > turnDeg && i - last >= minApart) {
                        out += i
                        last = i
                        i += k
                        continue
                    }
                }
            }
            i++
        }
        return out
    }
}
