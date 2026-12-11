package com.courtcommander.court

/**
 * How well a picture's white court lines sit where a saved court says they are: the brightness on
 * each line minus the brightness a little to either side, averaged along every line. Two readings of
 * the same picture (turned one way or another) can then be told apart by which one shows the lines
 * where the court puts them.
 */
object LineMatch {
    // Points looked at along each line, and how far to each side the floor is read, in picture pixels.
    private const val PER_LINE = 40
    private const val SIDE_PX = 8

    /**
     * Mean line-minus-floor brightness over every court line that falls inside a [width] x [height]
     * picture; [luma] reads a pixel's brightness and [scale] turns [cam]'s pixels into the picture's.
     * Zero when no line is in view.
     */
    fun contrast(width: Int, height: Int, cam: CameraPose, scale: Double, luma: (Int, Int) -> Int, sport: Sport = Sport.BADMINTON): Double {
        var sum = 0.0
        var n = 0
        for (r in sport.lines) {
            // Along the middle of the painted strip, the long way.
            val alongX = r.x1 - r.x0 >= r.y1 - r.y0
            for (i in 0..PER_LINE) {
                val t = i.toDouble() / PER_LINE
                val x = if (alongX) r.x0 + t * (r.x1 - r.x0) else (r.x0 + r.x1) / 2
                val y = if (alongX) (r.y0 + r.y1) / 2 else r.y0 + t * (r.y1 - r.y0)
                val p = Vec3(x, y, 0.0)
                if (cam.depth(p) <= 0.1) continue
                val q = cam.project(p)
                val u = (q.u / scale).toInt()
                val v = (q.v / scale).toInt()
                if (u < SIDE_PX || v < SIDE_PX || u >= width - SIDE_PX || v >= height - SIDE_PX) continue
                val side = (luma(u + SIDE_PX, v) + luma(u - SIDE_PX, v) + luma(u, v + SIDE_PX) + luma(u, v - SIDE_PX)) / 4.0
                sum += luma(u, v) - side
                n++
            }
        }
        return if (n == 0) 0.0 else sum / n
    }

    /**
     * How surely the court [cam] draws sits on the painted lines of a [width] x [height] picture: the
     * share of points along the drawn lines that have a painted line beside them, less the share the
     * same drawing finds when slid [SLIDE_PX] each way. Near 0 for a court drawn anywhere else; about
     * 0.1 and up for one on the paint. [luma] and [scale] as for [contrast].
     *
     * A painted line is a narrow ridge, darker on both sides; a player's edge or the floor's sheen is
     * brighter on one side only. It is looked for within [GIVE_PX] of the drawn line, as a phone's lens
     * bends long lines a few pixels away from a straight court. Sliding the drawing tells a court on
     * the paint from a busy picture where ridges turn up anywhere: lines of the next court, a patterned
     * floor.
     */
    fun onPaint(width: Int, height: Int, cam: CameraPose, scale: Double, luma: (Int, Int) -> Int, sport: Sport = Sport.BADMINTON): Double {
        val k = height / 1080.0
        val give = maxOf(2, (GIVE_PX * k).toInt())
        val gap = maxOf(2, (RIDGE_GAP_PX * k).toInt())
        val slide = SLIDE_PX * k
        val samples = ArrayList<DoubleArray>()
        for (r in sport.lines) {
            val alongX = r.x1 - r.x0 >= r.y1 - r.y0
            for (i in 0..PER_LINE) {
                val t = i.toDouble() / PER_LINE
                val x = if (alongX) r.x0 + t * (r.x1 - r.x0) else (r.x0 + r.x1) / 2
                val y = if (alongX) (r.y0 + r.y1) / 2 else r.y0 + t * (r.y1 - r.y0)
                val p = Vec3(x, y, 0.0)
                val ahead = Vec3(if (alongX) x + 0.1 else x, if (alongX) y else y + 0.1, 0.0)
                if (cam.depth(p) <= 0.1 || cam.depth(ahead) <= 0.1) continue
                val q = cam.project(p)
                val a = cam.project(ahead)
                val du = (a.u - q.u) / scale
                val dv = (a.v - q.v) / scale
                val n = kotlin.math.hypot(du, dv)
                if (n < 1e-9) continue
                // Picture point, and the unit step across the line.
                samples += doubleArrayOf(q.u / scale, q.v / scale, -dv / n, du / n)
            }
        }
        fun share(su: Double, sv: Double): Double {
            var hits = 0
            var n = 0
            val m = give + gap + 1
            for (s in samples) {
                val u = s[0] + su
                val v = s[1] + sv
                if (u < m || v < m || u >= width - m || v >= height - m) continue
                fun at(c: Int) = luma((u + c * s[2]).toInt(), (v + c * s[3]).toInt())
                var best = Int.MIN_VALUE
                for (c in -give..give) best = maxOf(best, at(c) - maxOf(at(c - gap), at(c + gap)))
                n++
                if (best > RIDGE_LUMA) hits++
            }
            return if (n == 0) 0.0 else hits.toDouble() / n
        }
        val slid = (share(slide, 0.0) + share(-slide, 0.0) + share(0.0, slide) + share(0.0, -slide)) / 4
        return share(0.0, 0.0) - slid
    }

    // Looked for this far either side of the drawn line, at 1080p: a lens's bend plus a snap's error.
    private const val GIVE_PX = 6

    // Floor read this far beside a line, at 1080p: past the paint of a near line, a few pixels wide.
    private const val RIDGE_GAP_PX = 5

    // How much brighter than the floor on both sides a line must be; painted lines are 50 brighter or more.
    private const val RIDGE_LUMA = 20

    // The drawing slid this far, at 1080p, to see what a court that is not on the paint scores.
    private const val SLIDE_PX = 30.0
}
