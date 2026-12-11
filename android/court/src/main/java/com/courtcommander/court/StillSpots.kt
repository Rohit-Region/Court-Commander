package com.courtcommander.court

/**
 * Drops yellow spots that stay put: shine on a polished floor under hall lights. A shiny court gave
 * thirty such spots in every picture, and the shuttle follower hopped between them, making short
 * false flights. A flying shuttle crosses a patch of the picture in a picture or two; shine sits
 * there for seconds. So a spot is dropped when something was seen in that patch, or right next to
 * it, in most of the last [windowS] seconds.
 *
 * A shuttle that has just landed is still too, but it only becomes "still" after most of the window
 * has passed, by which time the landing has long been read from the first few still pictures.
 *
 * Some glare flickers instead of sitting still: the bright fringe at the rim of a wide lens, or shine
 * that comes and goes as players pass the lights. It is in a patch only some of the time, never most
 * of a second, so a longer memory catches it too: a patch that held a spot in [glareShare] of the
 * last [glareS] seconds is glare. A flying shuttle crosses a patch in a picture or two and comes
 * nowhere near that.
 *
 * The longer memory starts empty, so for its first seconds it would read flickering glare as rare and
 * keep it as flights. Its share is measured over the pictures seen so far instead, once there are
 * enough of them (half of [windowS]) that a shuttle passing a patch once cannot look like glare.
 */
class StillSpots(
    private val width: Int,
    private val height: Int,
    fps: Double,
    windowS: Double = 1.0,
    /** Share of the window a patch must have held a spot to count as shine. */
    private val share: Double = 0.6,
    glareS: Double = 8.0,
    /** Share of [glareS] a patch must have held a spot to count as flickering glare. */
    private val glareShare: Double = 0.2,
) {
    // Patches about 12 pixels across at 1080p: wider than shine wobbles, narrower than a shuttle moves.
    private val cell = maxOf(4, (12.0 * maxOf(width, height) / 1920.0).toInt())
    private val cols = width / cell + 1
    private val rows = height / cell + 1
    private val count = IntArray(cols * rows)
    private val window = maxOf(3, (windowS * fps).toInt())
    private val history = ArrayDeque<IntArray>()

    // Per patch, the share of recent pictures with a spot in it, each picture weighing [fade] and
    // older ones fading away: a running average over about [glareS] seconds.
    private val glare = FloatArray(cols * rows)
    private val fade = 1f / maxOf(1, (glareS * fps).toInt())

    // What [glare] would hold for a patch that had a spot in every picture seen so far; dividing by
    // scaling the bar by it measures the not-yet-full running average as a share of the pictures seen.
    private var filled = 0f
    private var seen = 0
    private val warm = window / 2

    /** The spots of one picture that are not shine; also remembers where this picture's spots were. */
    fun keep(spots: List<Candidate>): List<Candidate> {
        val need = (share * window).toInt()
        val glareNeed = if (seen < warm) Float.MAX_VALUE else (glareShare * filled).toFloat()
        val kept = spots.filter { (history.size < window || stillCount(it) < need) && glareAt(it) < glareNeed }
        remember(spots)
        return kept
    }

    private fun stillCount(c: Candidate): Int {
        val cx = (c.u / cell).toInt().coerceIn(0, cols - 1)
        val cy = (c.v / cell).toInt().coerceIn(0, rows - 1)
        var most = 0
        for (dy in -1..1) for (dx in -1..1) {
            val x = cx + dx
            val y = cy + dy
            if (x in 0 until cols && y in 0 until rows) most = maxOf(most, count[y * cols + x])
        }
        return most
    }

    private fun glareAt(c: Candidate): Float {
        val cx = (c.u / cell).toInt().coerceIn(0, cols - 1)
        val cy = (c.v / cell).toInt().coerceIn(0, rows - 1)
        var most = 0f
        for (dy in -1..1) for (dx in -1..1) {
            val x = cx + dx
            val y = cy + dy
            if (x in 0 until cols && y in 0 until rows) most = maxOf(most, glare[y * cols + x])
        }
        return most
    }

    private fun remember(spots: List<Candidate>) {
        // One count per patch per picture, however many spots fell in it.
        val cells = spots.map { c ->
            (c.v / cell).toInt().coerceIn(0, rows - 1) * cols + (c.u / cell).toInt().coerceIn(0, cols - 1)
        }.distinct().toIntArray()
        for (i in cells) count[i]++
        val keep = 1f - fade
        for (i in glare.indices) glare[i] *= keep
        for (i in cells) glare[i] += fade
        filled = filled * keep + fade
        seen++
        history.addLast(cells)
        if (history.size > window) for (i in history.removeFirst()) count[i]--
    }
}
