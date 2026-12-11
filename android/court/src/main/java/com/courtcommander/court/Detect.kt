package com.courtcommander.court

import kotlin.math.sqrt

/**
 * A bright foreground blob: brightness-weighted centre in pixels and area in pixels. A colour
 * detector also gives how much of a small window round it is the shuttle's yellow ([yellow]) and
 * how much is dark ([dark]): a shuttle is a solid patch of yellow, a racket frame a thin yellow line
 * against dark strings.
 */
data class Candidate(
    val u: Double,
    val v: Double,
    val area: Int,
    val yellow: Double = 0.0,
    val dark: Double = 0.0,
    /** The blob's own brightness and redness, full-range 0..255 (a shuttle is brighter and less red than a racket frame or a glint on wood). */
    val luma: Double = 0.0,
    val red: Double = 0.0,
    /** The blob's blueness, full-range 0..255: low for yellow. Hall tuning learns the shuttle's from it. */
    val blue: Double = 0.0,
)

/**
 * Finds bright foreground blobs against a fixed background, robust to
 * flicker and noise.
 *
 * threads: how many threads (the caller's included) share each frame's work;
 * the answers do not depend on it. videoLuma: frames are the decoder's
 * limited-range luma, read as [GrayFrame.fromVideoLuma] would convert them
 * (the background is grey as usual); same answers, without converting every
 * frame. Holds about 11 bytes per pixel of working buffers (23 MB at 1080p)
 * and reuses them for every frame, so one detector serves a whole clip; it
 * is not thread-safe.
 *
 * Mirrors courtcmd/lighting.py (detect_candidates).
 */
class ShuttleDetector(
    val background: GrayFrame,
    private val minArea: Int = 2,
    private val maxArea: Int = 4000,
    threads: Int = 1,
    videoLuma: Boolean = false,
) {
    private val w = background.width
    private val h = background.height
    private val fg = Foreground(background, threads, videoLuma)
    private val tilesX = fg.tilesX
    private val tilesY = fg.tilesY
    private val blurred = FloatArray(w * h)
    private val mask = ByteArray(w * h)

    /** Runs of neighbouring active tiles per tile row: start and end tile, pairs from runStart[ty]. */
    private val runs = IntArray(tilesY * (tilesX + 1))
    private val runStart = IntArray(tilesY + 1)
    private var stack = IntArray(1024)

    /** Pixel bounds of the area being labelled; a blob reaching an edge of it that is not the frame's is cut. */
    private var wx0 = 0
    private var wx1 = 0
    private var wy0 = 0
    private var wy1 = 0
    private var cut = false

    /** Noise of the last frame passed to [detect], in grey levels after the detection blur. */
    var lastNoise = 0.0
        private set

    /**
     * Candidates in the order OpenCV's connected-components labelling gives
     * them, so the tracker breaks ties the way the Python does.
     */
    fun detect(frame: GrayFrame): List<Candidate> {
        require(frame.width == w && frame.height == h) { "Frame and background differ in size" }
        val noise = fg.measure(frame.pixels)
        lastNoise = noise
        return candidates(frame, fg, noise, 0, tilesY, 0, tilesX)!!
    }

    /**
     * The candidates of [detect] in a window reaching at least radius plus [WINDOW_MARGIN] pixels
     * from (u, v) along each axis, so every candidate within radius of it, in [detect]'s order.
     * The noise still needs the whole frame, but thresholding, blurring and labelling are confined
     * to the window, unless a blob runs out of it.
     */
    fun detectNear(frame: GrayFrame, u: Double, v: Double, radius: Double): List<Candidate> {
        require(frame.width == w && frame.height == h) { "Frame and background differ in size" }
        lastNoise = fg.measure(frame.pixels)
        return near(frame, fg, lastNoise, u, v, radius)
    }

    /** A Foreground on one thread for this background, to measure frames for [near] in parallel. */
    internal fun measurer() = fg.sibling()

    /**
     * The candidates of a frame that [measured] has measured, with the noise it found: [detectNear]'s
     * when a radius is given, else [detect]'s.
     */
    internal fun near(frame: GrayFrame, measured: Foreground, noise: Double, u: Double, v: Double, radius: Double?): List<Candidate> {
        require(frame.width == w && frame.height == h) { "Frame and background differ in size" }
        val whole = { candidates(frame, measured, noise, 0, tilesY, 0, tilesX)!! }
        if (radius == null) return whole()
        val reach = radius + WINDOW_MARGIN
        val x0 = maxOf(0.0, Math.floor(u - reach))
        val x1 = minOf(w.toDouble(), Math.ceil(u + reach) + 1)
        val y0 = maxOf(0.0, Math.floor(v - reach))
        val y1 = minOf(h.toDouble(), Math.ceil(v + reach) + 1)
        // Wholly off the frame: no candidate can be that near.
        if (x0 >= x1 || y0 >= y1) return emptyList()
        val tx0 = x0.toInt() / Foreground.TILE
        val tx1 = (x1.toInt() + Foreground.TILE - 1) / Foreground.TILE
        val ty0 = y0.toInt() / Foreground.TILE
        val ty1 = (y1.toInt() + Foreground.TILE - 1) / Foreground.TILE
        return candidates(frame, measured, noise, ty0, ty1, tx0, tx1) ?: whole()
    }

    /** Thresholds, blurs and labels tile rows ty0 until ty1, tile columns tx0 until tx1, as fg measured the frame; null if a blob is cut. */
    private fun candidates(frame: GrayFrame, fg: Foreground, noise: Double, ty0: Int, ty1: Int, tx0: Int, tx1: Int): List<Candidate>? {
        val base = maxOf(Lighting.MIN_THRESH, Lighting.NOISE_K * noise).toFloat()
        wx0 = tx0 * Foreground.TILE
        wx1 = minOf(w, tx1 * Foreground.TILE)
        wy0 = ty0 * Foreground.TILE
        wy1 = minOf(h, ty1 * Foreground.TILE)
        cut = false
        if (!findActiveTiles(fg, base, ty0, ty1, tx0, tx1)) return emptyList()
        val px = frame.pixels
        // On this detector's threads, whichever Foreground measured the frame.
        val g = fg.gain
        this.fg.forTileRows(ty0, ty1) { slot, ty ->
            for (i in runStart[ty] until runStart[ty + 1] step 2) this.fg.blurTiles(px, slot, ty, runs[i], runs[i + 1], base, blurred, mask, g)
        }
        val found = components(ty0, ty1)
        for (ty in ty0 until ty1) {
            for (i in runStart[ty] until runStart[ty + 1] step 2) {
                val x0 = runs[i] * Foreground.TILE
                val x1 = minOf(w, runs[i + 1] * Foreground.TILE)
                for (y in ty * Foreground.TILE until minOf(h, (ty + 1) * Foreground.TILE)) java.util.Arrays.fill(mask, y * w + x0, y * w + x1, 0)
            }
        }
        return if (cut) null else found
    }

    /**
     * Marks the tiles whose blurred values could exceed the threshold, which
     * is never below base: those with a tile at or above base within one tile
     * (the blur window reaches 4 pixels). The blurred value is a weighted mean
     * of the window, off by float rounding of well under 0.01 grey levels, so
     * the 0.1% plus 0.05 margin keeps every skipped tile safely below base.
     * Only tiles within tile rows ty0 until ty1 and columns tx0 until tx1 are
     * marked. Returns whether any tile is active.
     */
    private fun findActiveTiles(fg: Foreground, base: Float, ty0: Int, ty1: Int, tx0: Int, tx1: Int): Boolean {
        val limit = base * 0.999f - 0.05f
        val tileMax = fg.tileMax
        var n = 0
        for (ty in 0 until tilesY) {
            runStart[ty] = n
            if (ty < ty0 || ty >= ty1) continue
            var open = false
            for (tx in tx0 until tx1) {
                var on = false
                for (yy in maxOf(0, ty - 1)..minOf(tilesY - 1, ty + 1)) {
                    for (xx in maxOf(0, tx - 1)..minOf(tilesX - 1, tx + 1)) if (tileMax[yy * tilesX + xx] >= limit) on = true
                }
                if (on && !open) runs[n++] = tx
                if (!on && open) runs[n++] = tx
                open = on
            }
            if (open) runs[n++] = tx1
        }
        runStart[tilesY] = n
        return n > 0
    }

    private class Blob(val key: Int, val candidate: Candidate)

    /**
     * Labels the marked pixels. Only active tiles can hold marks, and they
     * are scanned in raster order, so every blob is entered from the same
     * pixel as a full-frame scan and its sums come out in the same order.
     */
    private fun components(ty0: Int, ty1: Int): List<Candidate> {
        val blobs = ArrayList<Blob>()
        for (ty in ty0 until ty1) {
            for (y in ty * Foreground.TILE until minOf(h, (ty + 1) * Foreground.TILE)) {
                for (i in runStart[ty] until runStart[ty + 1] step 2) {
                    val x1 = minOf(w, runs[i + 1] * Foreground.TILE)
                    for (x in runs[i] * Foreground.TILE until x1) {
                        val start = y * w + x
                        if (mask[start].toInt() == 1) flood(start)?.let { blobs.add(it) }
                    }
                }
            }
        }
        blobs.sortBy { it.key }
        return blobs.map { it.candidate }
    }

    private fun flood(start: Int): Blob? {
        val halfW = (w + 1) / 2
        mask[start] = 2
        var top = 0
        stack[top++] = start
        var area = 0
        var total = 0.0
        var su = 0.0
        var sv = 0.0
        var key = Int.MAX_VALUE
        while (top > 0) {
            val p = stack[--top]
            val r = p / w
            val c = p - r * w
            area++
            if ((c == wx0 && wx0 > 0) || (c == wx1 - 1 && wx1 < w) || (r == wy0 && wy0 > 0) || (r == wy1 - 1 && wy1 < h)) cut = true
            // Brightness-weighted centre: the blur widens the blob, and its faint
            // fringe would pull a plain centroid off the shuttle.
            val d = blurred[p].toDouble()
            total += d
            su += d * c
            sv += d * r
            // OpenCV labels blobs in the order its 2x2-block scan first meets them.
            val k = (r / 2) * halfW + c / 2
            if (k < key) key = k
            for (dr in -1..1) {
                val rr = r + dr
                if (rr < 0 || rr >= h) continue
                for (dc in -1..1) {
                    val cc = c + dc
                    if (cc < 0 || cc >= w) continue
                    val q = rr * w + cc
                    if (mask[q].toInt() == 1) {
                        mask[q] = 2
                        if (top == stack.size) stack = stack.copyOf(stack.size * 2)
                        stack[top++] = q
                    }
                }
            }
        }
        return if (area in minArea..maxArea) Blob(key, Candidate(su / total, sv / total, area)) else null
    }

    private companion object {
        /** Room beyond the gate for a blob whose centre is inside it: a shuttle blob or a short streak. */
        const val WINDOW_MARGIN = 24.0
    }
}

/**
 * Follows the shuttle with a constant-velocity gate, fed one frame's
 * candidates at a time; keeps only the accepted positions.
 *
 * A track still shorter than `established` that finds nothing for maxGap
 * frames is dropped and a new one starts, so a false blob before the shot
 * can't hold the tracker. An established track keeps bridging gaps, because a
 * high clear leaves the top of the frame for a while. The longest track wins.
 *
 * Frames never fed count as frames with no candidates, so a caller may skip
 * frames it failed to decode.
 *
 * Mirrors courtcmd/detect.py (track).
 */
class ShuttleTracker(
    private val fps: Double,
    private val gatePx: Double = 120.0,
    private val maxGap: Int = 6,
    private val established: Int = 12,
) {
    private class Segment {
        val frames = ArrayList<Int>()
        val u = ArrayList<Double>()
        val v = ArrayList<Double>()
    }

    private val segments = ArrayList<Segment>()
    private var cur = Segment()
    private var lastIndex = -1
    private var hasVel = false
    private var velU = 0.0
    private var velV = 0.0

    /**
     * Where the candidates of frameIndex can matter, if [add] for it would only look near the
     * prediction: centre and radius of the gate. Null when it would take the largest candidate
     * anywhere, because there is no track or a young one is about to be dropped.
     */
    fun searchArea(frameIndex: Int): SearchArea? {
        val f = cur.frames
        if (f.isEmpty() || (f.size < established && frameIndex - f.last() > maxGap)) return null
        val gap = frameIndex - f.last()
        val prevU = cur.u.last()
        val prevV = cur.v.last()
        return SearchArea(
            if (hasVel) prevU + velU * gap else prevU,
            if (hasVel) prevV + velV * gap else prevV,
            gatePx * gap,
        )
    }

    class SearchArea(val u: Double, val v: Double, val radius: Double)

    fun add(frameIndex: Int, candidates: List<Candidate>) {
        require(frameIndex > lastIndex) { "Frames must arrive in increasing order" }
        lastIndex = frameIndex
        val f = cur.frames
        if (f.isNotEmpty() && f.size < established && frameIndex - f.last() > maxGap) {
            segments.add(cur)
            cur = Segment()
            hasVel = false
        }
        if (candidates.isEmpty()) return
        val chosen: Candidate
        if (cur.frames.isEmpty()) {
            chosen = candidates.maxBy { it.area }
        } else {
            val gap = frameIndex - cur.frames.last()
            val prevU = cur.u.last()
            val prevV = cur.v.last()
            val predU = if (hasVel) prevU + velU * gap else prevU
            val predV = if (hasVel) prevV + velV * gap else prevV
            var best = 0
            var bestD = Double.POSITIVE_INFINITY
            for ((i, c) in candidates.withIndex()) {
                val du = c.u - predU
                val dv = c.v - predV
                val d = sqrt(du * du + dv * dv)
                if (d < bestD) {
                    bestD = d
                    best = i
                }
            }
            if (bestD > gatePx * gap) return
            chosen = candidates[best]
            velU = (chosen.u - prevU) / gap
            velV = (chosen.v - prevV) / gap
            hasVel = true
        }
        cur.frames.add(frameIndex)
        cur.u.add(chosen.u)
        cur.v.add(chosen.v)
    }

    /** The longest track so far; the earliest wins a tie. */
    fun track(): ShuttleTrack {
        var best = cur
        for (s in segments.asReversed()) if (s.frames.size >= best.frames.size) best = s
        return ShuttleTrack(best.frames.toIntArray(), best.u.toDoubleArray(), best.v.toDoubleArray(), fps)
    }

    /** Every track followed so far, in frame order, the short ones too; [track] picks one of them. */
    fun tracks(): List<ShuttleTrack> = (segments + cur).filter { it.frames.isNotEmpty() }
        .map { ShuttleTrack(it.frames.toIntArray(), it.u.toDoubleArray(), it.v.toDoubleArray(), fps) }
}
