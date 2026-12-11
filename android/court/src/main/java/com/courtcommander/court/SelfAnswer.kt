package com.courtcommander.court

/**
 * Answers "was that the shuttle?" for a path the flight score was unsure of, without a person, from
 * checks that do not lean on that score:
 * - physics: whether a real shuttle flight (drag and gravity, seen through the saved court's camera)
 *   fits the path, at a believable speed, coming down on or near the court;
 * - colour: whether the path looks like the shuttles already learned in this hall;
 * - the rally: whether it starts just as a sure flight ended, or ends just as one starts, as the
 *   next or the last shot of a rally does.
 *
 * An answer is given only when at least two checks agree and none disagrees; otherwise null, and
 * the path is left for a person or dropped. Learning from its own guesses would teach the score its
 * own mistakes, so a doubtful case is never answered.
 */
object SelfAnswer {
    /** What one check says: true shuttle, false not, null no opinion. */
    data class Votes(val physics: Boolean?, val colour: Boolean?, val rally: Boolean?) {
        fun answer(): Boolean? {
            val all = listOfNotNull(physics, colour, rally)
            val yes = all.count { it }
            val no = all.count { !it }
            return when {
                yes >= 2 && no == 0 -> true
                no >= 2 && yes == 0 -> false
                else -> null
            }
        }
    }

    // A real flight fits its sightings this well, in pixels at 1080p; past BAD no shuttle flight explains them.
    private const val GOOD_FIT_PX = 2.5
    private const val BAD_FIT_PX = 8.0
    private const val MIN_KMH = 15.0
    private const val MAX_KMH = 450.0
    private const val IMPOSSIBLE_KMH = 600.0
    private const val NEAR_COURT_M = 2.0

    /** Physics: a fitted flight's verdict on [track], or null when the fit can say neither. */
    fun physics(track: ShuttleTrack, cam: CameraPose, vt: Double = Physics.DEFAULT_VT, sport: Sport = Sport.BADMINTON): Boolean? {
        val flight = runCatching { FlightFit.fit(track, cam, vt, shotStarts = true) }.getOrNull() ?: return false
        val k = cam.width / 1920.0
        val kmh = flight.firstSpeedKmh
        val onCourt = flight.landingX in -NEAR_COURT_M..sport.width + NEAR_COURT_M && flight.landingY in -NEAR_COURT_M..sport.length + NEAR_COURT_M
        return when {
            flight.rmsPx <= GOOD_FIT_PX * k && kmh in MIN_KMH..MAX_KMH && onCourt -> true
            flight.rmsPx > BAD_FIT_PX * k || kmh > IMPOSSIBLE_KMH -> false
            else -> null
        }
    }

    // Hall shuttles' middle 80% of each colour, widened this much: inside is a shuttle; this far past is not.
    private const val COLOUR_ROOM = 3.0
    private const val COLOUR_FAR = 8.0

    /**
     * Colour: the path's median brightness, blueness and redness (full range) against the hall's sure
     * shuttles ([low] and [high]: their 10th and 90th centiles). Null until the hall has been learned.
     */
    fun colour(path: Triple<Double, Double, Double>, low: Triple<Double, Double, Double>?, high: Triple<Double, Double, Double>?): Boolean? {
        if (low == null || high == null) return null
        val (y, b, r) = path
        val inside = y >= low.first - COLOUR_ROOM && b <= high.second + COLOUR_ROOM && r in low.third - COLOUR_ROOM..high.third + COLOUR_ROOM
        val far = y < low.first - COLOUR_FAR || b > high.second + COLOUR_FAR || r > high.third + COLOUR_FAR || r < low.third - COLOUR_FAR
        return when {
            inside -> true
            far -> false
            else -> null
        }
    }

    /**
     * The rally: true when [start]/[end] (frames) and [first]/[last] (pixels) meet a sure flight's end
     * or start within [gapFrames] and [nearPx]; otherwise no opinion. A lone shot is still a shot, so
     * being alone never counts against it.
     */
    fun rally(start: Int, end: Int, first: Pixel, last: Pixel, sure: List<ShuttleTrack>, gapFrames: Int, nearPx: Double): Boolean? {
        val meets = sure.any { s ->
            val before = start - s.frames.last() in 0..gapFrames &&
                kotlin.math.hypot(first.u - s.u.last(), first.v - s.v.last()) <= nearPx
            val after = s.frames.first() - end in 0..gapFrames &&
                kotlin.math.hypot(last.u - s.u.first(), last.v - s.v.first()) <= nearPx
            before || after
        }
        return if (meets) true else null
    }
}
