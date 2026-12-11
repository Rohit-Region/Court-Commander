package com.courtcommander.court

import java.util.Locale
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * One grey video frame, row-major, one byte per pixel.
 *
 * On the phone this is the decoder's Y plane copied without padding (strip the
 * row stride). The Python reference reads frames through OpenCV, which
 * converts the decoded limited-range BT.601 YUV to full-range RGB and back to
 * grey, so its grey levels are about (Y - 16) * 255 / 219. Raw Y has 14% less
 * contrast and every level sits 16 higher. Steady light tolerates that, but
 * the offset breaks the row-gain ratio under flicker (a rendered drop with 90%
 * flicker keeps a 101-frame track on grey and 12 frames on raw Y), so build
 * frames with [fromVideoLuma].
 */
class GrayFrame(val width: Int, val height: Int, val pixels: ByteArray) {
    init {
        require(width > 0 && height > 0 && pixels.size == width * height) { "pixels must hold width * height bytes" }
    }

    operator fun get(x: Int, y: Int): Int = pixels[y * width + x].toInt() and 0xFF

    companion object {
        private val LIMITED_TO_FULL = ByteArray(256) {
            ((it - 16) * 255.0 / 219.0).roundToInt().coerceIn(0, 255).toByte()
        }

        /** The full-range grey level [fromVideoLuma] gives for limited-range luma y. */
        fun lumaToGrey(y: Int): Int = LIMITED_TO_FULL[y].toInt() and 0xFF

        /**
         * Expands limited-range video luma (16..235) to full-range grey, as
         * OpenCV's decode-then-BGR2GRAY does. rowStride is the Y plane's
         * bytes per row, which decoders often pad beyond the width.
         */
        fun fromVideoLuma(width: Int, height: Int, y: ByteArray, rowStride: Int = width): GrayFrame {
            val out = ByteArray(width * height)
            for (r in 0 until height) {
                val src = r * rowStride
                val dst = r * width
                for (c in 0 until width) out[dst + c] = LIMITED_TO_FULL[y[src + c].toInt() and 0xFF]
            }
            return GrayFrame(width, height, out)
        }
    }
}

/**
 * Shuttle detection that survives flickering and dim lights.
 *
 * Hall lights on 50 Hz mains ripple at 100 Hz. A 1/1000 s shutter samples a
 * different point of that ripple in every frame, and a rolling shutter samples
 * it row by row, so the whole picture pulses and carries moving horizontal
 * bands. Against a fixed background those bands look like huge foreground
 * blobs. Each row's brightness relative to the background is estimated with a
 * robust median along the row (so the shuttle and players don't skew it), and
 * the frame is compared against the background scaled by that gain.
 *
 * Dim halls force a high camera gain and more noise, so the threshold follows
 * the measured noise of each frame, after a small blur that matches the
 * shuttle's size and averages the noise down.
 *
 * Arithmetic is float32 throughout, in the same order as numpy and OpenCV
 * where it matters, so thresholds and truncations land on the same pixels.
 *
 * Mirrors courtcmd/lighting.py.
 */
object Lighting {
    /** Rows darker than this (lights nearly off) carry no usable signal. */
    const val MIN_GAIN = 0.25f
    /** Detection threshold in noise standard deviations. */
    const val NOISE_K = 6.0
    /** Grey levels; the floor under the noise-based threshold. */
    const val MIN_THRESH = 12.0
    /** The row-gain estimate is good to a few percent, so bright paint needs headroom. */
    const val GAIN_SLACK = 0.06f
    /** About the size of a distant shuttle. */
    const val BLUR_SIGMA_PX = 1.0
    const val BACKGROUND_SAMPLES = 25

    /**
     * Which frames of a clip of frameCount frames the background is built
     * from: evenly spaced, first and last included, as numpy's linspace
     * truncated to int picks them.
     */
    fun backgroundSampleIndices(frameCount: Int, samples: Int = BACKGROUND_SAMPLES): IntArray {
        require(frameCount > 0) { "Need at least one frame" }
        val n = min(samples, frameCount)
        if (n == 1) return intArrayOf(0)
        val step = (frameCount - 1).toDouble() / (n - 1)
        return IntArray(n) { if (it == n - 1) frameCount - 1 else (it * step).toInt() }
    }

    /**
     * Median background of flicker-corrected frames: a plain per-pixel median
     * first, then every sample divided by its row gain against that, then the
     * median again. Holds only the samples themselves plus a float image and
     * a few rows per thread; threads (the caller's included) share the work
     * without changing the result.
     */
    fun background(samples: List<GrayFrame>, threads: Int = 1): GrayFrame {
        require(samples.isNotEmpty()) { "Need at least one background sample" }
        val w = samples[0].width
        val h = samples[0].height
        require(samples.all { it.width == w && it.height == h }) { "Background samples differ in size" }
        val n = samples.size
        val px = Array(n) { samples[it].pixels }
        val workers = Workers(threads)
        val network = medianNetwork(n)
        val rows = Array(workers.count) { Array(n) { FloatArray(w) } }
        val rough = FloatArray(w * h)
        workers.run(h) { slot, r ->
            val v = rows[slot]
            for (i in 0 until n) {
                val src = px[i]
                val dst = v[i]
                for (c in 0 until w) dst[c] = (src[r * w + c].toInt() and 0xFF).toFloat()
            }
            sortColumns(v, network, w)
            medianOfColumns(v, n, w, rough, r * w)
        }
        val scratch = Array(workers.count) { FloatArray(w) }
        val divisors = arrayOfNulls<FloatArray>(n)
        workers.run(n) { slot, i ->
            val g = rowGain(px[i], rough, w, h, scratch[slot])
            divisors[i] = FloatArray(h) { max(g[it], MIN_GAIN) }
        }
        val out = ByteArray(w * h)
        val medians = Array(workers.count) { FloatArray(w) }
        workers.run(h) { slot, r ->
            val v = rows[slot]
            for (i in 0 until n) {
                val src = px[i]
                val dst = v[i]
                val d = divisors[i]!![r]
                for (c in 0 until w) dst[c] = (src[r * w + c].toInt() and 0xFF).toFloat() / d
            }
            sortColumns(v, network, w)
            val m = medians[slot]
            medianOfColumns(v, n, w, m, 0)
            for (c in 0 until w) out[r * w + c] = m[c].coerceIn(0f, 255f).toInt().toByte()
        }
        return GrayFrame(w, h, out)
    }

    /** Each column's median of the n rows of v, after [sortColumns], into out from offset. */
    private fun medianOfColumns(v: Array<FloatArray>, n: Int, w: Int, out: FloatArray, offset: Int) {
        val upper = v[n / 2]
        if (n % 2 == 1) {
            System.arraycopy(upper, 0, out, offset, w)
        } else {
            val lower = v[n / 2 - 1]
            for (c in 0 until w) out[offset + c] = (lower[c] + upper[c]) / 2f
        }
    }

    /**
     * Applies a compare-exchange network down every column of v at once: the
     * same comparisons for every pixel, no branches, and loops the compiler
     * can turn into vector instructions. Much faster than sorting each
     * pixel's values on its own, and the middle values come out the same.
     */
    private fun sortColumns(v: Array<FloatArray>, network: IntArray, w: Int) {
        for (e in network.indices step 2) {
            val a = v[network[e]]
            val b = v[network[e + 1]]
            for (c in 0 until w) {
                val x = a[c]
                val y = b[c]
                a[c] = min(x, y)
                b[c] = max(x, y)
            }
        }
    }

    /**
     * Batcher's odd-even merge sort for n inputs, as (low, high) index
     * pairs, keeping only the comparisons the middle one or two outputs
     * depend on. Built for the next power of two with the extra inputs taken
     * as +infinity, which never move, so comparisons touching them drop out.
     */
    internal fun medianNetwork(n: Int): IntArray {
        var size = 1
        while (size < n) size *= 2
        val pairs = ArrayList<Int>()
        var p = 1
        while (p < size) {
            var k = p
            while (k >= 1) {
                var j = k % p
                while (j <= size - 1 - k) {
                    for (i in 0..min(k - 1, size - j - k - 1)) {
                        if ((i + j) / (2 * p) == (i + j + k) / (2 * p) && i + j + k < n) {
                            pairs += i + j
                            pairs += i + j + k
                        }
                    }
                    j += 2 * k
                }
                k /= 2
            }
            p *= 2
        }
        val needed = BooleanArray(n)
        needed[n / 2] = true
        if (n % 2 == 0) needed[n / 2 - 1] = true
        val kept = ArrayList<Int>()
        for (e in pairs.size - 2 downTo 0 step 2) {
            val a = pairs[e]
            val b = pairs[e + 1]
            if (needed[a] || needed[b]) {
                needed[a] = true
                needed[b] = true
                kept += b
                kept += a
            }
        }
        return kept.reversed().toIntArray()
    }

    /** Brightness of each image row relative to the background, smoothed down the frame. */
    fun rowGain(frame: GrayFrame, background: GrayFrame): FloatArray {
        require(frame.width == background.width && frame.height == background.height) { "Frame and background differ in size" }
        return rowGain(frame.pixels, toFloat(background), frame.width, frame.height, FloatArray(frame.width))
    }

    internal fun toFloat(img: GrayFrame) = FloatArray(img.pixels.size) { (img.pixels[it].toInt() and 0xFF).toFloat() }

    /** scratch must hold at least (w + 1) / 2 floats. */
    internal fun rowGain(frame: ByteArray, bg: FloatArray, w: Int, h: Int, scratch: FloatArray): FloatArray {
        val raw = FloatArray(h)
        for (r in 0 until h) raw[r] = rowRatio(frame, bg, w, r, scratch)
        return smoothRowGain(raw)
    }

    /**
     * Row r's median brightness relative to the background, or NaN when the
     * row has no background bright enough to measure against. Rows are
     * independent, so callers may spread them over threads.
     */
    internal fun rowRatio(frame: ByteArray, bg: FloatArray, w: Int, r: Int, scratch: FloatArray, colStep: Int = 2): Float {
        var n = 0
        val row = r * w
        // Every other column is plenty for a median and halves the cost.
        var c = 0
        while (c < w) {
            val b = bg[row + c]
            if (b > 20f) scratch[n++] = (frame[row + c].toInt() and 0xFF).toFloat() / max(b, 1f)
            c += colStep
        }
        return if (n > 0) median(scratch, n) else Float.NaN
    }

    /** Row gain from the raw [rowRatio] of every row; fills the NaN rows of raw in place. */
    internal fun smoothRowGain(raw: FloatArray): FloatArray {
        val h = raw.size
        val finite = FloatArray(h)
        var nFinite = 0
        for (r in 0 until h) if (!raw[r].isNaN()) finite[nFinite++] = raw[r]
        if (nFinite < h) {
            val fill = if (nFinite > 0) median(finite, nFinite) else 1f
            for (r in 0 until h) if (raw[r].isNaN()) raw[r] = fill
        }
        // Light enough to remove noise, but narrow enough to follow the sharp
        // trough of a light that switches fully off each cycle.
        val sigma = max(3.0, h / 100.0)
        val out = FloatArray(h)
        blurColumns(raw, out, 1, h, gaussianKernel(kernelSize(sigma), sigma))
        return out
    }

    /** OpenCV's automatic Gaussian aperture for float images. */
    internal fun kernelSize(sigma: Double): Int = (Math.rint(sigma * 4 * 2 + 1).toInt()) or 1

    internal fun gaussianKernel(n: Int, sigma: Double): FloatArray {
        val scale = -0.5 / (sigma * sigma)
        val w = DoubleArray(n) { val x = it - (n - 1) / 2.0; exp(scale * x * x) }
        val sum = w.sum()
        return FloatArray(n) { (w[it] / sum).toFloat() }
    }

    /** Reflect-101 border, OpenCV's default: the edge pixel is not repeated. */
    internal fun reflect(i: Int, n: Int): Int {
        if (n == 1) return 0
        var j = i
        while (j < 0 || j >= n) j = if (j < 0) -j else 2 * (n - 1) - j
        return j
    }

    /** Vertical pass, pairing taps around the centre as OpenCV's symmetric column filter does. */
    internal fun blurColumns(src: FloatArray, dst: FloatArray, w: Int, h: Int, k: FloatArray) {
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

    /** numpy's median of a[0 until n] in float32; reorders a. */
    internal fun median(a: FloatArray, n: Int): Float {
        val k = n / 2
        select(a, 0, n - 1, k)
        if (n % 2 == 1) return a[k]
        var lower = a[0]
        for (i in 1 until k) if (a[i] > lower) lower = a[i]
        return (lower + a[k]) / 2f
    }

    /** Quickselect: afterwards a[k] is the k-th smallest and everything before it is no larger. */
    private fun select(a: FloatArray, lo0: Int, hi0: Int, k: Int) {
        var lo = lo0
        var hi = hi0
        while (hi > lo) {
            val mid = (lo + hi) ushr 1
            // Median of three keeps sorted and constant runs from going quadratic.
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

    private fun swap(a: FloatArray, i: Int, j: Int) {
        val t = a[i]
        a[i] = a[j]
        a[j] = t
    }

    /** numpy's default (linear) percentile of sorted values. */
    internal fun percentile(sorted: DoubleArray, q: Double): Double {
        val pos = q / 100 * (sorted.size - 1)
        val lo = pos.toInt()
        val hi = min(lo + 1, sorted.size - 1)
        return sorted[lo] + (sorted[hi] - sorted[lo]) * (pos - lo)
    }
}

/**
 * flickerDepth: half the peak-to-peak frame brightness swing, relative to the mean.
 * darkFrameShare: frames with rows too dark to use. noise: grey levels, after the detection blur.
 */
data class LightReport(val flickerDepth: Double, val darkFrameShare: Double, val noise: Double, val advice: List<String>)

/**
 * Lighting check for the placement coach, from a second or so of empty-court
 * video, fed one frame at a time so the clip never sits in memory. frameCount
 * fixes which frames the noise is measured on (every tenth of the clip),
 * matching the Python reference.
 *
 * Mirrors courtcmd/lighting.py (measure).
 */
class LightMeter(
    private val background: GrayFrame,
    private val frameCount: Int,
    /**
     * Every [rowStep]th row and [colStep]th column is measured. The flicker is a whole-frame brightness
     * swing and the dark check a band many rows tall, so a sparse grid reads them as the full picture
     * does at a fraction of the cost; the noise is still measured on every pixel.
     */
    rowStep: Int = 1,
    colStep: Int = 2,
    private val threads: Int = 1,
) {
    companion object {
        /** The grid setup measures on: about 270 rows by 240 columns of a 1080p frame, a sixteenth of the work. */
        const val SETUP_ROW_STEP = 4
        const val SETUP_COL_STEP = 8
        private const val MIN_GRID = 256
    }

    private val bg = Lighting.toFloat(background)
    private val w = background.width
    private val h = background.height
    // A small picture keeps every row it has: a dark band a few rows tall would fall between the steps.
    private val rowStep = rowStep.coerceAtMost(h / MIN_GRID).coerceAtLeast(1)
    private val colStep = colStep.coerceAtMost(w / MIN_GRID).coerceAtLeast(2)
    private val noiseStep = max(1, frameCount / 10)
    private val means = ArrayList<Double>()
    private var dark = 0
    private val noises = ArrayList<Double>()
    private val scratch = FloatArray(w)
    private var fg: Foreground? = null

    fun add(frame: GrayFrame) {
        require(frame.width == w && frame.height == h) { "Frame and background differ in size" }
        val index = means.size
        val g = if (rowStep == 1 && colStep == 2) Lighting.rowGain(frame.pixels, bg, w, h, scratch)
        else Lighting.smoothRowGain(FloatArray((h + rowStep - 1) / rowStep) { Lighting.rowRatio(frame.pixels, bg, w, it * rowStep, scratch, colStep) })
        means.add(g.sumOf { it.toDouble() } / g.size)
        if (g.min() < Lighting.MIN_GAIN) dark++
        if (index % noiseStep == 0) {
            val f = fg ?: Foreground(background, threads).also { fg = it }
            noises.add(f.measure(frame.pixels))
        }
    }

    fun report(): LightReport {
        require(means.isNotEmpty()) { "No frames measured" }
        val sorted = means.toDoubleArray().also { it.sort() }
        val depth = (Lighting.percentile(sorted, 98.0) - Lighting.percentile(sorted, 2.0)) / 2 / means.average()
        val darkShare = dark.toDouble() / means.size
        val ns = noises.sorted()
        val noise = if (ns.size % 2 == 1) ns[ns.size / 2] else (ns[ns.size / 2 - 1] + ns[ns.size / 2]) / 2
        val advice = mutableListOf<String>()
        if (depth > 0.1) advice.add("Lights flicker about ${percent(depth)}. The app corrects this.")
        if (darkShare > 0.05) {
            advice.add(
                "In ${percent(darkShare)} of frames the lights are almost off. Calls still work but tracks " +
                    "have gaps; switch to steadier lights if you can.",
            )
        }
        if (noise > 3) {
            advice.add("The court is dim, so the picture is noisy. Turn on more lights, or expect more NO CALL results on fast shots.")
        }
        return LightReport(depth, darkShare, noise, advice.ifEmpty { listOf("Lighting is good.") })
    }

    private fun percent(v: Double) = String.format(Locale.ROOT, "%.0f%%", v * 100)
}
