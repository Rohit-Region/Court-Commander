package com.courtcommander.court

import kotlin.math.abs
import kotlin.math.hypot

/** Where a shuttle placed on the floor was found, and the call the app makes on it. */
data class LineCheckResult(
    val contact: Pixel,
    val floorX: Double,
    val floorY: Double,
    val call: Call,
    /** Size of one pixel on the floor at the shuttle, in metres: the finest the check can resolve. */
    val metresPerPixel: Double,
)

/**
 * The 30-second trust test before play: a shuttle stood on a line must be called IN, with the
 * right distance. A shuttle that sits still cannot be found by motion, so the picture is compared
 * with the empty court filmed at Save court instead.
 *
 * The shuttle's contact point is taken as the lowest part of its outline in the image: for a
 * shuttle standing on its cork, that is the cork's front edge on the floor.
 */
object LineCheck {
    private const val MIN_AREA = 20
    private const val MAX_AREA = 20_000
    /** Grey levels a pixel must change by, at least, to count as the shuttle and not noise. */
    private const val MIN_DIFF = 25
    /** Only something placed near a line is a line check; a bag on the bench is not. */
    private const val NEAR_LINE_M = 0.5

    fun find(
        empty: GrayFrame,
        now: GrayFrame,
        cam: CameraPose,
        mode: Mode = Mode.DOUBLES,
        sport: Sport = Sport.BADMINTON,
    ): LineCheckResult? {
        require(empty.width == now.width && empty.height == now.height) { "the two pictures must be the same size" }
        val w = now.width
        val h = now.height
        val gain = exposureGain(empty, now)
        // Absolute change after evening out the exposure: the shuttle's white skirt is brighter
        // than the mat and its cork darker, so both directions count.
        val diff = IntArray(w * h) { i ->
            abs((now.pixels[i].toInt() and 0xFF) - ((empty.pixels[i].toInt() and 0xFF) * gain)).toInt()
        }
        val threshold = maxOf(MIN_DIFF, (6 * noiseMad(diff)).toInt())
        val seen = BooleanArray(w * h)
        var best: LineCheckResult? = null
        val stack = IntArray(w * h)
        for (start in 0 until w * h) {
            if (seen[start] || diff[start] < threshold) continue
            // Flood fill one blob, remembering its lowest rows and whether it touches the frame edge.
            var top = 0
            stack[top++] = start
            seen[start] = true
            var area = 0
            var lowest = -1
            var lowSumU = 0L
            var lowCount = 0
            var touchesEdge = false
            while (top > 0) {
                val p = stack[--top]
                val x = p % w
                val y = p / w
                area++
                if (x == 0 || y == 0 || x == w - 1 || y == h - 1) touchesEdge = true
                when {
                    y > lowest -> { lowest = y; lowSumU = x.toLong(); lowCount = 1 }
                    y == lowest -> { lowSumU += x; lowCount++ }
                }
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = x + dx
                    val ny = y + dy
                    if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                    val q = ny * w + nx
                    if (!seen[q] && diff[q] >= threshold) {
                        seen[q] = true
                        stack[top++] = q
                    }
                }
            }
            // People walk out of frame; a shuttle on the court never touches the edge.
            if (area !in MIN_AREA..MAX_AREA || touchesEdge) continue
            val contact = Pixel(lowSumU.toDouble() / lowCount, lowest + 0.5)
            val (fx, fy) = cam.imageToFloor(contact.u, contact.v)
            val margin = signedMargin(fx, fy, mode, sport)
            if (abs(margin) > NEAR_LINE_M) continue
            val mpp = metresPerPixel(cam, contact)
            // One pixel either way is how well the outline's bottom edge can be placed. A pixel covers
            // far more floor along the view than across it, so the uncertainty keeps its direction and
            // a sideline is judged on the fine across-the-court resolution.
            val call = classify(fx, fy, mode, pixelCovariance(cam, contact), sport = sport)
            val result = LineCheckResult(contact, fx, fy, call, mpp)
            if (best == null || abs(margin) < abs(best.call.marginM)) best = result
        }
        return best
    }

    /** Median brightness ratio over a sparse grid, so a change of exposure is not taken for a shuttle. */
    private fun exposureGain(empty: GrayFrame, now: GrayFrame): Double {
        val ratios = ArrayList<Double>()
        var i = 0
        while (i < empty.pixels.size) {
            val e = empty.pixels[i].toInt() and 0xFF
            if (e > 20) ratios += (now.pixels[i].toInt() and 0xFF).toDouble() / e
            i += 97
        }
        if (ratios.isEmpty()) return 1.0
        ratios.sort()
        return ratios[ratios.size / 2]
    }

    /** Median absolute difference over a sparse grid: the picture's noise, which sets the threshold. */
    private fun noiseMad(diff: IntArray): Double {
        val sample = IntArray((diff.size + 96) / 97) { diff[minOf(it * 97, diff.size - 1)] }
        sample.sort()
        return sample[sample.size / 2].toDouble()
    }

    /** Floor covariance of a one-pixel error in the image at [p]: the sum over the two pixel axes. */
    private fun pixelCovariance(cam: CameraPose, p: Pixel): Covariance2 {
        val (x0, y0) = cam.imageToFloor(p.u, p.v)
        val (x1, y1) = cam.imageToFloor(p.u + 1, p.v)
        val (x2, y2) = cam.imageToFloor(p.u, p.v + 1)
        val ax = x1 - x0
        val ay = y1 - y0
        val bx = x2 - x0
        val by = y2 - y0
        return Covariance2(ax * ax + bx * bx, ax * ay + bx * by, ay * ay + by * by)
    }

    private fun metresPerPixel(cam: CameraPose, p: Pixel): Double {
        val (x0, y0) = cam.imageToFloor(p.u, p.v)
        val (x1, y1) = cam.imageToFloor(p.u + 1, p.v)
        val (x2, y2) = cam.imageToFloor(p.u, p.v + 1)
        return maxOf(hypot(x1 - x0, y1 - y0), hypot(x2 - x0, y2 - y0))
    }
}
