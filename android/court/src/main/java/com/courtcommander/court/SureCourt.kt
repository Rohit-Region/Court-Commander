package com.courtcommander.court

/**
 * Find court with no taps, saying so only when it is sure.
 *
 * [PinCourt.findCourt] searches real cameras behind the near baseline with the lens held fixed, and a
 * wrong lens bends the court onto the wrong lines. The Razr films through its main lens or its 0.5x
 * lens, and which one a clip came from is not known here, so both are tried, each followed by
 * [PinCourt.matchFar] to lay the far half on its paint, and the court whose lines stand out most
 * from the same lines slid a little off them is kept.
 *
 * How far it stands out ([PinCourt.Verdict.share] less [PinCourt.Verdict.off]) says whether to trust
 * it. On ten setups from 13 Nov to 8 Dec, two halls, both lenses, every court found right stood out by
 * 0.40 or more and every wrong one by 0.36 or less; [MIN_SURE] sits between. Below it nothing is
 * returned and the user places the circles: a wrong court saved quietly is worse than asking.
 */
object SureCourt {
    /** The court in the stored frame's full-size pixels, as the Play screen keeps it, and how sure the finder was. */
    class Found(val corners: List<Pixel>, val bend: Double, val sure: Double, val mainLens: Boolean)

    /** The Razr's main lens at 1080p, read off an empty court filmed with it on 8 Dec. */
    val RAZR_MAIN = PinCourt.Lens(0.72, -0.05, 0.0)

    const val MIN_SURE = 0.38

    // A court placed from the posts fits its own lens: longer than this share of the width is the main lens.
    private const val MAIN_LENS_SHARE = 0.65

    /**
     * For a replay whose saved court does not fit its picture at all: a court this sure is still far
     * likelier right than nothing, and is shown as a guess to check. Below it the finder has latched
     * onto the next court or the walls.
     */
    const val GUESS_SURE = 0.28

    /**
     * [pixels] is the stored frame, [width] by [height]; it turns [uprightDegrees] clockwise to stand
     * upright, as a video's rotation tag reads. Takes a few seconds: run it off the main thread.
     */
    fun find(width: Int, height: Int, pixels: ByteArray, uprightDegrees: Int = 0, minSure: Double = MIN_SURE): Found? {
        val turn = ((uprightDegrees % 360) + 360) % 360
        val sideways = turn % 180 != 0
        val uw = if (sideways) height else width
        val uh = if (sideways) width else height
        val upright = if (turn == 0) pixels else ByteArray(uw * uh).also { up ->
            for (v in 0 until height) for (u in 0 until width) {
                val (x, y) = toUpright(u, v, turn, width, height)
                up[y * uw + x] = pixels[v * width + u]
            }
        }
        val full = PinCourt.Picture(uw, uh, upright)
        // The lens figures are shares of the picture's width, measured on pictures about 960 wide.
        val img = if (full.w > 1200) full.halved() else full
        var best: Triple<PinCourt.Cam, Double, Boolean>? = null
        for ((lens, main) in listOf(RAZR_MAIN to true, PinCourt.RAZR_HALF to false)) {
            val cam = runCatching { PinCourt.findCourt(img, lens) }.getOrNull() ?: continue
            val near = PinCourt.TRACE.flatMap { (seg, _) -> PinCourt.holdLine(img, cam, emptyList(), seg) }
            val matched = runCatching { PinCourt.matchFar(img, cam, near) }.getOrDefault(cam)
            val v = PinCourt.judge(img, matched)
            val sure = v.share - v.off
            if (best == null || sure > best.second) best = Triple(matched, sure, main)
        }
        // The net posts, where both stand out: they place a court whose far half is too dark for the
        // lines alone (2 Dec: 0.38 from the posts, 0.22 from the lines). The surer of the two is kept.
        runCatching { PinCourt.courtFromPosts(img) }.getOrNull()?.let { cam ->
            val v = PinCourt.judge(img, cam)
            val sure = v.share - v.off
            if (best == null || sure > best!!.second) best = Triple(cam, sure, cam.f / img.w > MAIN_LENS_SHARE)
        }
        val (cam, sure, main) = best ?: return null
        if (sure < minSure) return null
        val app = runCatching { PinCourt.toApp(img, cam, uw, uh) }.getOrNull() ?: return null
        val stored = app.corners.map { p -> fromUpright(p, turn, width, height) }
        return Found(stored, app.bend, sure, main)
    }

    /** Where stored pixel ([u], [v]) lands once the frame is turned [turn] degrees clockwise. */
    private fun toUpright(u: Int, v: Int, turn: Int, width: Int, height: Int): Pair<Int, Int> = when (turn) {
        90 -> (height - 1 - v) to u
        180 -> (width - 1 - u) to (height - 1 - v)
        270 -> v to (width - 1 - u)
        else -> u to v
    }

    /** Back from the upright picture to the stored frame, for a point that may lie outside the picture. */
    private fun fromUpright(p: Pixel, turn: Int, width: Int, height: Int): Pixel = when (turn) {
        90 -> Pixel(p.v, height - 1 - p.u)
        180 -> Pixel(width - 1 - p.u, height - 1 - p.v)
        270 -> Pixel(width - 1 - p.v, p.u)
        else -> p
    }
}
