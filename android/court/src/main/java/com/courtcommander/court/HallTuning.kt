package com.courtcommander.court

/**
 * The shuttle's colour in one hall, learned from flights the score is sure of. Lights differ from
 * hall to hall (a warmer lamp makes yellow redder, a dimmer one darker), and limits measured in one
 * hall can lose the shuttle in another. Only sure flights teach it, so a shoe or a glint never does,
 * and the limits it gives only ever move a little from [ColourLimits.DEFAULT]: enough to follow a
 * hall's light, never so far that floor or skin would pass.
 *
 * Colours come in full range (as [Candidate] carries them); limits go out in the decoder's limited
 * range (as [YellowShuttleDetector] tests them).
 *
 * Synchronized: the clip checks teach it on their thread while live tracking reads it on its own. A
 * copy taken mid-change held an empty slot, and sorting it crashed live tracking (10 Dec replay).
 */
class HallTuning {
    private val luma = ArrayList<Double>()
    private val blue = ArrayList<Double>()
    private val red = ArrayList<Double>()
    var flights = 0
        private set

    /** Learns from one sure flight's sightings: (brightness, blueness, redness), full range. */
    @Synchronized
    fun learn(flight: List<Triple<Double, Double, Double>>) {
        if (flight.isEmpty()) return
        flights++
        for ((y, b, r) in flight) {
            luma += y; blue += b; red += r
        }
        // The latest few thousand sightings: a hall's light, not every session it was ever filmed in.
        while (luma.size > MAX_SAMPLES) { luma.removeAt(0); blue.removeAt(0); red.removeAt(0) }
    }

    /** The limits for this hall, or the defaults until enough sure flights have been seen. */
    @Synchronized
    fun limits(): ColourLimits {
        if (flights < MIN_FLIGHTS || luma.size < MIN_SAMPLES) return ColourLimits.DEFAULT
        val d = ColourLimits.DEFAULT
        // Low tail of brightness and redness, high tail of blueness: room for the shuttle's darker and
        // bluer edges, back to limited range, then held near the measured defaults.
        val minLuma = toLimitedLuma(quantile(luma, 0.05)) - LUMA_ROOM
        val maxBlue = toLimitedColour(quantile(blue, 0.95)) + COLOUR_ROOM
        val minRed = toLimitedColour(quantile(red, 0.05)) - COLOUR_ROOM
        val maxRed = toLimitedColour(quantile(red, 0.95)) + COLOUR_ROOM
        return ColourLimits(
            minLuma.coerceIn(d.minLuma - MAX_LUMA_MOVE, d.minLuma + MAX_LUMA_MOVE),
            maxBlue.coerceIn(d.maxBlue - MAX_COLOUR_MOVE, d.maxBlue + MAX_COLOUR_MOVE),
            minRed.coerceIn(d.minRed - MAX_COLOUR_MOVE, d.minRed + MAX_COLOUR_MOVE),
            maxRed.coerceIn(d.maxRed - MAX_COLOUR_MOVE, d.maxRed + MAX_COLOUR_MOVE),
        )
    }

    /**
     * The 10th and 90th centiles of the sure shuttles' brightness, blueness and redness (full range),
     * once enough have been seen; null before.
     */
    @Synchronized
    fun band(): Pair<Triple<Double, Double, Double>, Triple<Double, Double, Double>>? {
        if (flights < MIN_FLIGHTS || luma.size < MIN_SAMPLES) return null
        return Triple(quantile(luma, 0.1), quantile(blue, 0.1), quantile(red, 0.1)) to
            Triple(quantile(luma, 0.9), quantile(blue, 0.9), quantile(red, 0.9))
    }

    /** Saved as text: the count of sure flights, then one sighting per line as brightness,blueness,redness. */
    @Synchronized
    fun toText(): String = buildString {
        append("flights=").append(flights).append('\n')
        for (i in luma.indices) append("%.1f,%.1f,%.1f\n".format(java.util.Locale.ROOT, luma[i], blue[i], red[i]))
    }

    companion object {
        const val MIN_FLIGHTS = 5
        const val MIN_SAMPLES = 150
        private const val MAX_SAMPLES = 5000
        private const val LUMA_ROOM = 6
        private const val COLOUR_ROOM = 3
        private const val MAX_LUMA_MOVE = 15
        private const val MAX_COLOUR_MOVE = 8

        fun fromText(text: String): HallTuning = HallTuning().apply {
            for (line in text.lineSequence()) {
                if (line.startsWith("flights=")) { flights = line.removePrefix("flights=").toIntOrNull() ?: 0; continue }
                val p = line.split(',').mapNotNull { it.toDoubleOrNull() }
                if (p.size == 3) { luma += p[0]; blue += p[1]; red += p[2] }
            }
        }

        // Full-range values back to the decoder's limited range (luma 16..235, colour 16..240 round 128).
        private fun toLimitedLuma(full: Double) = Math.round(full * 219 / 255 + 16).toInt()
        private fun toLimitedColour(full: Double) = Math.round((full - 128) * 224 / 255 + 128).toInt()

        private fun quantile(xs: List<Double>, q: Double): Double {
            val s = xs.sorted()
            return s[((s.size - 1) * q).toInt().coerceIn(0, s.size - 1)]
        }
    }
}
