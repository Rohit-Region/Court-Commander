package com.courtcommander.court

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Finds the court in an upright picture of it, with no taps: the four outer
 * corners in [Sport.outline] order (near left, near right, far right, far left;
 * from beside the court "near" is the baseline at the picture's left), settled
 * onto the lines by [CourtRefine]. Corners may lie outside the picture when the
 * view is too narrow for them. [findTurned] takes a frame stored turned,
 * as a phone standing upright records it.
 *
 * 1. Painted lines are thin and brighter than the floor on both sides; an edge
 *    (the end of the floor, a wall) is brighter on one side only and is left out.
 * 2. Straight lines through those pixels are found by voting (a Hough
 *    transform) and split into lines across the picture and lines running into it.
 * 3. Every pair of across lines and pair of running lines is tried as every pair
 *    of court lines it could be (baseline, service lines, sidelines), and the
 *    court that pairing implies is drawn over the picture. The one whose drawn
 *    lines land on the most painted line wins. From behind a baseline the across
 *    lines cross the court; from beside it they are the sidelines, so both
 *    readings are tried.
 *
 * Returns null when no court explains the lines well.
 */
object CourtFinder {
    /** Working width: court lines stay a pixel or two wide, and the search stays fast. */
    private const val WORK_WIDTH = 640

    /** The least contrast (0..255) paint may have, whatever the picture: a dim hall still has lines. */
    private const val LINE_CONTRAST = 14

    /** Lines within this angle of level run across the court, in an upright picture. */
    private const val ACROSS_DEG = 25.0

    /** Strongest lines kept of each kind. */
    private const val CANDIDATES = 9

    /** Share of the drawn court that must land on paint to be believed. */
    const val MIN_SCORE = 0.55

    /** [MIN_SCORE] for a court read with the sidelines running across the picture. */
    private const val MIN_SCORE_BESIDE = 0.7

    /** The found corners in full-size pixels, and how much of the drawn court landed on paint. */
    class Found(val corners: List<Pixel>, val score: Double)

    /**
     * [find] on a frame that must be turned [degrees] clockwise to stand upright (0, 90, 180 or 270,
     * the way a video's rotation tag reads); corners come back in the stored frame's pixels.
     */
    fun findTurned(width: Int, height: Int, pixels: ByteArray, degrees: Int, sport: Sport = Sport.BADMINTON): Found? {
        val turn = ((degrees % 360) + 360) % 360
        if (turn == 0) return find(width, height, pixels, sport)
        val sideways = turn % 180 != 0
        val uw = if (sideways) height else width
        val uh = if (sideways) width else height
        val upright = ByteArray(uw * uh)
        for (v in 0 until height) for (u in 0 until width) {
            val (x, y) = when (turn) {
                90 -> (height - 1 - v) to u
                180 -> (width - 1 - u) to (height - 1 - v)
                else -> v to (width - 1 - u)
            }
            upright[y * uw + x] = pixels[v * width + u]
        }
        val found = find(uw, uh, upright, sport) ?: return null
        return Found(found.corners.map { (x, y) ->
            when (turn) {
                90 -> Pixel(y, height - 1 - x)
                180 -> Pixel(width - 1 - x, height - 1 - y)
                else -> Pixel(width - 1 - y, x)
            }
        }, found.score)
    }

    private operator fun Pixel.component1() = u
    private operator fun Pixel.component2() = v

    fun find(width: Int, height: Int, pixels: ByteArray, sport: Sport = Sport.BADMINTON): Found? {
        require(pixels.size == width * height) { "pixels must be width * height bytes" }
        val step = max(1, (width + WORK_WIDTH - 1) / WORK_WIDTH)
        val w = width / step
        val h = height / step
        val img = shrink(width, pixels, w, h, step)
        val paint = paintMask(img, w, h)
        val near = dilate(paint, w, h)

        val lines = houghLines(paint, w, h)
        // Upright, the lines across the court run roughly level; the sidelines and centre line slope
        // towards a vanishing point, each at its own angle.
        // A real hall has more level lines than a court: the net's tape and cord, the foot of a wall.
        val strongest = lines.take(4 * CANDIDATES)
        val across = strongest.filter { abs(it.tiltDeg()) <= ACROSS_DEG }.take(CANDIDATES + 3)
        val running = strongest.filter { abs(it.tiltDeg()) > ACROSS_DEG && abs(it.tiltDeg()) < 88.0 }.take(CANDIDATES)
        val crossing = lines.filter(::crossesFromBeside).take(CANDIDATES)

        // Court lines as single positions: y of each line across the court, x of each running its length.
        val ys = sport.lines.filter { it.x1 - it.x0 > sport.width * 0.9 }.map { (it.y0 + it.y1) / 2 }.sorted()
        val xs = sport.lines.filter { it.y1 - it.y0 > sport.length * 0.9 }.map { (it.x0 + it.x1) / 2 }.sorted()
        val samples = courtSamples(sport)

        val nearFirst = across.sortedByDescending { it.vAt(w / 2.0) } // lowest in the picture first
        val behind = search(nearFirst, running.sortedBy { it.uAt(h.toDouble()) }, ys, xs, false, samples, sport, near, w, h)
        // Beside the court the roles swap: the sidelines run level and the baselines and service lines
        // run into the picture. The near sideline gets the larger x so the corners go round the court
        // the same way as from behind it.
        val beside = search(nearFirst, crossing.sortedBy { it.uAt(h.toDouble()) }, xs.reversed(), ys, true, samples, sport, near, w, h)

        // Landing on paint is not enough: a smaller court inside the real one (the service boxes)
        // lands on paint too. The real court also accounts for the most paint in the picture.
        val totalPaint = paint.count { it }.coerceAtLeast(1)
        fun ranked(cs: List<Candidate>, least: Double) = cs.filter { it.score >= least }
            .map { c -> c to c.score * explained(c.hm, sport, paint, w, h) / totalPaint }
            .sortedByDescending { it.second }
        fun full(c: Candidate) = c.corners.map { Pixel(it.first * step + step / 2.0, it.second * step + step / 2.0) }
        // Reading the picture both ways gives a hall's other lines (the next court, the strip between
        // courts, wall panelling) twice the chances to pass for a court. The sideways reading must land
        // more of its lines on paint, and on a court a phone could have seen.
        val bestBeside = ranked(beside, MIN_SCORE_BESIDE).firstOrNull { (c, _) -> seenByAPhone(full(c), width, height, sport) }
        val bestBehind = ranked(behind, MIN_SCORE).firstOrNull()
        val best = listOfNotNull(bestBehind, bestBeside).maxByOrNull { it.second }?.first ?: return null
        val found = Found(full(best), best.score)
        // Settle onto the lines at full size; a refinement that wanders keeps the found corners.
        val refined = CourtRefine.refineCorners(width, height, pixels, found.corners, sport, System.nanoTime() + 10_000_000_000L)
        return Found(refined, found.score)
    }

    /**
     * Whether a phone could have taken this court: some lens from ultra-wide to 2x zoom gives a camera
     * pose that puts the corners back within [MAX_POSE_ERROR] of the picture's width. The lens is
     * swept rather than measured from the corners, since from level with the net that measurement
     * has nothing to go on.
     */
    private fun seenByAPhone(corners: List<Pixel>, width: Int, height: Int, sport: Sport): Boolean =
        PHONE_FOCALS.any { f ->
            val labelled = runCatching { CornerLabels.label(corners, width, height, focalPx = f * width, sport = sport) }.getOrNull()
            labelled != null && labelled.errorPx < MAX_POSE_ERROR * width
        }

    /** Focal lengths per picture width, 0.4 (ultra-wide) to 2.0 (2x zoom), each 7% longer than the last. */
    private val PHONE_FOCALS = generateSequence(0.4) { it * 1.07 }.takeWhile { it <= 2.0 }.toList()

    /** Worst corner miss (root mean square), per picture width, of a pose a real camera could have. */
    private const val MAX_POSE_ERROR = 0.01

    /** A court the search kept: its floor-to-picture map, corners in working pixels, and share on paint. */
    private class Candidate(val hm: Mat3, val corners: List<Pair<Double, Double>>, val score: Double)

    /** Courts kept from the search for the second, slower test. */
    private const val SHORTLIST = 300

    /**
     * The courts that land best on paint, best first, with [level] lines (nearest first) as the court
     * lines at [levelAt] and [running] lines (left first) as those at [runningAt]. [sideways] says the
     * level lines are sidelines (positions in x) and the running ones cross the court (positions in y);
     * otherwise the other way round. Corners come in [Sport.outline] order: from beside the court the
     * near corners are those at the left end, as a player standing there names them.
     */
    private fun search(
        level: List<Line>,
        running: List<Line>,
        levelAt: List<Double>,
        runningAt: List<Double>,
        sideways: Boolean,
        samples: List<Pair<Double, Double>>,
        sport: Sport,
        near: BooleanArray,
        w: Int,
        h: Int,
    ): List<Candidate> {
        if (level.size < 2 || running.size < 2) return emptyList()
        val outline = sport.outline
        val floor = { l: Double, r: Double -> if (sideways) l to r else r to l }
        val kept = java.util.PriorityQueue<Candidate>(compareBy { it.score })
        for (a in level.indices) for (b in a + 1 until level.size) {
            for (c in running.indices) for (d in c + 1 until running.size) {
                val pNearLeft = level[a].meet(running[c]) ?: continue
                val pNearRight = level[a].meet(running[d]) ?: continue
                val pFarRight = level[b].meet(running[d]) ?: continue
                val pFarLeft = level[b].meet(running[c]) ?: continue
                for (i in levelAt.indices) for (j in i + 1 until levelAt.size) for (k in runningAt.indices) for (l in k + 1 until runningAt.size) {
                    val hm = runCatching {
                        homography(
                            listOf(
                                floor(levelAt[i], runningAt[k]), floor(levelAt[i], runningAt[l]),
                                floor(levelAt[j], runningAt[l]), floor(levelAt[j], runningAt[k]),
                            ),
                            listOf(pNearLeft, pNearRight, pFarRight, pFarLeft),
                        )
                    }.getOrNull() ?: continue
                    val corners = outline.map { (x, y) -> apply(hm, x, y) ?: return@map null }
                    if (corners.any { it == null }) continue
                    @Suppress("UNCHECKED_CAST")
                    val cs = corners as List<Pair<Double, Double>>
                    if (!nearby(cs, w, h) || !convex(cs) || area(cs) < 0.04 * w * h || shortestSide(cs) < MIN_SIDE * max(w, h)) continue
                    val score = score(hm, samples, near, w, h)
                    if (kept.size < SHORTLIST) kept += Candidate(hm, cs, score)
                    else if (score > kept.peek().score) { kept.poll(); kept += Candidate(hm, cs, score) }
                }
            }
        }
        return kept.sortedByDescending { it.score }
    }

    /** Paint pixels lying on the court's lines as [hm] draws them: how much of the picture this court accounts for. */
    private fun explained(hm: Mat3, sport: Sport, paint: BooleanArray, w: Int, h: Int): Int {
        val covered = BooleanArray(w * h)
        for (r in sport.lines) {
            val vertical = r.x1 - r.x0 < r.y1 - r.y0
            val x0 = if (vertical) (r.x0 + r.x1) / 2 else r.x0
            val x1 = if (vertical) (r.x0 + r.x1) / 2 else r.x1
            val y0 = if (vertical) r.y0 else (r.y0 + r.y1) / 2
            val y1 = if (vertical) r.y1 else (r.y0 + r.y1) / 2
            val n = max(2, (hypot(x1 - x0, y1 - y0) / 0.02).toInt())
            for (k in 0..n) {
                val p = apply(hm, x0 + (x1 - x0) * k / n, y0 + (y1 - y0) * k / n) ?: continue
                val cu = p.first.roundToInt()
                val cv = p.second.roundToInt()
                for (dv in -1..1) for (du in -1..1) {
                    val u = cu + du
                    val v = cv + dv
                    if (u in 0 until w && v in 0 until h) covered[v * w + u] = true
                }
            }
        }
        var n = 0
        for (i in paint.indices) if (paint[i] && covered[i]) n++
        return n
    }

    /** A straight line u cos(t) + v sin(t) = r in working pixels, with its share of the votes. */
    private class Line(val theta: Double, val rho: Double, val votes: Int) {
        /** Degrees from horizontal, -90..90. */
        fun tiltDeg(): Double {
            val deg = Math.toDegrees(theta) - 90.0
            return when {
                deg > 90 -> deg - 180
                deg < -90 -> deg + 180
                else -> deg
            }
        }

        fun vAt(u: Double): Double = if (abs(sin(theta)) < 1e-9) Double.NaN else (rho - u * cos(theta)) / sin(theta)
        fun uAt(v: Double): Double = if (abs(cos(theta)) < 1e-9) Double.NaN else (rho - v * sin(theta)) / cos(theta)

        fun meet(o: Line): Pair<Double, Double>? {
            val det = cos(theta) * sin(o.theta) - sin(theta) * cos(o.theta)
            if (abs(det) < 1e-6) return null
            val u = (rho * sin(o.theta) - o.rho * sin(theta)) / det
            val v = (cos(theta) * o.rho - cos(o.theta) * rho) / det
            return u to v
        }
    }

    private fun shrink(width: Int, px: ByteArray, w: Int, h: Int, step: Int): IntArray {
        if (step == 1) return IntArray(w * h) { px[it].toInt() and 0xFF }
        val out = IntArray(w * h)
        val n = step * step
        for (y in 0 until h) for (x in 0 until w) {
            var sum = 0
            for (dy in 0 until step) {
                val row = (y * step + dy) * width + x * step
                for (dx in 0 until step) sum += px[row + dx].toInt() and 0xFF
            }
            out[y * w + x] = sum / n
        }
        return out
    }

    /**
     * Paint: brighter than both neighbours a few pixels away, across the line in either direction.
     * Two distances cover lines from one to a few pixels wide. The threshold follows the picture:
     * a share of its strongest line contrast, so wood grain and plank edges on a real floor, faint
     * next to white paint, stay out.
     */
    internal fun paintMask(img: IntArray, w: Int, h: Int): BooleanArray {
        val response = IntArray(w * h)
        val histogram = IntArray(256)
        for (y in 4 until h - 4) for (x in 4 until w - 4) {
            val c = img[y * w + x]
            var best = 0
            for (d in intArrayOf(2, 4)) {
                val across = min(c - img[y * w + x - d], c - img[y * w + x + d])
                val along = min(c - img[(y - d) * w + x], c - img[(y + d) * w + x])
                best = max(best, max(across, along))
            }
            response[y * w + x] = best
            histogram[best.coerceIn(0, 255)]++
        }
        // The 99th percentile is the paint's own contrast: court lines cover a few percent of the picture.
        var seen = 0
        var p99 = 255
        val target = 0.99 * (w - 8) * (h - 8)
        for (v in 0..255) {
            seen += histogram[v]
            if (seen >= target) { p99 = v; break }
        }
        val threshold = max(LINE_CONTRAST, (PAINT_SHARE_OF_STRONGEST * p99).toInt())
        return BooleanArray(w * h) { response[it] >= threshold }
    }

    /** Paint must reach this share of the picture's strongest line contrast. */
    private const val PAINT_SHARE_OF_STRONGEST = 0.4

    private fun dilate(m: BooleanArray, w: Int, h: Int): BooleanArray {
        val out = BooleanArray(w * h)
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            if (m[y * w + x] || m[y * w + x - 1] || m[y * w + x + 1] || m[(y - 1) * w + x] || m[(y + 1) * w + x]) out[y * w + x] = true
        }
        return out
    }

    /** The strongest straight lines, strongest first, with near-duplicates of each removed. */
    private fun houghLines(m: BooleanArray, w: Int, h: Int): List<Line> {
        val thetas = 180
        val maxR = hypot(w.toDouble(), h.toDouble()).roundToInt()
        val rBins = 2 * maxR + 1
        val acc = IntArray(thetas * rBins)
        val cs = DoubleArray(thetas) { cos(Math.PI * it / thetas) }
        val sn = DoubleArray(thetas) { sin(Math.PI * it / thetas) }
        for (y in 0 until h) for (x in 0 until w) {
            if (!m[y * w + x]) continue
            for (t in 0 until thetas) {
                val r = (x * cs[t] + y * sn[t]).roundToInt() + maxR
                acc[t * rBins + r]++
            }
        }
        val minVotes = max(20, min(w, h) / 8)
        val peaks = ArrayList<Line>()
        var crossing = 0
        val order = acc.indices.filter { acc[it] >= minVotes }.sortedByDescending { acc[it] }
        for (idx in order) {
            val t = idx / rBins
            val r = idx % rBins - maxR
            val theta = Math.PI * t / thetas
            // Within a few degrees and pixels of a stronger line: the same painted line, not another.
            if (peaks.any { p -> angleGapDeg(p.theta, theta) < 3.0 && abs(sameSideRho(p, theta, r.toDouble())) < 6.0 }) continue
            peaks += Line(theta, r.toDouble(), acc[idx])
            if (crossesFromBeside(peaks.last())) crossing++
            if (peaks.size >= 4 * CANDIDATES && crossing >= CANDIDATES || peaks.size >= MAX_LINES) break
        }
        return peaks
    }

    /**
     * A line that could cross the court seen from beside it. Those lines are short there, spanning only
     * the court's width, so a hall's walls and their panelling outvote them; the voting goes on past the
     * strongest lines until enough of them are found. Seen from a tripod's height, one a few metres
     * along the court from the camera already runs nearly level, so only the most nearly level lines
     * are left out. So are lines steeper than [SIDE_STEEPEST_DEG]: wall ribs, posts and door frames
     * stand upright, and a court line only does when it passes right under the camera.
     */
    private fun crossesFromBeside(l: Line) = abs(l.tiltDeg()) > SIDE_SHALLOWEST_DEG && abs(l.tiltDeg()) < SIDE_STEEPEST_DEG

    private const val SIDE_SHALLOWEST_DEG = 8.0
    private const val SIDE_STEEPEST_DEG = 80.0

    /** Most lines taken from the voting, however few of them could cross the court from beside it. */
    private const val MAX_LINES = 20 * CANDIDATES

    private fun angleGapDeg(a: Double, b: Double): Double {
        val d = abs(Math.toDegrees(a - b)) % 180.0
        return min(d, 180.0 - d)
    }

    /** The rho gap between two lines of nearly the same angle, allowing for the wrap at 180 degrees. */
    private fun sameSideRho(p: Line, theta: Double, rho: Double): Double =
        if (abs(Math.toDegrees(p.theta - theta)) > 90) p.rho + rho else p.rho - rho

    private fun apply(hm: Mat3, x: Double, y: Double): Pair<Double, Double>? {
        val q = hm * Vec3(x, y, 1.0)
        if (abs(q.z) < 1e-9 || q.z < 0) return null
        return q.x / q.z to q.y / q.z
    }

    /** Points every 25 cm along the middle of every painted line. */
    private fun courtSamples(sport: Sport): List<Pair<Double, Double>> = sport.lines.flatMap { r ->
        val cx0 = if (r.x1 - r.x0 < r.y1 - r.y0) (r.x0 + r.x1) / 2 else r.x0
        val cx1 = if (r.x1 - r.x0 < r.y1 - r.y0) (r.x0 + r.x1) / 2 else r.x1
        val cy0 = if (r.x1 - r.x0 < r.y1 - r.y0) r.y0 else (r.y0 + r.y1) / 2
        val cy1 = if (r.x1 - r.x0 < r.y1 - r.y0) r.y1 else (r.y0 + r.y1) / 2
        val n = max(2, (hypot(cx1 - cx0, cy1 - cy0) / 0.25).toInt())
        (0..n).map { k -> (cx0 + (cx1 - cx0) * k / n) to (cy0 + (cy1 - cy0) * k / n) }
    }

    /**
     * Share of the court's lines that land on paint, counting only the part of the court inside the
     * picture: a narrow view may leave the near corners out. Courts mostly outside the picture score
     * nothing, so a few stray lines cannot pass for one.
     */
    private fun score(hm: Mat3, samples: List<Pair<Double, Double>>, near: BooleanArray, w: Int, h: Int): Double {
        var hits = 0
        var seen = 0
        for ((x, y) in samples) {
            val p = apply(hm, x, y) ?: return 0.0
            val u = p.first.roundToInt()
            val v = p.second.roundToInt()
            if (u !in 0 until w || v !in 0 until h) continue
            seen++
            if (near[v * w + u]) hits++
        }
        if (seen < MIN_SEEN_SHARE * samples.size) return 0.0
        return hits.toDouble() / seen
    }

    /** Part of the court's lines that must be inside the picture. */
    private const val MIN_SEEN_SHARE = 0.4

    /** Corners may lie outside the picture, but not so far that the court is mostly guesswork. */
    private fun nearby(cs: List<Pair<Double, Double>>, w: Int, h: Int) =
        cs.all { (u, v) -> u in -1.0 * w..2.0 * w && v in -0.5 * h..2.0 * h }

    private fun convex(cs: List<Pair<Double, Double>>): Boolean {
        var sign = 0
        for (i in cs.indices) {
            val (ax, ay) = cs[i]
            val (bx, by) = cs[(i + 1) % cs.size]
            val (cx, cy) = cs[(i + 2) % cs.size]
            val z = (bx - ax) * (cy - by) - (by - ay) * (cx - bx)
            val s = if (z > 0) 1 else if (z < 0) -1 else 0
            if (s == 0) return false
            if (sign == 0) sign = s else if (s != sign) return false
        }
        return true
    }

    /** A court seen from anywhere it can be judged from spans a good part of the picture on every side. */
    private const val MIN_SIDE = 0.08

    private fun shortestSide(cs: List<Pair<Double, Double>>): Double =
        cs.indices.minOf { i -> hypot(cs[i].first - cs[(i + 1) % 4].first, cs[i].second - cs[(i + 1) % 4].second) }

    private fun area(cs: List<Pair<Double, Double>>): Double =
        abs(cs.indices.sumOf { i -> cs[i].first * cs[(i + 1) % cs.size].second - cs[(i + 1) % cs.size].first * cs[i].second }) / 2
}
