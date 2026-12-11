package com.courtcommander.court

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max

/**
 * The straightforward full-frame detector the fast [ShuttleDetector] must
 * agree with bit for bit: every pixel's foreground computed, blurred with
 * the full separable Gaussian and thresholded. Kept frozen as the yardstick
 * for the equivalence test and the benchmark.
 */
internal class ReferenceDetector(background: GrayFrame, private val minArea: Int = 2, private val maxArea: Int = 4000) {
    private val w = background.width
    private val h = background.height
    private val bg = FloatArray(w * h) { (background.pixels[it].toInt() and 0xFF).toFloat() }
    private val slackBase = FloatArray(w * h) { Lighting.GAIN_SLACK * bg[it] }
    private val diff = FloatArray(w * h)
    private val tmp = FloatArray(w * h)
    private val scratch = FloatArray(w)
    private val mask = ByteArray(w * h)
    private var stack = IntArray(1024)

    var lastNoise = 0.0
        private set

    fun detect(frame: GrayFrame): List<Candidate> {
        val (g, noise) = foreground(frame.pixels)
        lastNoise = noise
        val base = maxOf(Lighting.MIN_THRESH, Lighting.NOISE_K * noise).toFloat()
        var any = false
        for (r in 0 until h) {
            val row = r * w
            val mg = maxOf(g[r], 1f)
            for (c in 0 until w) {
                val on = diff[row + c] > base + slackBase[row + c] * mg
                mask[row + c] = if (on) 1 else 0
                any = any or on
            }
        }
        return if (any) components() else emptyList()
    }

    private fun foreground(frame: ByteArray): Pair<FloatArray, Double> {
        val g = rowGain(frame)
        for (r in 0 until h) {
            val row = r * w
            val gr = g[r]
            if (gr < Lighting.MIN_GAIN) {
                java.util.Arrays.fill(diff, row, row + w, 0f)
                continue
            }
            for (c in 0 until w) diff[row + c] = (frame[row + c].toInt() and 0xFF).toFloat() - gr * bg[row + c]
        }
        val k = gaussianKernel(kernelSize(Lighting.BLUR_SIGMA_PX), Lighting.BLUR_SIGMA_PX)
        blurRows(diff, tmp, w, h, k)
        blurColumns(tmp, diff, w, h, k)
        val sw = (w + 3) / 4
        val sh = (h + 3) / 4
        val sample = FloatArray(sw * sh)
        var i = 0
        for (r in 0 until h step 4) for (c in 0 until w step 4) sample[i++] = diff[r * w + c]
        val med = median(sample.copyOf(), sample.size)
        for (j in sample.indices) sample[j] = abs(sample[j] - med)
        return g to 1.4826 * median(sample, sample.size).toDouble()
    }

    private fun rowGain(frame: ByteArray): FloatArray {
        val raw = FloatArray(h)
        val finite = FloatArray(h)
        var nFinite = 0
        for (r in 0 until h) {
            var n = 0
            val row = r * w
            var c = 0
            while (c < w) {
                val b = bg[row + c]
                if (b > 20f) scratch[n++] = (frame[row + c].toInt() and 0xFF).toFloat() / max(b, 1f)
                c += 2
            }
            if (n > 0) {
                raw[r] = median(scratch, n)
                finite[nFinite++] = raw[r]
            } else {
                raw[r] = Float.NaN
            }
        }
        if (nFinite < h) {
            val fill = if (nFinite > 0) median(finite, nFinite) else 1f
            for (r in 0 until h) if (raw[r].isNaN()) raw[r] = fill
        }
        val sigma = max(3.0, h / 100.0)
        val out = FloatArray(h)
        blurColumns(raw, out, 1, h, gaussianKernel(kernelSize(sigma), sigma))
        return out
    }

    private fun components(): List<Candidate> {
        val blobs = ArrayList<Pair<Int, Candidate>>()
        val halfW = (w + 1) / 2
        for (start in 0 until w * h) {
            if (mask[start].toInt() != 1) continue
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
                val d = diff[p].toDouble()
                total += d
                su += d * c
                sv += d * r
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
            if (area in minArea..maxArea) blobs.add(key to Candidate(su / total, sv / total, area))
        }
        blobs.sortBy { it.first }
        return blobs.map { it.second }
    }

    companion object {
        /** The per-pixel background median, one pixel at a time by insertion sort. */
        fun background(samples: List<GrayFrame>): GrayFrame {
            val w = samples[0].width
            val h = samples[0].height
            val n = samples.size
            val px = Array(n) { samples[it].pixels }
            val rough = FloatArray(w * h)
            val vals = FloatArray(n)
            for (p in 0 until w * h) {
                for (i in 0 until n) vals[i] = (px[i][p].toInt() and 0xFF).toFloat()
                rough[p] = smallMedian(vals, n)
            }
            val scratch = FloatArray(w)
            val divisors = Array(n) { i ->
                val g = Lighting.rowGain(px[i], rough, w, h, scratch)
                FloatArray(h) { max(g[it], Lighting.MIN_GAIN) }
            }
            val out = ByteArray(w * h)
            for (r in 0 until h) {
                for (c in 0 until w) {
                    val p = r * w + c
                    for (i in 0 until n) vals[i] = (px[i][p].toInt() and 0xFF).toFloat() / divisors[i][r]
                    out[p] = smallMedian(vals, n).coerceIn(0f, 255f).toInt().toByte()
                }
            }
            return GrayFrame(w, h, out)
        }

        private fun smallMedian(a: FloatArray, n: Int): Float {
            for (i in 1 until n) {
                val v = a[i]
                var j = i - 1
                while (j >= 0 && a[j] > v) {
                    a[j + 1] = a[j]
                    j--
                }
                a[j + 1] = v
            }
            return if (n % 2 == 1) a[n / 2] else (a[n / 2 - 1] + a[n / 2]) / 2f
        }

        fun kernelSize(sigma: Double): Int = (Math.rint(sigma * 4 * 2 + 1).toInt()) or 1

        fun gaussianKernel(n: Int, sigma: Double): FloatArray {
            val scale = -0.5 / (sigma * sigma)
            val wt = DoubleArray(n) { val x = it - (n - 1) / 2.0; exp(scale * x * x) }
            val sum = wt.sum()
            return FloatArray(n) { (wt[it] / sum).toFloat() }
        }

        fun reflect(i: Int, n: Int): Int {
            if (n == 1) return 0
            var j = i
            while (j < 0 || j >= n) j = if (j < 0) -j else 2 * (n - 1) - j
            return j
        }

        fun blurRows(src: FloatArray, dst: FloatArray, w: Int, h: Int, k: FloatArray) {
            val r = k.size / 2
            val line = FloatArray(w + 2 * r)
            for (y in 0 until h) {
                val row = y * w
                for (x in 0 until w + 2 * r) line[x] = src[row + reflect(x - r, w)]
                for (x in 0 until w) {
                    var s = k[0] * line[x]
                    for (t in 1 until k.size) s += k[t] * line[x + t]
                    dst[row + x] = s
                }
            }
        }

        fun blurColumns(src: FloatArray, dst: FloatArray, w: Int, h: Int, k: FloatArray) {
            val r = k.size / 2
            val rows = IntArray(h + 2 * r) { reflect(it - r, h) * w }
            for (y in 0 until h) {
                val centre = rows[y + r]
                for (x in 0 until w) dst[y * w + x] = k[r] * src[centre + x]
                for (t in 1..r) {
                    val up = rows[y + r - t]
                    val down = rows[y + r + t]
                    val kt = k[r + t]
                    val out = y * w
                    for (x in 0 until w) dst[out + x] += kt * (src[up + x] + src[down + x])
                }
            }
        }

        fun median(a: FloatArray, n: Int): Float {
            val k = n / 2
            select(a, 0, n - 1, k)
            if (n % 2 == 1) return a[k]
            var lower = a[0]
            for (i in 1 until k) if (a[i] > lower) lower = a[i]
            return (lower + a[k]) / 2f
        }

        fun select(a: FloatArray, lo0: Int, hi0: Int, k: Int) {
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

        fun swap(a: FloatArray, i: Int, j: Int) {
            val t = a[i]
            a[i] = a[j]
            a[j] = t
        }
    }
}
