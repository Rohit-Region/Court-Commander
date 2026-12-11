package com.courtcommander.court

/** A painted line as a floor rectangle in court metres; the corners may come in either order. */
data class LineRect(val x0: Double, val y0: Double, val x1: Double, val y1: Double)

/** How a landing shows up in the track. */
enum class LandingStyle {
    /** A shuttle drops dead where it lands, so landing is where the track stops moving ([FlightFit.splitAtLanding]). */
    STOPS,

    /** A ball bounces and carries on, so landing is the kink in the track. Not implemented yet. */
    BOUNCES,
}

/**
 * Everything the line-call pipeline needs to know about one sport's court,
 * object and scoring.
 *
 * Uses the court frame described on [Court]: origin at the outer corner of the
 * near-left sideline and baseline, x across, y along, z up. Dimensions run to
 * the outer edges of the lines, so every line lies inside 0..width by 0..length
 * and belongs to the area it bounds.
 */
class Sport(
    val name: String,
    val length: Double,
    val width: Double,
    val lineWidth: Double,
    /** Every painted line. The refinement template and any court drawing come from this list. */
    val lines: List<LineRect>,
    private val singlesBounds: Bounds,
    private val doublesBounds: Bounds,
    val netHeightAtPostsM: Double,
    val netHeightAtCentreM: Double,
    /** x of the left and right net posts; posts may stand outside the sidelines. */
    val netPostX: List<Double>,
    /** Default terminal velocity of the shuttle or ball, m/s; a drop test measures the real one. */
    val terminalVelocity: Double,
    val landing: LandingStyle,
    private val scoringFor: (Mode) -> ScoringRules,
    /**
     * False while some part of the pipeline (landing detection, calls, the
     * detector) still assumes another sport. Such a sport is a reference
     * definition only and must not be offered to the user.
     */
    val supported: Boolean,
) {
    val netY: Double get() = length / 2

    /** Outer corners in the order calibration expects: near-left, near-right, far-right, far-left. */
    val outline: List<Pair<Double, Double>> = listOf(0.0 to 0.0, width to 0.0, width to length, 0.0 to length)

    /** Net-post tops, left then right. */
    val netPostTops: List<Vec3> = netPostX.map { Vec3(it, netY, netHeightAtPostsM) }

    /** The area a rally shot must land in. */
    fun bounds(mode: Mode): Bounds = when (mode) {
        Mode.SINGLES -> singlesBounds
        Mode.DOUBLES -> doublesBounds
    }

    fun scoring(mode: Mode): ScoringRules = scoringFor(mode)

    override fun toString() = name

    companion object {
        /** BWF Laws of Badminton, Law 1 and Appendix. */
        val BADMINTON: Sport = run {
            val l = 13.40
            val wd = 6.10
            val lw = 0.04
            val s = 0.46 // outer doubles sideline edge to outer singles sideline edge
            val netY = l / 2
            val shortService = 1.98 // from the net
            val longServiceDoubles = 0.76 // from the baseline
            Sport(
                name = "Badminton",
                length = l,
                width = wd,
                lineWidth = lw,
                // Same rectangles as courtcmd/court.py (line_rects), so the refinement
                // template matches the Python pixel for pixel.
                lines = listOf(
                    LineRect(0.0, 0.0, wd, lw), LineRect(0.0, l - lw, wd, l), // baselines
                    LineRect(0.0, 0.0, lw, l), LineRect(wd - lw, 0.0, wd, l), // doubles sidelines
                    LineRect(s, 0.0, s + lw, l), LineRect(wd - s - lw, 0.0, wd - s, l), // singles sidelines
                    LineRect(0.0, longServiceDoubles - lw, wd, longServiceDoubles),
                    LineRect(0.0, l - longServiceDoubles, wd, l - longServiceDoubles + lw),
                    LineRect(0.0, netY - shortService - lw, wd, netY - shortService),
                    LineRect(0.0, netY + shortService, wd, netY + shortService + lw),
                    LineRect(wd / 2 - lw / 2, 0.0, wd / 2 + lw / 2, netY - shortService), // centre lines
                    LineRect(wd / 2 - lw / 2, netY + shortService, wd / 2 + lw / 2, l),
                ),
                singlesBounds = Bounds(s, wd - s, 0.0, l),
                doublesBounds = Bounds(0.0, wd, 0.0, l),
                netHeightAtPostsM = 1.55,
                netHeightAtCentreM = 1.524,
                netPostX = listOf(0.0, wd), // posts stand on the doubles sidelines
                terminalVelocity = 6.8, // feather shuttles measure about 6.5 to 6.9 m/s
                landing = LandingStyle.STOPS,
                scoringFor = { BadmintonScoring },
                supported = true,
            )
        }

        /**
         * USA Pickleball rulebook, section 2. Singles and doubles share one court
         * with no singles sidelines and no long service line; the centre lines
         * only run from each non-volley line to the baseline.
         *
         * Not supported end to end: landing detection assumes a shuttle that
         * stops, the detector is tuned for a shuttle, and nothing calls a serve
         * into the kitchen.
         */
        val PICKLEBALL: Sport = run {
            val ft = 0.3048
            val inch = 0.0254
            val l = 44 * ft
            val wd = 20 * ft
            val lw = 2 * inch
            val netY = l / 2
            val kitchen = 7 * ft // net to the outer edge of the non-volley line
            val court = Bounds(0.0, wd, 0.0, l)
            Sport(
                name = "Pickleball",
                length = l,
                width = wd,
                lineWidth = lw,
                lines = listOf(
                    LineRect(0.0, 0.0, wd, lw), LineRect(0.0, l - lw, wd, l), // baselines
                    LineRect(0.0, 0.0, lw, l), LineRect(wd - lw, 0.0, wd, l), // sidelines
                    // The non-volley line is part of the kitchen, so it lies on the net side of the 7 ft mark.
                    LineRect(0.0, netY - kitchen, wd, netY - kitchen + lw),
                    LineRect(0.0, netY + kitchen - lw, wd, netY + kitchen),
                    LineRect(wd / 2 - lw / 2, 0.0, wd / 2 + lw / 2, netY - kitchen), // centre lines
                    LineRect(wd / 2 - lw / 2, netY + kitchen, wd / 2 + lw / 2, l),
                ),
                singlesBounds = court,
                doublesBounds = court,
                netHeightAtPostsM = 36 * inch, // the rule sets it at the sidelines; the posts carry it on
                netHeightAtCentreM = 34 * inch,
                netPostX = listOf(-12 * inch, wd + 12 * inch), // posts are 22 ft apart, 12 in outside each sideline
                // Rough: 26 g, 74 mm, drag coefficient about 0.4. Holes and spin make
                // the real value uncertain; measure it before trusting a fit.
                terminalVelocity = 16.0,
                landing = LandingStyle.BOUNCES,
                scoringFor = { mode -> PickleballScoring(doubles = mode == Mode.DOUBLES) },
                supported = false,
            )
        }
    }
}
