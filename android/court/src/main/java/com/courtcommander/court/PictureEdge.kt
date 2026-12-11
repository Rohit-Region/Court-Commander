package com.courtcommander.court

import kotlin.math.abs

/**
 * Flights the top of the picture cuts short. From a phone behind the baseline a clear or a lift leaves
 * through the top edge a moment after the racket and falls back in a second or two later: the first
 * part holds the hit and its speed, the second the landing, and between them the shuttle is only out
 * of view. A part that falls in from the top started with a hit nobody saw, so its speed there is the
 * fall's, not the shot's.
 */
object PictureEdge {
    /**
     * Within this many pixels (at 1080p) of the top edge. Under the hall lights the top of a 0.5x
     * picture is a bright haze where a shuttle barely shows: on 24 Nov falls were first seen 60 to
     * 110 px down.
     */
    const val TOP_PX = 120.0

    /** Longest a shuttle stays above the picture: the top of a high clear. */
    const val ABOVE_S = 2.5

    // Sideways a shuttle out of view drifts towards the far end of the court, slowly in the picture.
    private const val DRIFT_PX = 150.0
    private const val DRIFT_PX_PER_S = 300.0

    /** The last sightings rise to the top edge: the shuttle went up and out. [scale] is the picture's long side over 1920. */
    fun leavesTop(v: List<Double>, scale: Double): Boolean =
        v.size >= 2 && v.last() <= TOP_PX * scale && v.last() < v[maxOf(0, v.size - 3)]

    /** The first sightings come down from the top edge: the shuttle fell into view. */
    fun entersTop(v: List<Double>, scale: Double): Boolean =
        v.size >= 2 && v.first() <= TOP_PX * scale && v.first() < v[minOf(v.size - 1, 2)]

    fun leavesTop(t: ShuttleTrack, scale: Double) = leavesTop(t.v.asList(), scale)
    fun entersTop(t: ShuttleTrack, scale: Double) = entersTop(t.v.asList(), scale)

    /** [fall] is [rise] coming back down: up and out through the top, then in through it soon after, near where it left. */
    fun sameShot(rise: ShuttleTrack, fall: ShuttleTrack, scale: Double): Boolean {
        val gapS = (fall.frames.first() - rise.frames.last()) / rise.fps
        if (gapS <= 0 || gapS > ABOVE_S) return false
        if (!leavesTop(rise, scale) || !entersTop(fall, scale)) return false
        return abs(fall.u.first() - rise.u.last()) <= (DRIFT_PX + DRIFT_PX_PER_S * gapS) * scale
    }
}
