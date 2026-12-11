package com.courtcommander.court

import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * How the reported speed (the fitted speed at the first tracked frame) relates
 * to the speed off the racket. key is the value the reports store as speed_label.
 */
enum class SpeedConfidence(val key: String) {
    /** The racket speed, to within [SpeedLabel.EXACT_MAX_LOSS]. */
    EXACT("exact"),

    /** Close to the racket speed, but contact may have been a little earlier than the first frame. */
    APPROXIMATE("approx"),

    /** The shuttle was already flying when first seen; the racket speed was at least this. */
    AT_LEAST("at_least"),
}

/**
 * Labels the speed off the racket. Mirrors speed_label in courtcmd/pipeline.py.
 *
 * Drag (dv/dt = -k v^2 once v is well above terminal velocity) only ever slows
 * a fast shuttle, so the racket speed is the reported one plus whatever was
 * lost between contact and the first tracked frame:
 *  - Hit in view: the shuttle was not seen before its first frame although the
 *    camera was rolling and that spot was on screen, so contact happened at
 *    most one frame interval earlier. The worst-case loss over that interval is
 *    exp(k v / fps) - 1 ([Physics.speedAtRacket] over v / fps metres). Within
 *    [EXACT_MAX_LOSS], with a fit that follows the pixels to detector noise, the
 *    number is the racket speed. A coarser frame rate or a ragged fit leaves it
 *    close but not exact.
 *  - Hit out of view: the clip started with the shuttle already flying, or it
 *    first appeared at the image edge. Time since contact is unknown, so no
 *    correction can be bounded, but since the shuttle only slowed down the
 *    racket speed was at least the reported one. That needs the first speed
 *    above terminal velocity; below it gravity can speed the shuttle up, so the
 *    bound fails and the label falls back to approximate.
 */
object SpeedLabel {
    const val EXACT_MAX_LOSS = 0.10
    const val EXACT_MAX_RMS_PX = 1.5

    /** A track starting this close to the clip start may have begun before it. */
    const val START_GUARD_FRAMES = 3

    /** A first point this many frames of travel from the image edge may have come in from outside. */
    const val EDGE_GUARD_FRAMES = 2.0

    /**
     * track is the flight part that was fitted (frames counted from the clip
     * start); width and height are the video's, as given to [CameraPose].
     */
    fun confidence(flight: Flight, track: ShuttleTrack, width: Int, height: Int, vt: Double = Physics.DEFAULT_VT): SpeedConfidence {
        val speed = flight.v0.norm()
        if (hitOutOfView(track, width, height)) {
            return if (speed > vt) SpeedConfidence.AT_LEAST else SpeedConfidence.APPROXIMATE
        }
        val loss = Physics.speedAtRacket(speed, speed / track.fps, vt) / speed - 1
        return if (loss <= EXACT_MAX_LOSS && flight.rmsPx <= EXACT_MAX_RMS_PX) SpeedConfidence.EXACT else SpeedConfidence.APPROXIMATE
    }

    private fun hitOutOfView(track: ShuttleTrack, width: Int, height: Int): Boolean {
        if (track.frames[0] < START_GUARD_FRAMES) return true
        val u = track.u[0]
        val v = track.v[0]
        val edgePx = min(min(u, v), min(width - u, height - v))
        val stepPx = hypot(track.u[1] - u, track.v[1] - v) / (track.frames[1] - track.frames[0])
        return edgePx < EDGE_GUARD_FRAMES * stepPx
    }
}

/** "212 km/h", "~212 km/h" or "≥212 km/h". */
fun formatSpeed(kmh: Double, c: SpeedConfidence): String = formatSpeed(kmh, c, "km/h")

/** As [formatSpeed] for a speed already converted to [unit]. */
fun formatSpeed(value: Double, c: SpeedConfidence, unit: String): String {
    val prefix = when (c) {
        SpeedConfidence.EXACT -> ""
        SpeedConfidence.APPROXIMATE -> "~"
        SpeedConfidence.AT_LEAST -> "≥"
    }
    return "$prefix${value.roundToInt()} $unit"
}
