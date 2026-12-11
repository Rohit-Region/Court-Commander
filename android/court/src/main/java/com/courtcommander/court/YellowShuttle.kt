package com.courtcommander.court

import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max

/**
 * Finds a yellow nylon shuttle by its colour. In a real hall the brightest
 * moving things are players' shirts, shoes, rackets and glare on the floor;
 * the shuttle is a few dozen pixels among them. Its yellow, though, is unlike
 * anything else on court: bright, with almost no blue, and less red than a
 * wooden floor. Measured on Mavis 350 shuttles in a hall with a wooden floor
 * and green walls.
 *
 * Works on the decoder's own planes: limited-range luma at full size and the
 * blue- and red-difference planes at half size each way. Candidates come back
 * in full-size pixels; a blob larger than [maxArea] full-size pixels is not a
 * shuttle (a yellow shirt, a sign).
 */
class YellowShuttleDetector(
    private val width: Int,
    private val height: Int,
    private val maxArea: Int = max(20, (400.0 * width * height / (1920.0 * 1080.0)).toInt()),
    /** The colour a shuttle may have: the measured defaults, or limits learned for one hall ([HallTuning]). */
    private val limits: ColourLimits = ColourLimits.DEFAULT,
) {
    /** Half-size pixels each way of the window the look is measured in: 8 full-size pixels at 1080p. */
    private val lookRadius = max(1, (4.0 * max(width, height) / 1920.0).toInt())
    private val cw = width / 2
    private val ch = height / 2
    private val mask = BooleanArray(cw * ch)
    private val label = IntArray(cw * ch)
    private var stack = IntArray(256)

    // Half-size pixels searched: the whole picture unless [searchOnly] narrowed it.
    private var rx0 = 0
    private var ry0 = 0
    private var rx1 = cw
    private var ry1 = ch

    /**
     * Searches only the full-size pixel rectangle [box] from now on, or the whole picture when null.
     * A spot outside it is never reported; the colour test is skipped there, which is most of the work.
     */
    fun searchOnly(box: CourtArea.Box?) {
        if (box == null) {
            rx0 = 0; ry0 = 0; rx1 = cw; ry1 = ch
        } else {
            rx0 = (box.x0 / 2).coerceIn(0, cw); ry0 = (box.y0 / 2).coerceIn(0, ch)
            rx1 = ((box.x1 + 1) / 2).coerceIn(rx0, cw); ry1 = ((box.y1 + 1) / 2).coerceIn(ry0, ch)
        }
    }

    fun detect(luma: ByteArray, u: ByteArray, v: ByteArray): List<Candidate> {
        require(luma.size >= width * height && u.size >= cw * ch && v.size >= cw * ch) { "Planes smaller than the frame" }
        if (rx0 > 0 || ry0 > 0 || rx1 < cw || ry1 < ch) mask.fill(false)
        for (y in ry0 until ry1) for (x in rx0 until rx1) {
            val i = y * cw + x
            val yy = luma[(2 * y) * width + 2 * x].toInt() and 0xFF
            val uu = u[i].toInt() and 0xFF
            val vv = v[i].toInt() and 0xFF
            mask[i] = vv in limits.minRed..limits.maxRed &&
                ((yy >= limits.minLuma && uu <= limits.maxBlue) || (yy >= BRIGHT_LUMA && uu <= BRIGHT_MAX_BLUE && bluerAround(u, x, y) - uu >= BRIGHT_YELLOWER))
        }
        label.fill(0)
        val out = ArrayList<Candidate>()
        var next = 0
        for (start in 0 until cw * ch) {
            if (!mask[start] || label[start] != 0) continue
            next++
            var n = 0
            var su = 0.0
            var sv = 0.0
            var sy = 0.0
            var sr = 0.0
            var sb = 0.0
            var top = 0
            stack[top++] = start
            label[start] = next
            while (top > 0) {
                val p = stack[--top]
                n++
                su += p % cw
                sv += p / cw
                sy += luma[(2 * (p / cw)) * width + 2 * (p % cw)].toInt() and 0xFF
                sr += v[p].toInt() and 0xFF
                sb += u[p].toInt() and 0xFF
                val px = p % cw
                val py = p / cw
                for (dy in -1..1) for (dx in -1..1) {
                    val qx = px + dx
                    val qy = py + dy
                    if (qx !in 0 until cw || qy !in 0 until ch) continue
                    val q = qy * cw + qx
                    if (mask[q] && label[q] == 0) {
                        label[q] = next
                        if (top == stack.size) stack = stack.copyOf(stack.size * 2)
                        stack[top++] = q
                    }
                }
            }
            // Half-size pixels: each stands for four full-size ones.
            if (4 * n <= maxArea) {
                val cx = (su / n).toInt()
                val cy = (sv / n).toInt()
                var yellow = 0
                var dark = 0
                var all = 0
                for (y in maxOf(0, cy - lookRadius)..minOf(ch - 1, cy + lookRadius)) for (x in maxOf(0, cx - lookRadius)..minOf(cw - 1, cx + lookRadius)) {
                    all++
                    if (mask[y * cw + x]) yellow++
                    if ((luma[(2 * y) * width + 2 * x].toInt() and 0xFF) <= MAX_DARK) dark++
                }
                // Limited-range video values to the full range the flight score was fitted on.
                val lumaFull = (sy / n - 16) * 255 / 219
                val redFull = (sr / n - 128) * 255 / 224 + 128
                val blueFull = (sb / n - 128) * 255 / 224 + 128
                out += Candidate(2 * su / n + 0.5, 2 * sv / n + 0.5, 4 * n, yellow.toDouble() / all, dark.toDouble() / all, lumaFull, redFull, blueFull)
            }
        }
        return out
    }

    /**
     * The least blue of four half-size pixels [BRIGHT_REACH] away each side of ([x], [y]): what is
     * round a spot. Lit haze round a shuttle near the roof lights is bluer than the shuttle; a glare
     * patch or a white line is as blue as what is round it.
     */
    private fun bluerAround(u: ByteArray, x: Int, y: Int): Int {
        val l = u[y * cw + maxOf(0, x - BRIGHT_REACH)].toInt() and 0xFF
        val r = u[y * cw + minOf(cw - 1, x + BRIGHT_REACH)].toInt() and 0xFF
        val t = u[maxOf(0, y - BRIGHT_REACH) * cw + x].toInt() and 0xFF
        val b = u[minOf(ch - 1, y + BRIGHT_REACH) * cw + x].toInt() and 0xFF
        return minOf(minOf(l, r), minOf(t, b))
    }

    companion object {
        // Limited-range video values (luma 16..235, colour 16..240 around 128).
        const val MIN_LUMA = 145
        const val MAX_BLUE = 102
        const val MIN_RED = 103
        const val MAX_RED = 134
        /** Luma of the black strings and grip next to a racket frame. */
        const val MAX_DARK = 68

        // A shuttle flying past the roof lights in haze is near white: on 8 Dec, wide lens, it measured
        // luma 236 to 251 and blue 97 to 120 (full range) against 127 to 133 for the lit haze round it,
        // too blue for [MAX_BLUE] in most pictures. So a very bright spot may be bluer, as long as it is
        // plainly yellower than what is round it.
        const val BRIGHT_LUMA = 205
        const val BRIGHT_MAX_BLUE = 121
        const val BRIGHT_YELLOWER = 12
        // Half-size pixels to the surroundings compared: 10 full-size pixels, past a shuttle's own blur.
        const val BRIGHT_REACH = 5
    }
}

/**
 * The colour a shuttle may have, in the decoder's limited-range values: bright, little blue, red in a
 * band (less than a wooden floor). [DEFAULT] was measured on Mavis 350 shuttles in one lit hall.
 */
data class ColourLimits(val minLuma: Int, val maxBlue: Int, val minRed: Int, val maxRed: Int) {
    companion object {
        val DEFAULT = ColourLimits(
            YellowShuttleDetector.MIN_LUMA, YellowShuttleDetector.MAX_BLUE,
            YellowShuttleDetector.MIN_RED, YellowShuttleDetector.MAX_RED,
        )
    }
}

/**
 * Follows shuttles through a clip without ever starting from the wrong thing.
 * A track is only born from three detections a frame or two apart that move
 * steadily, as a flying shuttle does and a glint or a fleck of colour does
 * not; each track then follows its own prediction. Several tracks may run at
 * once. [track] gives the flight-like one that travelled furthest: a still
 * yellow speck on the floor goes nowhere, and a yellow racket frame is a
 * slow sliver that swings round a wrist.
 *
 * Distances are for 1080p at 240 fps and scale with the frame and the rate.
 */
class ShuttleChains(
    private val fps: Double,
    width: Int = 1920,
    /** Points a chain needs to count: 8 at 240 fps (a thirtieth of a second), never fewer than 5. */
    private val minPoints: Int = max(5, (8 * fps / 240.0).toInt()),
    private val maxGap: Int = 3,
    /**
     * The video was filmed at 60 fps or less, so the shuttle is a blurred streak and flights are judged
     * by plain rules. Not for the live preview or a 240 fps clip looked at sparsely: their pictures are
     * sharp, and the fitted score suits them.
     */
    private val streaks: Boolean = false,
    /** The flight score's weights: the ones fitted on labelled clips, or a hall's refit of them ([FlightModel.refit]). */
    private val model: FlightModel = FlightModel.BASE,
    /**
     * For [streaks]: a model learned from answers about low-rate videos, used instead of the plain
     * rules once it has been shown to beat them; null keeps the rules.
     */
    private val lowRateModel: FlightModel? = null,
    /**
     * Also take a path that flies like a shuttle by the plain rules (long enough, on a smooth curve,
     * fast, not as red as a racket or shoe trim) when the score turns it down. The score was fitted
     * on clips from one view and lens; from another view the same shuttle looks different and scores
     * far below the line while its flight is plainly a shuttle's. For live play, where a missed flight
     * loses a shot and its speed; line calls keep to the score alone.
     */
    private val flightRules: Boolean = false,
) {
    private val scale = width / 1920.0
    /** Fastest believable move between frames: well past a 400 km/h smash close to the camera. */
    private val maxStep = 200.0 * scale * 240.0 / fps
    private val gate = 6.0 + 10.0 * scale

    /** A chain this fast, in pixels a frame, was in flight: 300 pixels a second at 1080p and 30 fps. */
    private val stopMinStep = 10.0 * scale * 30.0 / fps

    /** How far a landed shuttle is followed from where it stopped, and for how many frames: as [FlightFit.restIndex] judges a rest. */
    private val restReach = FlightFit.LOW_RATE_REST_PX_PER_STILL_PX * stillPxFor(scale)
    private val restFrames = max(3, (FlightFit.LOW_RATE_REST_S * fps).toInt())

    private class Chain(
        val frames: ArrayList<Int>,
        val u: ArrayList<Double>,
        val v: ArrayList<Double>,
        val area: ArrayList<Int>,
        val yellow: ArrayList<Double>,
        val dark: ArrayList<Double>,
        val luma: ArrayList<Double>,
        val red: ArrayList<Double>,
        val blue: ArrayList<Double>,
        var vu: Double,
        var vv: Double,
    ) {
        fun travelled(): Double {
            var d = 0.0
            for (i in 1 until frames.size) d += hypot(u[i] - u[i - 1], v[i] - v[i - 1])
            return d
        }

        /** Distance from first to last point over the path length: near 1 for a flight, low for a swing that loops. */
        fun straightness(): Double = hypot(u.last() - u.first(), v.last() - v.first()) / max(travelled(), 1e-9)

        /**
         * Typical distance, in pixels, from a smooth curve (cubic in time) fitted to each stretch of
         * [windowFrames] frames. A shuttle between hits bends gradually under gravity and drag, even
         * when it rises and falls back along the same line; a racket swung round a wrist does not.
         */
        fun misfit(windowFrames: Int, cuts: List<Int> = emptyList()): Double {
            var sum = 0.0
            var count = 0
            var s = 0
            var next = 0
            while (s < frames.size) {
                // No stretch crosses a cut: a curve cannot follow a path round a racket hit.
                while (next < cuts.size && cuts[next] <= s) next++
                val stop = if (next < cuts.size) cuts[next] else frames.size
                var e = s
                while (e < stop && frames[e] - frames[s] <= windowFrames) e++
                if (e - s >= 6) {
                    for (axis in 0..1) {
                        val t = DoubleArray(e - s) { (frames[s + it] - frames[s]).toDouble() / windowFrames }
                        val y = DoubleArray(e - s) { if (axis == 0) u[s + it] else v[s + it] }
                        val fit = cubicFit(t, y)
                        for (k in t.indices) {
                            val d = fit[0] + t[k] * (fit[1] + t[k] * (fit[2] + t[k] * fit[3])) - y[k]
                            sum += d * d
                        }
                        count += t.size
                    }
                }
                s = e
            }
            return if (count == 0) Double.POSITIVE_INFINITY else kotlin.math.sqrt(sum / count)
        }

        /**
         * Whether every step, per frame, is close to the one before, as a seed's three points must be:
         * for a path too short for [misfit] to fit a curve through.
         */
        fun steady(scale: Double): Boolean {
            for (i in 2 until frames.size) {
                val a = (frames[i - 1] - frames[i - 2]).toDouble()
                val b = (frames[i] - frames[i - 1]).toDouble()
                val pu = (u[i - 1] - u[i - 2]) / a
                val pv = (v[i - 1] - v[i - 2]) / a
                val qu = (u[i] - u[i - 1]) / b
                val qv = (v[i] - v[i - 1]) / b
                if (hypot(qu - pu, qv - pv) > 0.35 * hypot(qu, qv) + 3.0 * scale) return false
            }
            return true
        }

        fun medianArea(): Double = area.sorted()[area.size / 2].toDouble()
        fun medianYellow(): Double = yellow.sorted()[yellow.size / 2]
        fun medianDark(): Double = dark.sorted()[dark.size / 2]
        fun medianLuma(): Double = luma.sorted()[luma.size / 2]

        /**
         * Index of the point where the shuttle came to rest on the floor ([FlightFit.restIndex]), or null.
         * A rally ends with the shuttle lying there, and the chain keeps following it.
         */
        fun restIndex(stillPx: Double, fps: Double): Int? =
            FlightFit.restIndex(frames.toIntArray(), u.toDoubleArray(), v.toDoubleArray(), fps, stillPx, REST_STEPS)

        /** The first [n] points, as a chain of their own. */
        fun head(n: Int) = Chain(
            ArrayList(frames.subList(0, n)), ArrayList(u.subList(0, n)), ArrayList(v.subList(0, n)), ArrayList(area.subList(0, n)),
            ArrayList(yellow.subList(0, n)), ArrayList(dark.subList(0, n)), ArrayList(luma.subList(0, n)), ArrayList(red.subList(0, n)), ArrayList(blue.subList(0, n)), vu, vv,
        )
        fun medianRed(): Double = red.sorted()[red.size / 2]

        /** A low-rate chain's watch on where it stopped: the spots seen there since, or null when not watching. */
        var landing: ArrayList<Pair<Int, Candidate>>? = null

        /** Over: it landed, or its watch for a landing came to nothing. */
        var ended = false

        /** Adds [p], seen [gap] frames after the last point, and takes its velocity from the step. */
        fun extend(frameIndex: Int, p: Candidate, gap: Int) {
            vu = (p.u - u.last()) / gap
            vv = (p.v - v.last()) / gap
            frames += frameIndex; u += p.u; v += p.v; area += p.area; yellow += p.yellow; dark += p.dark; luma += p.luma; red += p.red; blue += p.blue
        }
    }

    /** Frames in 0.6 s, the stretch the smooth-curve test fits at a time. */
    private val curveWindow = max(6, (0.6 * fps).toInt())

    /** Points each side of a hit in a low-rate chain: a shot lasts at least [HIT_APART_S]. */
    private val hitApart = max(6, (HIT_APART_S * fps).toInt())

    /**
     * How sure a chain is a shuttle in flight rather than a yellow racket frame or a glint on a lit wooden
     * floor, from 0 to 1: a logistic model fitted to 247 tracks labelled by eye in six clips (43 flights).
     * Judged clip by clip on clips it was not fitted to, at [MIN_SCORE] it found 35 of the 43 flights and
     * kept 10 of the 204 others, where the earlier model kept 51. What counts most: the shuttle is less red
     * and brighter than a racket frame or a glint (red 112 to 117 against 123 to 133), then speed, keeping
     * to a smooth curve and a solid yellow spot. Distances are at 1080p and 240 fps; colours full-range.
     */
    private fun flightScore(c: Chain): Double = model.score(features(c))

    /** The nine measurements the flight score weighs, in its order. */
    private fun features(c: Chain): DoubleArray {
        val span = (c.frames.last() - c.frames.first()).coerceAtLeast(1)
        val speed = c.travelled() / span * (fps / 240.0) / scale
        val x = doubleArrayOf(
            ln(speed + 0.5),
            ln(c.medianArea() / (scale * scale) + 1),
            c.straightness(),
            ln(minOf(c.misfit(curveWindow) / scale, 50.0) + 0.5),
            c.medianYellow(),
            c.medianDark(),
            ln(c.travelled() / scale),
            c.medianRed(),
            c.medianLuma(),
        )
        return x
    }

    /** A path the score was unsure about: worth a person's look, and with what the score weighed. */
    class Unsure(
        val frames: IntArray,
        val u: DoubleArray,
        val v: DoubleArray,
        val features: DoubleArray,
        val score: Double,
        /** Median brightness, blueness and redness of its sightings, full range. */
        val colour: Triple<Double, Double, Double>,
        /** For a low-rate video: what the plain rules said, so a learned model can be held to beating them. */
        val rule: Boolean? = null,
    )

    /**
     * Paths long enough to be flights whose score sat near the line ([lo] to [hi]): the ones a quick
     * Shuttle or Not-shuttle answer teaches the most. Only for the score; the low-rate rules have none.
     */
    fun unsure(lo: Double = 0.15, hi: Double = 0.6): List<Unsure> = (done + live.filter { it.frames.size >= minPoints })
        .mapNotNull { c -> flying(c)?.takeIf { it.frames.last() - it.frames.first() >= MIN_FLIGHT_S * fps && it.travelled() / scale >= MIN_TRAVEL } }
        .mapNotNull { f ->
            val x = features(f)
            val sc = model.score(x)
            if (sc < lo || sc > hi) null
            else Unsure(f.frames.toIntArray(), f.u.toDoubleArray(), f.v.toDoubleArray(), x, sc, Triple(f.medianLuma(), f.blue.sorted()[f.blue.size / 2], f.medianRed()))
        }

    /**
     * For [streaks] videos, where there is no score to be unsure about: every path long enough to be a
     * flight, with what the plain rules said of it. Low-rate learning answers these.
     */
    fun lowRateCandidates(): List<Unsure> = (done + live.filter { it.frames.size >= minPoints })
        .mapNotNull { c -> flying(c)?.takeIf { it.frames.last() - it.frames.first() >= MIN_FLIGHT_S * fps && it.travelled() / scale >= MIN_TRAVEL } }
        .map { f ->
            Unsure(
                f.frames.toIntArray(), f.u.toDoubleArray(), f.v.toDoubleArray(), features(f), 0.5,
                Triple(f.medianLuma(), f.blue.sorted()[f.blue.size / 2], f.medianRed()), lowRateFlight(f),
            )
        }

    /**
     * The colours (full-range brightness, blueness, redness) of every sighting in flights the score is
     * sure of: what a shuttle looks like in this hall, for [HallTuning] to learn from.
     */
    fun sureColours(minScore: Double = 0.8): List<List<Triple<Double, Double, Double>>> =
        (done + live.filter { it.frames.size >= minPoints }).mapNotNull { c -> flying(c) }
            .filter { it.travelled() / scale >= MIN_TRAVEL && flightScore(it) >= minScore }
            .map { f -> f.luma.indices.map { Triple(f.luma[it], f.blue[it], f.red[it]) } }

    /** Movement under this between frames is a shuttle at rest: a pixel at 1080p, as FlightFit.splitAtLanding. */
    private val stillPx = stillPxFor(scale)

    /**
     * The flying part of a chain: up to where the shuttle came to rest. Judged on its own, because a
     * second of a shuttle lying on the floor would make the flight that ended the rally look slow and short.
     */
    private fun flying(c: Chain): Chain? {
        val rest = c.restIndex(stillPx, fps) ?: return c
        return if (rest + 1 >= minPoints) c.head(rest + 1) else null
    }

    private fun flightLike(c: Chain): Boolean {
        val f = flying(c) ?: return false
        // A shuttle crosses a good part of the picture between hits, and stays in view for a while;
        // a short dart is a racket or a glint, and shine on a polished floor makes many brief hops.
        // Of 43 labelled flights only a 0.04 s scrap was shorter than MIN_FLIGHT_S.
        if (f.frames.last() - f.frames.first() < MIN_FLIGHT_S * fps) return false
        // Up and out through the top of the picture just after the racket: in view only a moment and
        // a short way, however long the flight, so the rules ask less of it. Glints and shine do not
        // climb steadily out of the picture.
        val cut = PictureEdge.leavesTop(f.v, scale)
        val travel = f.travelled() / scale
        if (travel < if (cut) MIN_TRAVEL_CUT else MIN_TRAVEL) {
            // A lob falling far away, or a net shot, seen through a wide lens: a whole flight in under
            // 150 pixels. It stays in view a good while on a steady path, which a glint or a racket's
            // dart does not, so the score alone judges it.
            val slow = !streaks && travel >= MIN_TRAVEL_SLOW && f.frames.last() - f.frames.first() >= SLOW_MIN_S * fps
            return slow && flightScore(f) >= MIN_SCORE
        }
        return when {
            !streaks -> flightScore(f) >= MIN_SCORE || (flightRules && f.medianRed() <= RULES_MAX_RED && lowRateFlight(f, if (cut) MIN_FLIGHT_S else LOW_RATE_MIN_S))
            lowRateModel != null -> lowRateModel.score(features(f)) >= FlightModel.LOW_RATE_THRESHOLD
            else -> lowRateFlight(f)
        }
    }

    /**
     * In a video filmed at 60 fps or less the shuttle is a blurred streak, bigger and paler than in the 240 fps tripod
     * clips the score was fitted on, and it scores near zero. There a flight is judged by plain rules:
     * in view long enough, on a smooth curve, fast, and not as red as the yellow trim on shoes (red 128
     * to 130 against 115 to 122 for shuttles in a 30 fps phone clip). Mirrors courtcmd/yellow.py.
     */
    private fun lowRateFlight(f: Chain, minS: Double = LOW_RATE_MIN_S): Boolean {
        // Too few sightings to fit a curve through, which only a flight cut short by the picture's edge is let have.
        val smooth = if (f.frames.size < CURVE_MIN_POINTS) f.steady(scale) else null
        val dur = (f.frames.last() - f.frames.first()) / fps
        // A chain often follows the shuttle through a hit and on; judged as one curve, the corner at the
        // racket would throw out the very rallies it followed best. Only a turn with a shot's worth of
        // path each side counts: shine and a swinging racket wiggle far oftener.
        val hits = Turns.at(f.frames.toIntArray(), f.u.toDoubleArray(), f.v.toDoubleArray(), HIT_TURN_DEG, minApart = hitApart)
            .filter { f.frames.size - it >= hitApart }
        return dur >= minS &&
            (smooth ?: (f.misfit(curveWindow, hits) / scale <= LOW_RATE_MAX_MISFIT)) &&
            f.travelled() / scale / dur >= LOW_RATE_MIN_SPEED &&
            f.medianRed() <= LOW_RATE_MAX_RED
    }

    private companion object {
        const val MIN_TRAVEL = 150.0
        // A rise of 112 px to the top edge in five looks after a clear on 24 Nov.
        const val MIN_TRAVEL_CUT = 80.0
        // Slow far lobs and net shots through the wide lens on 8 Dec crossed 84 to 112 pixels in 0.3 to 0.6 s.
        const val MIN_TRAVEL_SLOW = 70.0
        const val SLOW_MIN_S = 0.25
        // The fewest sightings [Chain.misfit] fits a curve through.
        const val CURVE_MIN_POINTS = 6
        const val MIN_FLIGHT_S = 0.1
        const val LOW_RATE_MIN_S = 0.2
        const val LOW_RATE_MAX_MISFIT = 6.0
        const val LOW_RATE_MIN_SPEED = 300.0
        const val LOW_RATE_MAX_RED = 125.0
        // For [flightRules] on sharp live pictures: shuttles measured 117 to 122.7 in wide-lens hall clips,
        // yellow shoe trim 124.6, so the low-rate limit of 125 lets shoes through.
        const val RULES_MAX_RED = 123.0
        // As RallyStory splits shots at.
        private const val HIT_TURN_DEG = 60.0
        const val HIT_APART_S = 0.3

        private fun stillPxFor(scale: Double) = max(0.5, 1.0 * scale)
        const val REST_STEPS = 4
        const val MIN_SCORE = FlightModel.THRESHOLD
    }

    private val live = ArrayList<Chain>()
    private val done = ArrayList<Chain>()
    /** The last few frames' detections, for starting new chains: frame index and points. */
    private val recent = ArrayDeque<Pair<Int, List<Candidate>>>()
    private var lastIndex = -1

    fun add(frameIndex: Int, candidates: List<Candidate>) {
        require(frameIndex > lastIndex) { "Frames must arrive in increasing order" }
        lastIndex = frameIndex
        val used = BooleanArray(candidates.size)
        for (c in live) {
            val gap = frameIndex - c.frames.last()
            // Past this a chain still here is watching where it stopped, not flying on.
            if (gap > maxGap) continue
            val pu = c.u.last() + c.vu * gap
            val pv = c.v.last() + c.vv * gap
            var best = -1
            var bestD = gate + 0.5 * hypot(c.vu, c.vv) * gap
            for ((j, p) in candidates.withIndex()) {
                if (used[j]) continue
                val d = hypot(p.u - pu, p.v - pv)
                if (d < bestD) { best = j; bestD = d }
            }
            if (best >= 0) {
                used[best] = true
                c.extend(frameIndex, candidates[best], gap)
                c.landing = null
            } else if (streaks && gap == 1 && c.landing == null && hypot(c.vu, c.vv) >= stopMinStep) {
                c.landing = ArrayList()
            }
        }
        // In a low-rate video a shuttle hitting the floor stops dead between two frames, well short of
        // where it was heading, and may roll a little. A fast chain that found nothing ahead watches
        // the spot by where it was last seen, after every chain has had its chance at what lies ahead;
        // only a spot that stays there for a rest's length is taken as its landing. Watching neither takes
        // a spot from anyone nor minds who else has it: after a hit the next shot starts right there.
        for (c in live) {
            val watch = c.landing ?: continue
            if (c.frames.last() == frameIndex) continue
            val (au, av) = watch.firstOrNull()?.second?.let { it.u to it.v } ?: (c.u.last() to c.v.last())
            val reach = if (watch.isEmpty()) gate + 0.5 * hypot(c.vu, c.vv) else restReach
            var best = -1
            var bestD = reach
            for ((j, p) in candidates.withIndex()) {
                val d = hypot(p.u - au, p.v - av)
                if (d < bestD) { best = j; bestD = d }
            }
            if (best >= 0) watch += frameIndex to candidates[best]
            val since = frameIndex - c.frames.last()
            if (watch.isEmpty() && since > maxGap) c.landing = null
            if (since >= restFrames) {
                // Seen there in at least half the frames: it landed. Either way the chain is over.
                if (watch.size >= restFrames / 2) {
                    c.vu = 0.0; c.vv = 0.0
                    for ((f, p) in watch) c.extend(f, p, 1)
                    c.vu = 0.0; c.vv = 0.0
                }
                c.landing = null
                c.ended = true
            }
        }
        val iter = live.iterator()
        while (iter.hasNext()) {
            val c = iter.next()
            if (c.ended || (c.landing == null && frameIndex - c.frames.last() > maxGap)) {
                if (c.frames.size >= minPoints) done += c
                iter.remove()
            }
        }
        for ((j, p) in candidates.withIndex()) {
            if (used[j]) continue
            seed(frameIndex, p)?.let { live += it; used[j] = true }
        }
        recent.addLast(frameIndex to candidates)
        while (recent.size > 4) recent.removeFirst()
    }

    /**
     * A new chain ending at [p] when a steady line of earlier detections leads to it. The earlier
     * pictures may be up to [maxGap] apart, as far as a chain may already skip: a hot phone looks live
     * at only every third picture, and with seeds limited to two apart it would start no flight at all.
     */
    private fun seed(index: Int, p: Candidate): Chain? {
        for (k1 in 1..maxOf(2, maxGap)) {
            val q1 = recent.lastOrNull { it.first == index - k1 }?.second ?: continue
            for (q in q1) {
                val v1u = (p.u - q.u) / k1
                val v1v = (p.v - q.v) / k1
                val s = hypot(v1u, v1v)
                if (s < 1.0 || s > maxStep) continue
                for (k2 in 1..maxOf(2, maxGap)) {
                    val q2 = recent.lastOrNull { it.first == index - k1 - k2 }?.second ?: continue
                    for (r in q2) {
                        val v0u = (q.u - r.u) / k2
                        val v0v = (q.v - r.v) / k2
                        if (hypot(v1u - v0u, v1v - v0v) <= 0.35 * s + 2.0) {
                            return Chain(
                                arrayListOf(index - k1 - k2, index - k1, index),
                                arrayListOf(r.u, q.u, p.u), arrayListOf(r.v, q.v, p.v), arrayListOf(r.area, q.area, p.area),
                                arrayListOf(r.yellow, q.yellow, p.yellow), arrayListOf(r.dark, q.dark, p.dark),
                                arrayListOf(r.luma, q.luma, p.luma), arrayListOf(r.red, q.red, p.red), arrayListOf(r.blue, q.blue, p.blue), v1u, v1v,
                            )
                        }
                    }
                }
            }
        }
        return null
    }

    /** Drops finished chains that ended before [frameIndex], so a live match does not keep every chain since the first serve. */
    fun forget(frameIndex: Int) {
        done.removeAll { it.frames.last() < frameIndex }
    }

    /** Every flight-like chain, in the order they started: the shots of a clip, for following without a court. */
    fun flights(): List<ShuttleTrack> =
        (done + live.filter { it.frames.size >= minPoints }).filter(::flightLike).sortedBy { it.frames.first() }
            .map { ShuttleTrack(it.frames.toIntArray(), it.u.toDoubleArray(), it.v.toDoubleArray(), fps) }

    /**
     * The flight a line call is about: the latest flight-like chain that ended with the shuttle at rest
     * on the floor, whole, so the landing can be found in it; failing that, the one that travelled
     * furthest. Empty when there is no flight.
     */
    fun track(): ShuttleTrack {
        val all = (done + live.filter { it.frames.size >= minPoints }).filter(::flightLike)
        val landed = all.mapNotNull { c -> c.restIndex(stillPx, fps)?.let { c to c.frames[it] } }
        val best = landed.maxByOrNull { it.second }?.first ?: all.maxByOrNull { it.travelled() }
            ?: return ShuttleTrack(IntArray(0), DoubleArray(0), DoubleArray(0), fps)
        return ShuttleTrack(best.frames.toIntArray(), best.u.toDoubleArray(), best.v.toDoubleArray(), fps)
    }
}

/** Least-squares cubic through (t, y): coefficients from the constant up. */
internal fun cubicFit(t: DoubleArray, y: DoubleArray): DoubleArray {
    val a = Array(4) { DoubleArray(4) }
    val b = DoubleArray(4)
    for (k in t.indices) {
        val p = doubleArrayOf(1.0, t[k], t[k] * t[k], t[k] * t[k] * t[k])
        for (i in 0..3) {
            b[i] += p[i] * y[k]
            for (j in 0..3) a[i][j] += p[i] * p[j]
        }
    }
    // Gaussian elimination with partial pivoting; a tiny ridge keeps short stretches solvable.
    for (i in 0..3) a[i][i] += 1e-9
    for (col in 0..3) {
        val piv = (col..3).maxBy { kotlin.math.abs(a[it][col]) }
        a[col] = a[piv].also { a[piv] = a[col] }
        b[col] = b[piv].also { b[piv] = b[col] }
        for (r in col + 1..3) {
            val f = a[r][col] / a[col][col]
            for (c in col..3) a[r][c] -= f * a[col][c]
            b[r] -= f * b[col]
        }
    }
    val x = DoubleArray(4)
    for (i in 3 downTo 0) x[i] = (b[i] - (i + 1..3).sumOf { a[i][it] * x[it] }) / a[i][i]
    return x
}

/**
 * The flight score: a logistic model on nine measurements of a path, each standardised by [MEAN] and
 * [SD] from the labelled clips. [BASE] was fitted on 2334 paths labelled in 15 clips (86 flights),
 * misty 120 fps corner views among them: the first fit, on clear 240 fps tripod clips only, turned
 * down most flights in a misty hall as too slow and too pale. Judged clip by clip on clips it was not
 * fitted to, at [THRESHOLD] it found 78 of the 86 flights and kept 38 of 2248 other paths, where the
 * first fit found 64 and kept 176. A hall can refit it from a person's answers ([refit]); the
 * standardising stays fixed.
 */
data class FlightModel(val weights: DoubleArray, val bias: Double) {
    fun score(x: DoubleArray): Double {
        var z = bias
        for (k in x.indices) z += weights[k] * (x[k] - MEAN[k]) / SD[k]
        return 1 / (1 + exp(-z))
    }

    companion object {
        // log speed, log spot size, straightness, log curve misfit, yellow density, dark share, log travel,
        // red (Cr), brightness (Y).
        val MEAN = doubleArrayOf(1.7535, 3.6805, 0.7071, 2.0338, 0.2148, 0.0862, 5.8724, 124.8161, 182.6298)
        val SD = doubleArrayOf(0.7612, 0.8679, 0.2911, 1.0074, 0.1520, 0.1492, 0.5985, 8.8754, 20.9641)
        val BASE = FlightModel(
            doubleArrayOf(0.0040, 0.2766, 0.4838, -0.5180, 0.4629, -0.3451, 0.0425, -2.3216, 1.2430),
            -4.0402,
        )

        /** Which [BASE] a hall's refit was made from: a refit of an older one is dropped, not mixed with this. */
        const val BASE_VERSION = 2

        /** "Shuttle" answers a refit needs before it is worth trusting over the fitted weights. */
        const val MIN_EACH = 5

        /**
         * "Not a shuttle" answers a refit needs. People mostly answer yes: in the hall used on 8 Dec
         * 37 of 40 answers were yes, so asking for five of each kind meant no refit ever ran, while one
         * fitted to those 40 got 39 right against the fitted score's 28. Few no answers are made safe by
         * [refit] refusing any refit that lets through a "no" the old score turned down.
         */
        const val MIN_NOT = 2

        // How strongly a refit is held to the fitted weights: few answers move them a little, many more.
        private const val PULL = 2.0
        private const val STEPS = 2000
        private const val RATE = 0.05

        /**
         * Weights refitted from answers ([labels]: features and true for a shuttle), starting at [from]
         * and held near it, so a handful of answers nudges the score for this hall rather than replacing
         * it. Null when there are too few answers ([MIN_EACH] yes, [MIN_NOT] no), when the refit does not
         * get the answers right more often than [from] does, or when it lets through a "no" that [from]
         * turned down: then the score is left as it is.
         */
        fun refit(labels: List<Pair<DoubleArray, Boolean>>, from: FlightModel = BASE, judge: List<Pair<DoubleArray, Boolean>> = labels): FlightModel? {
            if (labels.count { it.second } < MIN_EACH || labels.count { !it.second } < MIN_NOT) return null
            val refit = train(labels, from)
            // Judged on [judge]: a person's answers when there are enough, so answers the phone gave
            // itself can widen what is learned but never be the only proof that it helped.
            fun right(m: FlightModel) = judge.count { (x, shuttle) -> (m.score(x) >= THRESHOLD) == shuttle }
            // With mostly yes answers, letting everything through would score well: a refit that newly
            // accepts something a person called "not a shuttle" is refused however many yeses it gains.
            val letsInANo = judge.any { (x, shuttle) -> !shuttle && from.score(x) < THRESHOLD && refit.score(x) >= THRESHOLD }
            return refit.takeIf { !letsInANo && right(it) > right(from) }
        }

        /** The score a path needs to count as a flight: where the blind test above kept most flights for few false ones. */
        const val THRESHOLD = 0.25

        /** A low-rate model, learned from nothing but answers, needs an even chance. */
        const val LOW_RATE_THRESHOLD = 0.5

        /** The starting point for a low-rate model: no opinion, every weight nil. */
        val NONE = FlightModel(DoubleArray(9), 0.0)

        /**
         * Weights fitted to [labels], starting at [from] and held near it: the step [refit] takes before
         * deciding whether to keep it. For a low-rate model [from] is [NONE], so few answers move it little.
         */
        fun train(labels: List<Pair<DoubleArray, Boolean>>, from: FlightModel): FlightModel {
            val n = labels.size
            if (n == 0) return from
            val xs = labels.map { (x, _) -> DoubleArray(x.size) { (x[it] - MEAN[it]) / SD[it] } }
            val w = from.weights.copyOf()
            var b = from.bias
            repeat(STEPS) {
                val gw = DoubleArray(w.size)
                var gb = 0.0
                for (i in 0 until n) {
                    var z = b
                    for (k in w.indices) z += w[k] * xs[i][k]
                    val err = 1 / (1 + exp(-z)) - if (labels[i].second) 1.0 else 0.0
                    for (k in w.indices) gw[k] += err * xs[i][k] / n
                    gb += err / n
                }
                for (k in w.indices) w[k] -= RATE * (gw[k] + PULL * (w[k] - from.weights[k]) / n)
                b -= RATE * (gb + PULL * (b - from.bias) / n)
            }
            return FlightModel(w, b)
        }
    }

    override fun equals(other: Any?) = other is FlightModel && weights.contentEquals(other.weights) && bias == other.bias
    override fun hashCode() = weights.contentHashCode() * 31 + bias.hashCode()
}
