package com.courtcommander.court

import kotlin.math.abs
import kotlin.math.hypot

/** One placing of a player's feet: [t] seconds into the session, court metres, and the rally in play then (null between rallies). */
data class MoveSample(val t: Double, val label: String, val teamA: Boolean, val x: Double, val y: Double, val rally: Int?)

/** Where a player spends their time on their own half, as shares of their placings: front, middle and back. */
data class Zones(val front: Double, val middle: Double, val back: Double)

/** One player's movement over a session. */
data class PlayerMoves(
    val label: String,
    val teamA: Boolean,
    /** Metres moved while rallies were in play: what the play asked of them, not the walk to fetch the shuttle. */
    val rallyMetres: Double,
    /** Metres moved over the whole session, between rallies too. */
    val totalMetres: Double,
    /** Metres moved in each rally, by rally number. */
    val perRally: Map<Int, Double>,
    val zones: Zones,
    /** Placings per [Movement.CELL_M] cell, rows from the near baseline up, columns from the left sideline; the court plus [Movement.MARGIN_M] round it. */
    val heat: Array<IntArray>,
) {
    val rallies: Int get() = perRally.size
    val metresPerRally: Double? get() = if (perRally.isEmpty()) null else rallyMetres / perRally.size
}

/**
 * How far each player moved and where, from their feet as live tracking placed them a few times a
 * second. A placing wobbles by a step or so, and summed as it comes that wobble alone would add
 * hundreds of metres to a player standing still. So each placing is replaced by the middle of it and
 * its two neighbours, which drops a single wild placing and, unlike an average over time, does not
 * cut the corners of a quick change of direction; steps shorter than the wobble are not counted as
 * movement, and a jump faster than anyone runs (two players' names swapped for a moment) is not
 * counted at all.
 */
object Movement {
    const val CELL_M = 0.5
    const val MARGIN_M = 1.0

    // Over this many seconds unseen, the player is picked up again rather than walked to.
    private const val MAX_GAP_S = 1.5
    // Faster than a sprint between placings: a wrong name, not a run.
    private const val MAX_SPEED_MS = 8.0
    // Shorter than this in one step is the placing's wobble.
    private const val MIN_STEP_M = 0.08

    // Depths from the net on a player's own half: in front of the short service line, behind the
    // last third, between.
    private const val FRONT_M = 1.98
    private const val BACK_M = 4.47

    fun of(samples: List<MoveSample>, sport: Sport = Sport.BADMINTON): List<PlayerMoves> =
        samples.groupBy { it.label }.map { (label, own) -> player(label, own.sortedBy { it.t }, sport) }.sortedBy { it.label }

    private fun player(label: String, s: List<MoveSample>, sport: Sport): PlayerMoves {
        var total = 0.0
        var inRallies = 0.0
        val perRally = LinkedHashMap<Int, Double>()
        var front = 0
        var middle = 0
        var back = 0
        val cols = ((sport.width + 2 * MARGIN_M) / CELL_M).toInt()
        val rows = ((sport.length + 2 * MARGIN_M) / CELL_M).toInt()
        val heat = Array(rows) { IntArray(cols) }
        val path = middles(s)
        var ex = 0.0
        var ey = 0.0
        var lastT = Double.NEGATIVE_INFINITY
        for ((i, p) in s.withIndex()) {
            val (px, py) = path[i]
            if (p.t - lastT <= MAX_GAP_S) {
                val step = hypot(px - ex, py - ey)
                val fast = step / (p.t - lastT).coerceAtLeast(1e-3) > MAX_SPEED_MS
                if (!fast && step >= MIN_STEP_M) {
                    total += step
                    p.rally?.let { r ->
                        inRallies += step
                        perRally[r] = (perRally[r] ?: 0.0) + step
                    }
                }
            }
            // Moved on to every placing, counted or not: a wobble is not saved up into a step later.
            ex = px
            ey = py
            p.rally?.let { r -> perRally.putIfAbsent(r, 0.0) }
            lastT = p.t
            val depth = abs(ey - sport.netY)
            when {
                depth < FRONT_M -> front++
                depth > BACK_M -> back++
                else -> middle++
            }
            val c = ((ex + MARGIN_M) / CELL_M).toInt()
            val r = ((ey + MARGIN_M) / CELL_M).toInt()
            if (r in 0 until rows && c in 0 until cols) heat[r][c]++
        }
        val n = (front + middle + back).coerceAtLeast(1).toDouble()
        return PlayerMoves(label, s.first().teamA, inRallies, total, perRally, Zones(front / n, middle / n, back / n), heat)
    }

    /** Each placing as the middle of it and its neighbours, each way on its own; a placing after a gap has none before it. */
    private fun middles(s: List<MoveSample>): List<Pair<Double, Double>> = s.indices.map { i ->
        val near = (i - 1..i + 1).filter { k -> k in s.indices && abs(s[k].t - s[i].t) <= MAX_GAP_S }
        if (near.size < 3) s[i].x to s[i].y
        else near.map { s[it].x }.sorted()[1] to near.map { s[it].y }.sorted()[1]
    }
}
