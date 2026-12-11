package com.courtcommander.court

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The blurred brightening of a frame over its gain-matched background, worked
 * out only where it can matter.
 *
 * The noise level needs the blurred value on the 4-pixel grid it is sampled
 * on, so that much is computed for every frame. The full blur is needed only
 * where a pixel could cross the detection threshold, and a blur with positive
 * weights summing to one can never exceed the largest value under its window.
 * So the frame is cut into tiles, each tile's largest unblurred brightening is
 * kept, and only tiles with a neighbour (the window reaches 4 pixels) at or
 * above the threshold are blurred in full. On a static court that is a few
 * percent of the frame.
 *
 * Every value computed here goes through the same float operations in the
 * same order as the plain full-frame blur (OpenCV's order, see
 * [Lighting.blurColumns]), so it is identical to it bit for bit, not merely
 * close.
 */
internal class Foreground(
    private val background: GrayFrame,
    threads: Int,
    private val videoLuma: Boolean = false,
    private val bg: FloatArray = Lighting.toFloat(background),
) {
    val w = background.width
    val h = background.height
    private val bgBytes = background.pixels
    private val workers = Workers(threads)
    private val k = Lighting.gaussianKernel(Lighting.kernelSize(Lighting.BLUR_SIGMA_PX), Lighting.BLUR_SIGMA_PX)

    init {
        // The taps are written out by hand below: the JIT keeps them in registers that way.
        check(k.size == 2 * R + 1) { "The blur code assumes a ${2 * R + 1}-tap kernel" }
    }

    private val k0 = k[0]
    private val k1 = k[1]
    private val k2 = k[2]
    private val k3 = k[3]
    private val k4 = k[4]
    private val k5 = k[5]
    private val k6 = k[6]
    private val k7 = k[7]
    private val k8 = k[8]

    val tilesX = (w + TILE - 1) / TILE
    val tilesY = (h + TILE - 1) / TILE

    /**
     * Grey level of each frame byte. Frames straight from the decoder are limited-range luma; reading
     * them through [GrayFrame.fromVideoLuma]'s table here, rather than converting every frame first,
     * spares a pass over pixels that are mostly never looked at.
     */
    private val level = FloatArray(256) { (if (videoLuma) GrayFrame.lumaToGrey(it) else it).toFloat() }

    /** [RATIO_RANK] indexed by background * 256 + frame byte, through the same table. */
    private val rankOf = if (!videoLuma) RATIO_RANK else CharArray(256 * 256) { RATIO_RANK[(it and 0xFF00) or GrayFrame.lumaToGrey(it and 0xFF)] }

    /** Row gain of the last frame passed to [measure]. */
    val gain = FloatArray(h)

    /** Largest unblurred brightening in each tile of the last frame, row-major. */
    val tileMax = FloatArray(tilesX * tilesY)

    private val sw = (w + 3) / 4
    private val sh = (h + 3) / 4
    private val raw = FloatArray(h)

    /** Each row blurred along the row, at every fourth column only: all the noise grid needs. */
    private val rowBlurred = FloatArray(h * sw)

    /** Offset into [rowBlurred] of row y - R, reflected at the frame edges. */
    private val gridRow = IntArray(h + 2 * R) { Lighting.reflect(it - R, h) * sw }
    private val samples = FloatArray(sw * sh)
    private val deviations = FloatArray(sw * sh)
    private val sampleMedian = BigMedian(sw * sh, workers)

    private val gainRanks = Array(workers.count) { IntArray(w) }
    private val gainPicks = Array(workers.count) { IntArray(w) }
    private val gainHist = Array(workers.count) { IntArray(4 * 256) }

    /** Per row, the rank in [RATIO_VALUE] of the upper median of its last frame, or -1. */
    private val rowRank = IntArray(h) { -1 }
    private val lines = Array(workers.count) { FloatArray(w + 2 * R) }
    private val blocks = Array(workers.count) { FloatArray((TILE + 2 * R) * w) }

    /**
     * Measures the row gain, tile maxima and noise of frame (grey levels,
     * after the blur, as 1.4826 times the median absolute deviation on a
     * 4-pixel grid); returns the noise.
     */
    fun measure(frame: ByteArray): Double {
        require(frame.size == w * h) { "Frame and background differ in size" }
        workers.run(tilesY) { slot, ty ->
            // Neighbouring rows have nearly the same gain, so each row's median is first
            // tried as the row above's; the first row of a tile row, whose row above may be
            // in another thread's hands, starts from its own median in the previous frame.
            var hint = rowRank[ty * TILE]
            for (r in ty * TILE until min(h, (ty + 1) * TILE)) {
                raw[r] = rowRatio(frame, r, slot, hint)
                if (rowRank[r] >= 0) hint = rowRank[r]
            }
        }
        val g = Lighting.smoothRowGain(raw)
        System.arraycopy(g, 0, gain, 0, h)
        workers.run(tilesY) { slot, ty -> blurRowsOnGrid(frame, g, ty, slot) }
        workers.run(tilesY) { _, ty -> sampleGrid(ty) }
        val med = sampleMedian.median(samples, samples.size)
        workers.run(sh) { _, r -> for (j in r * sw until (r + 1) * sw) deviations[j] = abs(samples[j] - med) }
        return 1.4826 * sampleMedian.median(deviations, deviations.size).toDouble()
    }

    /**
     * [Lighting.rowRatio] for a whole-number background, and faster; also
     * leaves the rank of the row's upper median in [rowRank].
     *
     * Background and frame are both bytes, so every quotient the division
     * can give is in a table, and the median is found among table ranks,
     * which compare as the quotients do but as integers, so they can be
     * counted without branches.
     * The median is the same element a full selection finds. Quotients of
     * small whole numbers repeat a lot and neighbouring rows have nearly the
     * same gain, so most rows' median is the very value of the hint rank,
     * which counting alone confirms. Otherwise a coarse histogram of ranks
     * narrows the selection to a few values.
     */
    private fun rowRatio(frame: ByteArray, r: Int, slot: Int, hint: Int): Float {
        val ranks = gainRanks[slot]
        var n = 0
        var lt = 0
        var eq = 0
        val row = r * w
        // Every other column, as in Lighting.rowRatio.
        var c = 0
        while (c < w) {
            val b = bgBytes[row + c].toInt() and 0xFF
            if (b > 20) {
                val rk = rankOf[(b shl 8) or (frame[row + c].toInt() and 0xFF)].code
                ranks[n++] = rk
                lt += (rk - hint) ushr 31
                eq += ((rk xor hint) - 1) ushr 31
            }
            c += 2
        }
        if (n == 0) return Float.NaN
        val k = n / 2
        val even = n % 2 == 0
        val first = if (even) k - 1 else k
        if (hint >= 0 && lt <= first && k < lt + eq) {
            rowRank[r] = hint
            return RATIO_VALUE[hint]
        }
        val hist = gainHist[slot]
        java.util.Arrays.fill(hist, 0)
        // Four interleaved histograms, so repeated ranks do not wait on each other's counts.
        for (i in 0 until n) hist[((i and 3) shl 8) or (ranks[i] ushr 8)]++
        var below = 0
        var bin = 0
        while (true) {
            val count = hist[bin] + hist[256 + bin] + hist[512 + bin] + hist[768 + bin]
            if (below + count > first) break
            below += count
            bin++
        }
        var lastBin = bin
        var upTo = below + hist[bin] + hist[256 + bin] + hist[512 + bin] + hist[768 + bin]
        while (upTo <= k) {
            lastBin++
            upTo += hist[lastBin] + hist[256 + lastBin] + hist[512 + lastBin] + hist[768 + lastBin]
        }
        val picks = gainPicks[slot]
        var m = 0
        for (i in 0 until n) {
            val b = ranks[i] ushr 8
            if (b >= bin && b <= lastBin) picks[m++] = ranks[i]
        }
        val kk = k - below
        selectInt(picks, 0, m - 1, kk)
        val upper = picks[kk]
        rowRank[r] = upper
        if (!even) return RATIO_VALUE[upper]
        var lower = picks[0]
        for (i in 1 until kk) if (picks[i] > lower) lower = picks[i]
        return (RATIO_VALUE[lower] + RATIO_VALUE[upper]) / 2f
    }

    /** One tile row: the unblurred brightening of each row, its tile maxima, and its row blur on the grid. */
    private fun blurRowsOnGrid(frame: ByteArray, g: FloatArray, ty: Int, slot: Int) {
        val line = lines[slot]
        val y0 = ty * TILE
        val y1 = min(h, y0 + TILE)
        val tiles = ty * tilesX
        for (tx in 0 until tilesX) tileMax[tiles + tx] = Float.NEGATIVE_INFINITY
        for (y in y0 until y1) {
            val gr = g[y]
            val out = y * sw
            if (gr < Lighting.MIN_GAIN) {
                // Too dark to measure: no foreground at all, as in the full computation.
                java.util.Arrays.fill(rowBlurred, out, out + sw, 0f)
                for (tx in 0 until tilesX) tileMax[tiles + tx] = max(tileMax[tiles + tx], 0f)
                continue
            }
            val row = y * w
            for (tx in 0 until tilesX) {
                var m = tileMax[tiles + tx]
                for (c in tx * TILE until min(w, (tx + 1) * TILE)) {
                    val d = level[frame[row + c].toInt() and 0xFF] - gr * bg[row + c]
                    line[c + R] = d
                    m = max(m, d)
                }
                tileMax[tiles + tx] = m
            }
            for (x in 0 until R) line[x] = line[R + Lighting.reflect(x - R, w)]
            for (x in w + R until w + 2 * R) line[x] = line[R + Lighting.reflect(x - R, w)]
            for (j in 0 until sw) {
                val x = 4 * j
                rowBlurred[out + j] = k0 * line[x] + k1 * line[x + 1] + k2 * line[x + 2] + k3 * line[x + 3] + k4 * line[x + 4] +
                    k5 * line[x + 5] + k6 * line[x + 6] + k7 * line[x + 7] + k8 * line[x + 8]
            }
        }
    }

    /** The column blur on the grid rows of one tile row, finishing the noise samples there. */
    private fun sampleGrid(ty: Int) {
        val src = rowBlurred
        for (y in ty * TILE until min(h, (ty + 1) * TILE) step 4) {
            val c = gridRow[y + R]
            val u1 = gridRow[y + R - 1]
            val d1 = gridRow[y + R + 1]
            val u2 = gridRow[y + R - 2]
            val d2 = gridRow[y + R + 2]
            val u3 = gridRow[y + R - 3]
            val d3 = gridRow[y + R + 3]
            val u4 = gridRow[y + R - 4]
            val d4 = gridRow[y + R + 4]
            val out = (y / 4) * sw
            for (j in 0 until sw) {
                var s = k4 * src[c + j]
                s += k5 * (src[u1 + j] + src[d1 + j])
                s += k6 * (src[u2 + j] + src[d2 + j])
                s += k7 * (src[u3 + j] + src[d3 + j])
                s += k8 * (src[u4 + j] + src[d4 + j])
                samples[out + j] = s
            }
        }
    }

    /**
     * The full blur over tiles tx0 until tx1 of tile row ty, of the frame last
     * passed to [measure] (or to a [sibling] whose gain is g), into blurred; marks mask 1 where it exceeds the
     * detection threshold (base plus the gain slack) and 0 elsewhere.
     */
    fun blurTiles(frame: ByteArray, slot: Int, ty: Int, tx0: Int, tx1: Int, base: Float, blurred: FloatArray, mask: ByteArray, g: FloatArray = gain) {
        val x0 = tx0 * TILE
        val x1 = min(w, tx1 * TILE)
        val span = x1 - x0
        val y0 = ty * TILE
        val y1 = min(h, y0 + TILE)
        val line = lines[slot]
        val block = blocks[slot]
        // Row blur of every row the column blur reaches, the reflected ones included.
        for (q in 0 until y1 - y0 + 2 * R) {
            val y = Lighting.reflect(y0 - R + q, h)
            val gr = g[y]
            if (gr < Lighting.MIN_GAIN) {
                java.util.Arrays.fill(line, 0, span + 2 * R, 0f)
            } else {
                val row = y * w
                for (i in 0 until span + 2 * R) {
                    val c = if (i < R || i >= span + R) Lighting.reflect(x0 - R + i, w) else x0 - R + i
                    line[i] = level[frame[row + c].toInt() and 0xFF] - gr * bg[row + c]
                }
            }
            val out = q * span
            for (i in 0 until span) {
                block[out + i] = k0 * line[i] + k1 * line[i + 1] + k2 * line[i + 2] + k3 * line[i + 3] + k4 * line[i + 4] +
                    k5 * line[i + 5] + k6 * line[i + 6] + k7 * line[i + 7] + k8 * line[i + 8]
            }
        }
        for (y in y0 until y1) {
            val c = (y - y0 + R) * span
            val mg = max(g[y], 1f)
            val row = y * w + x0
            for (i in 0 until span) {
                var s = k4 * block[c + i]
                s += k5 * (block[c - span + i] + block[c + span + i])
                s += k6 * (block[c - 2 * span + i] + block[c + 2 * span + i])
                s += k7 * (block[c - 3 * span + i] + block[c + 3 * span + i])
                s += k8 * (block[c - 4 * span + i] + block[c + 4 * span + i])
                blurred[row + i] = s
                // A gain error leaves a residual in proportion to the background, largest
                // on the bright painted lines, so the threshold grows with the background.
                mask[row + i] = if (s > base + Lighting.GAIN_SLACK * bg[row + i] * mg) 1 else 0
            }
        }
    }

    /** Another Foreground for the same background on one thread, sharing the read-only parts, to measure another frame at the same time. */
    fun sibling() = Foreground(background, 1, videoLuma, bg)

    fun forTileRows(ty0: Int, ty1: Int, body: (slot: Int, ty: Int) -> Unit) = workers.run(ty1 - ty0) { slot, k -> body(slot, ty0 + k) }

    companion object {
        /** Tile side in pixels; must be at least the blur radius, so a window spans only neighbouring tiles. */
        const val TILE = 16
        private const val R = 4

        /** The distinct values of frame / background over all pairs of grey levels, ascending. */
        private val RATIO_VALUE: FloatArray

        /** Rank in [RATIO_VALUE] of frame / background, at index background * 256 + frame. */
        private val RATIO_RANK = CharArray(256 * 256)

        init {
            val ratio = FloatArray(256 * 256) { (it and 0xFF).toFloat() / max((it shr 8).toFloat(), 1f) }
            val distinct = ratio.copyOf().also { it.sort() }
            var n = 0
            for (v in distinct) if (n == 0 || v != distinct[n - 1]) distinct[n++] = v
            RATIO_VALUE = distinct.copyOf(n)
            for (i in ratio.indices) RATIO_RANK[i] = java.util.Arrays.binarySearch(RATIO_VALUE, ratio[i]).toChar()
        }

        /** Quickselect on ints, as [Lighting.median] does on floats. */
        private fun selectInt(a: IntArray, lo0: Int, hi0: Int, k: Int) {
            var lo = lo0
            var hi = hi0
            while (hi > lo) {
                val mid = (lo + hi) ushr 1
                if (a[mid] < a[lo]) swap(a, mid, lo)
                if (a[hi] < a[lo]) swap(a, hi, lo)
                if (a[hi] < a[mid]) swap(a, hi, mid)
                val pivot = a[mid]
                var i = lo
                var j = hi
                while (i <= j) {
                    while (a[i] < pivot) i++
                    while (a[j] > pivot) j--
                    if (i <= j) {
                        swap(a, i, j)
                        i++
                        j--
                    }
                }
                if (k <= j) hi = j else if (k >= i) lo = i else return
            }
        }

        private fun swap(a: IntArray, i: Int, j: Int) {
            val t = a[i]
            a[i] = a[j]
            a[j] = t
        }
    }
}

/**
 * The same median as [Lighting.median] (numpy's, in float32), for arrays of
 * many thousands, shared over [workers]: rounds of counting on the bits of
 * the floats, which order the same way as the floats once the sign is folded
 * in, 11 bits at a time so each thread's counts are cheap to add up. Does not
 * reorder its input.
 */
internal class BigMedian(capacity: Int, private val workers: Workers = Workers(1)) {
    private val keys = IntArray(capacity)
    private val hists = Array(workers.count) { IntArray(BINS) }
    private val total = IntArray(BINS)
    private val mins = IntArray(workers.count)

    /** Keys at or below the last [select]'s answer. */
    private var atOrBelow = 0

    fun median(a: FloatArray, n: Int): Float {
        require(n in 1..keys.size)
        val items = chunks(n)
        workers.run(items) { _, c ->
            for (i in chunkStart(n, items, c) until chunkStart(n, items, c + 1)) {
                val b = java.lang.Float.floatToRawIntBits(a[i])
                // Unsigned order of the key is the order of the float.
                keys[i] = b xor ((b shr 31) or Int.MIN_VALUE)
            }
        }
        val k = n / 2
        val even = n % 2 == 0
        val lower = select(n, items, if (even) k - 1 else k)
        if (!even) return value(lower)
        if (atOrBelow > k) return value(lower)
        // The upper middle value is the smallest key above the lower one.
        java.util.Arrays.fill(mins, -1)
        workers.run(items) { slot, c ->
            var m = mins[slot]
            for (i in chunkStart(n, items, c) until chunkStart(n, items, c + 1)) {
                val key = keys[i]
                if (Integer.compareUnsigned(key, lower) > 0 && Integer.compareUnsigned(key, m) < 0) m = key
            }
            mins[slot] = m
        }
        var upper = -1
        for (m in mins) if (Integer.compareUnsigned(m, upper) < 0) upper = m
        return (value(lower) + value(upper)) / 2f
    }

    /** The key of rank r (0 the smallest) among the first n; sets [atOrBelow]. */
    private fun select(n: Int, items: Int, r0: Int): Int {
        var r = r0
        var prefix = 0
        var mask = 0
        var below = 0
        var equal = 0
        for (shift in SHIFTS) {
            val bins = if (shift == 0) 1 shl SHIFTS[SHIFTS.size - 2] else BINS
            for (h in hists) java.util.Arrays.fill(h, 0, bins, 0)
            val p = prefix
            val m = mask
            workers.run(items) { slot, c ->
                val h = hists[slot]
                for (i in chunkStart(n, items, c) until chunkStart(n, items, c + 1)) {
                    val key = keys[i]
                    if (key and m == p) h[(key ushr shift) and (bins - 1)]++
                }
            }
            java.util.Arrays.fill(total, 0, bins, 0)
            for (h in hists) for (b in 0 until bins) total[b] += h[b]
            var b = 0
            while (r >= total[b]) {
                r -= total[b]
                below += total[b]
                b++
            }
            prefix = prefix or (b shl shift)
            mask = mask or ((bins - 1) shl shift)
            equal = total[b]
        }
        atOrBelow = below + equal
        return prefix
    }

    private fun chunks(n: Int) = minOf(CHUNKS, (n + 4095) / 4096)

    private fun chunkStart(n: Int, items: Int, c: Int) = (n.toLong() * c / items).toInt()

    private fun value(key: Int): Float =
        java.lang.Float.intBitsToFloat(if (key < 0) key xor Int.MIN_VALUE else key.inv())

    private companion object {
        const val BINS = 1 shl 11
        const val CHUNKS = 32

        /** Bits 21 to 31, then 10 to 20, then 0 to 9. */
        val SHIFTS = intArrayOf(21, 10, 0)
    }
}
