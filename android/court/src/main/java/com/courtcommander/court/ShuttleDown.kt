package com.courtcommander.court

import kotlin.math.hypot

/**
 * The shuttle lying on the floor: the rally is over. Without this a rally ends only once no shot has
 * been seen for [RallyCounter.RALLY_GAP_S], and the shuttle being picked up and knocked back to the
 * server inside that time kept the finished rally running.
 *
 * A shuttle that has come down lies still exactly where its last flight ended. So the end of the
 * latest flight is watched: when it was falling there, and a spot then stays in that patch for most
 * of [REST_S], the shuttle is down. Shine and shoes sit still too, but not at the very end of a
 * falling flight; a hit stays put for a picture or two before the shuttle leaves again.
 *
 * Fed every picture's spots before [StillSpots] drops the still ones: still is the whole point here.
 * Pixels are the court camera's.
 */
class ShuttleDown(private val fps: Double, width: Int) {
    private val scale = width / 1920.0
    private val restFrames = maxOf(3, (REST_S * fps).toInt())
    private val waitFrames = maxOf(3, (WAIT_S * fps).toInt())
    private val radius = RADIUS_PX * scale

    // The patch being watched: where the latest falling flight ended, and since when.
    private var at: Pixel? = null
    private var since = 0
    private var hits = 0
    // Pictures looked at since; a hot phone skips some, so the share is of these, not of frame numbers.
    private var looks = 0
    private var done = false

    /**
     * Adds one picture: [spots] all yellow spots in it, [flight] the latest flight the follower holds,
     * or null. Returns where the shuttle lies, once, the picture it is known to be down.
     */
    fun add(frame: Int, spots: List<Candidate>, flight: ShuttleTrack?): Pixel? {
        val end = flight?.let { landedAt(it, frame) }
        val a = at
        // A new falling flight ending somewhere else: watch there instead. One ending in the same patch
        // is the follower holding on to the resting shuttle, the same landing.
        if (end != null && (a == null || hypot(end.u - a.u, end.v - a.v) > radius)) {
            at = end
            since = frame
            hits = 0
            looks = 0
            done = false
        }
        val p = at ?: return null
        // Long past the landing: whatever lies there now is not news.
        if (frame - since > restFrames + waitFrames) return null
        looks++
        if (spots.any { hypot(it.u - p.u, it.v - p.v) <= radius }) hits++
        if (done || frame - since < restFrames || hits < REST_SHARE * looks) return null
        done = true
        return p
    }

    /**
     * Where [f] came to rest when it ended moments ago falling: its last sighting, if the sightings
     * before the stop were heading down the picture. Null for a flight still moving or long gone.
     */
    private fun landedAt(f: ShuttleTrack, frame: Int): Pixel? {
        if (f.size < MIN_SIGHTINGS || frame - f.frames.last() > waitFrames) return null
        val last = Pixel(f.u[f.size - 1], f.v[f.size - 1])
        // The follower may have held on to the resting shuttle for a few pictures: skip those.
        var i = f.size - 1
        while (i > 0 && hypot(f.u[i] - last.u, f.v[i] - last.v) <= radius) i--
        if (i < MIN_SIGHTINGS - 2) return null
        val j = maxOf(0, i - FALL_POINTS + 1)
        val dt = (f.frames[i] - f.frames[j]).coerceAtLeast(1)
        // Down the picture, as anything falling is from a camera standing on the floor.
        val downPerS = (f.v[i] - f.v[j]) / dt * fps
        return if (downPerS >= MIN_FALL_PX_PER_S * scale) last else null
    }

    companion object {
        /** How long the shuttle must lie still to be down: longer than a hit holds it, shorter than a pick-up takes. */
        const val REST_S = 0.6

        /** A rest must begin this soon after the flight ends, or it was not that flight that came down. */
        const val WAIT_S = 0.5

        /** Share of the rest pictures it must be seen in: a player's leg may pass in front for a moment. */
        const val REST_SHARE = 0.6

        /** The patch it lies in, in 1080p pixels: a shuttle wobbles and is found a few pixels off from picture to picture. */
        const val RADIUS_PX = 18.0

        /** Downward speed at the end of the flight, 1080p pixels a second: a falling shuttle, not one hit flat or rising. */
        const val MIN_FALL_PX_PER_S = 60.0
        private const val MIN_SIGHTINGS = 4
        private const val FALL_POINTS = 4
    }
}
