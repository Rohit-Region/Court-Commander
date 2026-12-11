package com.courtcommander.court

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.hypot
import kotlin.math.max

/**
 * A landing the camera never saw, carried on from the part of the flight it did
 * see: a player stepped in front of the shuttle on its way down. The flight
 * fit already ends at the floor; what changes is how sure that end can be. Two
 * error sources are added to the fit's own, so a prediction is never called
 * more confidently than it deserves:
 *
 * - the shuttle model: the flight is refitted with the fall speed one
 *   [vtSigma] slower and faster, and the spread of landings is added. A fall
 *   speed measured by the drop check has a small sigma; a typical value for
 *   the shuttle type has a larger one.
 * - the unseen stretch: the flight is fitted again without the last quarter of
 *   what was seen, and the landing's shift is added, which shows how well the
 *   seen part pins down the rest; turnover and spin the model leaves out add
 *   [DRIFT_M_PER_S] for every second the shuttle was hidden.
 *
 * A landing within two sigmas of the line therefore comes out TOO CLOSE, not
 * a guess at IN or OUT. Predictions are refused when the shuttle was lost
 * high, still rising, too long before the floor, or nowhere near the court.
 */
data class HiddenLanding(
    /** The fitted flight, with the widened landing covariance. */
    val flight: Flight,
    val call: Call,
    /** The part of the track that was fitted: the shuttle's last flight. */
    val track: ShuttleTrack,
    /** Seconds between the last sighting and the floor. */
    val hiddenSeconds: Double,
    /** Height of the shuttle at the last sighting, in metres. */
    val lastHeightM: Double,
) {
    companion object {
        /** Longest unseen stretch that is still worth predicting; a smash covers this in under 0.1 s. */
        const val MAX_HIDDEN_S = 0.35

        /** A shuttle lost higher than this could still be hit again before landing. */
        const val MAX_LAST_HEIGHT_M = 2.0

        /** Spin and turnover the model leaves out, as landing drift per second unseen. */
        const val DRIFT_M_PER_S = 0.10

        /** Off the court by more than this is not a landing anyone would argue about. */
        private const val COURT_MARGIN_M = 1.5

        /** The last flight needs this long in view to fit its speed and drag. */
        private const val MIN_SEEN_S = 0.1

        /** Image direction change that marks a hit, in degrees. */
        private const val HIT_TURN_DEG = 60.0

        /** Detections further apart than this are not compared for a turn: the shuttle was out of view between them. */
        private const val MAX_WINDOW_FRAMES = 12

        fun predict(
            track: ShuttleTrack,
            cam: CameraPose,
            mode: Mode,
            vt: Double,
            vtSigma: Double,
            exposureS: Double = 0.0,
            sport: Sport = Sport.BADMINTON,
        ): HiddenLanding? {
            val last = lastFlight(track)
            if (last.size < max(FlightFit.MIN_FRAMES, (MIN_SEEN_S * last.fps).toInt())) return null
            val flight = runCatching { FlightFit.fit(last, cam, vt, exposureS) }.getOrNull() ?: return null
            if (flight.rmsPx >= 3.0 || flight.firstSpeedKmh >= 600) return null

            val tLast = (last.frames.last() - last.frames.first()) / last.fps + exposureS / 2
            val seen = Physics.simulate(flight.p0, flight.v0, doubleArrayOf(tLast), vt).single()
            val contact = Physics.floorContact(flight.p0, flight.v0, vt) ?: return null
            val hidden = contact.timeS - tLast
            if (seen.velocity.z >= 0 || seen.position.z > MAX_LAST_HEIGHT_M || hidden < 0 || hidden > MAX_HIDDEN_S) return null
            val m = COURT_MARGIN_M
            if (flight.landingX !in -m..sport.width + m || flight.landingY !in -m..sport.length + m) return null

            // How far the landing moves when the shuttle falls a little faster or slower than assumed.
            val others = listOf(vt - vtSigma, vt + vtSigma).filter { it > 1.0 }
                .mapNotNull { runCatching { FlightFit.fit(last, cam, it, exposureS) }.getOrNull() }
            val sx = others.maxOfOrNull { abs(it.landingX - flight.landingX) } ?: 0.0
            val sy = others.maxOfOrNull { abs(it.landingY - flight.landingY) } ?: 0.0
            // How far the landing moves when the last part of what was seen is hidden as well: a
            // flight that only fits well up close extrapolates badly, and this shows it.
            val cut = last.size - max(last.size / 4, FlightFit.MIN_FRAMES)
            val shorter = if (cut >= FlightFit.MIN_FRAMES) {
                runCatching { FlightFit.fit(last.subset(BooleanArray(last.size) { it < cut }), cam, vt, exposureS) }.getOrNull()
            } else null
            // Unknown when there is too little to cut: the full seen-to-landing gap is then the honest guess.
            val jx = shorter?.let { abs(it.landingX - flight.landingX) } ?: Double.POSITIVE_INFINITY
            val jy = shorter?.let { abs(it.landingY - flight.landingY) } ?: Double.POSITIVE_INFINITY
            val drift = DRIFT_M_PER_S * hidden
            val c = flight.landingCov
            val cov = Covariance2(c.xx + sx * sx + jx * jx + drift * drift, c.xy, c.yy + sy * sy + jy * jy + drift * drift)
            val widened = flight.copy(landingCov = cov)
            val call = classify(widened.landingX, widened.landingY, mode, cov, sport = sport)
            return HiddenLanding(widened, call, last, hidden, seen.position.z)
        }

        /**
         * The track from the last hit on: after the last sharp turn in the shuttle's image motion.
         * A pause in the detections is not a hit (a high clear leaves the top of the picture and
         * comes back), and a hit hidden in one makes the fit fail, which refuses the prediction.
         */
        internal fun lastFlight(track: ShuttleTrack): ShuttleTrack {
            val n = track.size
            if (n < 3) return track
            var start = 0
            // Directions over a few frames each side, so detector jitter does not look like a hit.
            val k = 3
            for (i in n - 1 - k downTo k) {
                if (track.frames[i + k] - track.frames[i - k] > MAX_WINDOW_FRAMES) continue
                val ax = track.u[i] - track.u[i - k]
                val ay = track.v[i] - track.v[i - k]
                val bx = track.u[i + k] - track.u[i]
                val by = track.v[i + k] - track.v[i]
                val la = hypot(ax, ay)
                val lb = hypot(bx, by)
                if (la < 1.5 || lb < 1.5) continue
                val cos = ((ax * bx + ay * by) / (la * lb)).coerceIn(-1.0, 1.0)
                if (Math.toDegrees(acos(cos)) > HIT_TURN_DEG) {
                    start = i
                    break
                }
            }
            if (start == 0) return track
            return track.subset(BooleanArray(n) { it >= start })
        }

    }
}
