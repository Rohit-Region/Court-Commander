package com.courtcommander.court

import kotlin.math.hypot
import kotlin.math.max

/**
 * The shots in what the brightness tracker followed, for the rally story.
 *
 * The yellow tracker hands over each flight it judged to be the shuttle. The brightness tracker,
 * used for white shuttles, keeps one track going once it is established: it bridges gaps, so one
 * track can run through several shots and the pauses between rallies, where it may jump to
 * whatever moved. Here every followed track is cut where the shuttle went unseen for longer than
 * a shot can hide, and pieces that are too short to fit or barely move (a shirt, a glint) are
 * dropped. Hits inside a piece are split later by [RallyStory].
 */
object FollowedShots {
    /** Unseen longer than this and the next sighting is a new piece: longer than any shuttle hides mid-shot. */
    const val MAX_HIDDEN_S = 0.25

    /** A shot crosses at least this much of a 1920-pixel picture, as the yellow tracker asks ([ShuttleChains.MIN_TRAVEL]). */
    const val MIN_TRAVEL_1920 = 150.0

    fun of(tracks: List<ShuttleTrack>, width: Int, height: Int): List<ShuttleTrack> {
        val minTravel = MIN_TRAVEL_1920 * max(width, height) / 1920.0
        return tracks.flatMap { cut(it) }.filter { it.size >= FlightFit.MIN_FRAMES && travelled(it) >= minTravel }
    }

    private fun cut(t: ShuttleTrack): List<ShuttleTrack> {
        val gap = MAX_HIDDEN_S * t.fps
        val out = ArrayList<ShuttleTrack>()
        var start = 0
        for (k in 1..t.size) {
            if (k == t.size || t.frames[k] - t.frames[k - 1] > gap) {
                out += t.subset(BooleanArray(t.size) { it in start until k })
                start = k
            }
        }
        return out
    }

    private fun travelled(t: ShuttleTrack): Double = (1 until t.size).sumOf { hypot(t.u[it] - t.u[it - 1], t.v[it] - t.v[it - 1]) }
}
