package com.courtcommander.court

import kotlin.math.hypot

/**
 * One person as the pose model saw them: the body points it reports, in picture pixels, null
 * where it could not place one. Indices follow the 33-point body model (0 nose, 11 and 12
 * shoulders, 13 and 14 elbows, 15 and 16 wrists, 23 and 24 hips, 25 and 26 knees, 27 and 28
 * ankles, 29 and 30 heels, 31 and 32 toes; even numbers are the person's right side).
 */
class Body(val points: List<Pixel?>) {
    init {
        require(points.size == POINTS) { "A body has $POINTS points" }
    }

    /** Where the person stands in the picture: between the two feet, each at its lowest point, which is the one on the floor. */
    fun feet(): Pixel? {
        val each = listOf(LEFT_FOOT, RIGHT_FOOT).mapNotNull { foot -> foot.mapNotNull { points[it] }.maxByOrNull { it.v } }
        if (each.isEmpty()) return null
        return Pixel(each.map { it.u }.average(), each.map { it.v }.average())
    }

    /** Left-to-right place in the picture, for ordering players on the same side. */
    fun across(): Double? = listOfNotNull(points[LEFT_HIP], points[RIGHT_HIP], feet()).takeIf { it.isNotEmpty() }?.map { it.u }?.average()

    companion object {
        const val POINTS = 33
        const val NOSE = 0
        const val LEFT_SHOULDER = 11
        const val RIGHT_SHOULDER = 12
        const val LEFT_WRIST = 15
        const val RIGHT_WRIST = 16
        const val LEFT_HIP = 23
        const val RIGHT_HIP = 24
        const val LEFT_ANKLE = 27
        const val RIGHT_ANKLE = 28
        private val LEFT_FOOT = listOf(27, 29, 31)
        private val RIGHT_FOOT = listOf(28, 30, 32)
    }
}

/** A player named for the scoreboard: [label] is P1 to P4, [floor] where they stand in court metres when the court is known. */
data class NamedPlayer(val label: String, val team: Team, val body: Body, val floor: Pair<Double, Double>?)

/**
 * Names the people in the picture by where they stand: the near team's players on the near half,
 * the far team's on the far half, left to right as the camera sees them. Team A is P1 (and P2 in
 * doubles), team B is P2 in singles or P3 and P4 in doubles, so a name follows its team through
 * the change of ends.
 *
 * Anyone standing further than [OFF_COURT_M] outside the court (a coach, the next pair waiting)
 * is left out, and each half keeps at most as many players as the game has a side.
 */
object PlayerNames {
    const val OFF_COURT_M = 1.5

    /**
     * Past a sideline players seldom stand further than this, while the hall's wall, its mural and the kit
     * bags start not far beyond: on 9 Dec a shape by the left wall, 1.2 m out, was named P4.
     */
    const val OFF_SIDE_M = 1.0

    /**
     * Whether [b] looks as tall as a person standing at [floor] would from this camera: from the feet up
     * to the shoulders, between a deep lunge and a jump. A shape on a wall or a bag found as a body has
     * feet that put it somewhere its size does not fit. A body without shoulders is not judged.
     */
    fun personSized(b: Body, floor: Pair<Double, Double>, cam: CameraPose): Boolean {
        val feet = b.feet() ?: return true
        val top = listOfNotNull(b.points[Body.LEFT_SHOULDER], b.points[Body.RIGHT_SHOULDER]).minOfOrNull { it.v } ?: return true
        val seen = feet.v - top
        val ground = cam.project(Vec3(floor.first, floor.second, 0.0))
        val shoulders = cam.project(Vec3(floor.first, floor.second, SHOULDER_M))
        val expected = ground.v - shoulders.v
        if (expected <= 1.0) return true
        return seen / expected in MIN_HEIGHT_SHARE..MAX_HEIGHT_SHARE
    }

    // A standing adult's shoulders, and how far a lunge brings them down or a jump takes the feet up.
    private const val SHOULDER_M = 1.45
    private const val MIN_HEIGHT_SHARE = 0.45
    private const val MAX_HEIGHT_SHARE = 1.9

    fun name(bodies: List<Body>, cam: CameraPose?, nearTeam: Team, doubles: Boolean, sport: Sport = Sport.BADMINTON): List<NamedPlayer> {
        val perSide = if (doubles) 2 else 1
        val placed = bodies.mapNotNull { b ->
            val feet = b.feet() ?: return@mapNotNull null
            val floor = cam?.let { runCatching { it.imageToFloor(feet.u, feet.v) }.getOrNull() }
            Triple(b, feet, floor)
        }
        val (near, far) = if (cam != null) {
            val on = placed.filter { (b, _, f) ->
                f != null && f.first in -OFF_SIDE_M..sport.width + OFF_SIDE_M && f.second in -OFF_COURT_M..sport.length + OFF_COURT_M &&
                    personSized(b, f, cam)
            }
            on.partition { it.third!!.second < sport.netY }
        } else {
            // No court yet: the lower half of the people in the picture are the nearer ones.
            val byDepth = placed.sortedByDescending { it.second.v }
            byDepth.take((byDepth.size + 1) / 2) to byDepth.drop((byDepth.size + 1) / 2)
        }
        fun side(list: List<Triple<Body, Pixel, Pair<Double, Double>?>>, team: Team, nearHalf: Boolean): List<NamedPlayer> {
            // The players nearest the middle of their half are the ones playing, if more stand there.
            val mid = sport.length / 4 * (if (nearHalf) 1 else 3)
            val playing = list.sortedBy { (_, _, f) -> f?.let { hypot(it.first - sport.width / 2, it.second - mid) } ?: 0.0 }.take(perSide)
            val ordered = playing.sortedBy { it.first.across() ?: it.second.u }
            return ordered.mapIndexed { i, (b, _, f) -> NamedPlayer(label(team, i, doubles), team, b, f) }
        }
        return side(near, nearTeam, true) + side(far, nearTeam.other, false)
    }

    private fun label(team: Team, i: Int, doubles: Boolean): String = when {
        !doubles -> if (team == Team.A) "P1" else "P2"
        team == Team.A -> "P${1 + i}"
        else -> "P${3 + i}"
    }
}

/**
 * A player missed for a look, kept where they were last seen for up to [holdS] seconds. A doubles
 * partner hidden behind the other, or a player the finder dropped for one look, would otherwise vanish
 * from the court map and could not be the one who hit the shuttle at that moment. Held players come
 * after the ones seen, so whatever counts the players found can still tell them apart.
 */
class PlayerHold(private val holdS: Double = 0.5) {
    private val last = HashMap<String, Pair<NamedPlayer, Double>>()

    fun apply(seen: List<NamedPlayer>, timeS: Double): List<NamedPlayer> {
        for (p in seen) last[p.label] = p to timeS
        last.entries.removeAll { timeS - it.value.second > holdS }
        return seen + last.values.filter { (p, _) -> seen.none { it.label == p.label } }.map { it.first }
    }
}

/**
 * Names that stay with the person. [PlayerNames] names by place every time, so doubles partners who
 * cross swap names, and so do the racket hands learned for them. Here names are given by place
 * once, then each name follows whoever is now nearest where that player last stood, within their
 * own team (a team never crosses the net). A player out of sight for a moment keeps their name for
 * [holdS] seconds. A change of ends, or of singles and doubles, gives names afresh.
 *
 * Only with a court: without one, positions are pixels, not metres, and names stay by place.
 */
class PlayerNamer(private val holdS: Double = 3.0, private val sport: Sport = Sport.BADMINTON) {
    private class Seen(val at: Pair<Double, Double>, val timeS: Double)

    private val last = HashMap<String, Seen>()
    private var near: Team? = null
    private var doubles: Boolean? = null

    fun name(bodies: List<Body>, cam: CameraPose?, nearTeam: Team, doubles: Boolean, timeS: Double): List<NamedPlayer> {
        val byPlace = PlayerNames.name(bodies, cam, nearTeam, doubles, sport)
        if (cam == null) return byPlace
        if (nearTeam != near || doubles != this.doubles) {
            last.clear()
            near = nearTeam
            this.doubles = doubles
        }
        val out = ArrayList<NamedPlayer>()
        for (team in Team.entries) {
            val mine = byPlace.filter { it.team == team && it.floor != null }
            val labels = placeLabels(team, doubles)
            out += assign(mine, labels, timeS)
        }
        for (p in out) last[p.label] = Seen(p.floor!!, timeS)
        return out
    }

    private fun placeLabels(team: Team, doubles: Boolean): List<String> = when {
        !doubles -> listOf(if (team == Team.A) "P1" else "P2")
        team == Team.A -> listOf("P1", "P2")
        else -> listOf("P3", "P4")
    }

    /** The cheapest way to give [labels] to [players]: distance from where each label was last, or a fixed cost for a label not seen lately. */
    private fun assign(players: List<NamedPlayer>, labels: List<String>, timeS: Double): List<NamedPlayer> {
        if (players.isEmpty()) return emptyList()
        val known = labels.filter { l -> last[l]?.let { timeS - it.timeS <= holdS } == true }
        // Nobody to follow yet: the names by place stand.
        if (known.isEmpty()) return players
        fun cost(p: NamedPlayer, l: String): Double {
            val seen = last[l]?.takeIf { timeS - it.timeS <= holdS } ?: return UNSEEN_COST_M
            return kotlin.math.hypot(p.floor!!.first - seen.at.first, p.floor.second - seen.at.second)
        }
        var best: List<String>? = null
        var bestCost = Double.MAX_VALUE
        for (order in orders(labels, players.size)) {
            val c = players.indices.sumOf { cost(players[it], order[it]) }
            if (c < bestCost) { bestCost = c; best = order }
        }
        return players.mapIndexed { i, p -> p.copy(label = best!![i]) }
    }

    /** Every way to pick [n] of [labels] in order: at most two of two here. */
    private fun orders(labels: List<String>, n: Int): List<List<String>> =
        if (n == 0) listOf(emptyList()) else labels.flatMap { l -> orders(labels - l, n - 1).map { listOf(l) + it } }

    private companion object {
        // A name not seen for a while goes to a new face only when no seen name is nearer than this.
        const val UNSEEN_COST_M = 1.5
    }
}

/**
 * Which hand holds the racket. A racket seen right next to a wrist is a vote for that hand; once
 * one hand has enough votes it is kept for that player, since nobody changes hands mid-match,
 * and only a clear run of rackets in the other hand changes it. Rackets found anywhere else
 * (the detector also boxes shoes and net-post feet) never count.
 *
 * Until a racket has been seen in someone's hand, the wrist that moves more stands in.
 */
class RacketHands {
    private val travel = HashMap<String, DoubleArray>()
    private val last = HashMap<String, Array<Pixel?>>()
    private val votes = HashMap<String, IntArray>()
    private val kept = HashMap<String, Int>()

    /**
     * Updates from this picture, given the middles of any rackets found in it, and returns the racket
     * wrist index ([Body.LEFT_WRIST] or [Body.RIGHT_WRIST]) for each label it can tell.
     */
    fun update(players: List<NamedPlayer>, rackets: List<Pixel> = emptyList()): Map<String, Int> {
        countRackets(players, rackets)
        val out = HashMap<String, Int>()
        for (p in players) {
            val moved = moved(p)
            val v = votes[p.label]
            val keep = kept[p.label]
            val choice = when {
                v == null -> null
                keep == null && maxOf(v[0], v[1]) >= MIN_VOTES && maxOf(v[0], v[1]) >= SURE_SHARE * (v[0] + v[1]) -> if (v[0] > v[1]) 0 else 1
                keep != null && v[1 - keep] - v[keep] >= SWITCH_LEAD -> 1 - keep
                else -> keep
            }
            if (choice != null && choice != keep) {
                kept[p.label] = choice
                // The new hand starts level, so changing back needs as clear a run as changing did.
                votes[p.label] = IntArray(2).also { it[choice] = MIN_VOTES }
            }
            val k = kept[p.label]
            when {
                k != null -> out[p.label] = WRISTS[k]
                moved != null -> out[p.label] = moved
            }
        }
        return out
    }

    private fun countRackets(players: List<NamedPlayer>, rackets: List<Pixel>) {
        for (r in rackets) {
            // The wrist nearest this racket, in body heights so near and far players count alike.
            var best: Pair<String, Int>? = null
            var bestD = Double.MAX_VALUE
            var otherD = Double.MAX_VALUE
            for (p in players) {
                val size = bodySize(p.body) ?: continue
                val d = WRISTS.map { w -> p.body.points[w]?.let { hypot(it.u - r.u, it.v - r.v) / size } ?: Double.MAX_VALUE }
                val k = if (d[0] <= d[1]) 0 else 1
                if (d[k] < bestD) {
                    bestD = d[k]
                    otherD = d[1 - k]
                    best = p.label to k
                }
            }
            val (label, k) = best ?: continue
            // Hands together (a two-handed backhand, a serve held at the waist) say nothing about which one holds it.
            if (bestD <= NEAR_WRIST && otherD >= bestD * CLEAR_RATIO) votes.getOrPut(label) { IntArray(2) }[k]++
        }
    }

    /** The wrist that has moved more over the last few seconds, when one clearly has. */
    private fun moved(p: NamedPlayer): Int? {
        val now = arrayOf(p.body.points[Body.LEFT_WRIST], p.body.points[Body.RIGHT_WRIST])
        val size = bodySize(p.body) ?: return null
        val t = travel.getOrPut(p.label) { DoubleArray(2) }
        last[p.label]?.let { before ->
            for (k in 0..1) {
                val a = before[k] ?: continue
                val b = now[k] ?: continue
                t[k] = t[k] * FADE + hypot(b.u - a.u, b.v - a.v) / size
            }
        }
        last[p.label] = now
        val (l, r) = t[0] to t[1]
        return if (maxOf(l, r) >= MIN_TRAVEL && maxOf(l, r) >= SURE_RATIO * minOf(l, r)) (if (l > r) Body.LEFT_WRIST else Body.RIGHT_WRIST) else null
    }

    companion object {
        private val WRISTS = listOf(Body.LEFT_WRIST, Body.RIGHT_WRIST)
        private const val FADE = 0.97
        private const val MIN_TRAVEL = 1.0
        private const val SURE_RATIO = 1.3

        // A racket's middle sits about a forearm's length past the hand: within half a body height.
        private const val NEAR_WRIST = 0.5
        private const val CLEAR_RATIO = 1.5

        // A few sightings to decide, three in four of them in the same hand; a clear run to change.
        private const val MIN_VOTES = 3
        private const val SURE_SHARE = 0.75
        private const val SWITCH_LEAD = 8

        /** Shoulder to ankle in pixels: the player's height in the picture, near enough. */
        fun bodySize(b: Body): Double? {
            val top = listOfNotNull(b.points[Body.LEFT_SHOULDER], b.points[Body.RIGHT_SHOULDER]).minOfOrNull { it.v } ?: return null
            val bottom = b.feet()?.v ?: return null
            return (bottom - top).takeIf { it > 1.0 }
        }

        /** The racket hand is above the head: a smash, clear or overhead drop is coming. */
        fun overhead(b: Body, wrist: Int): Boolean {
            val w = b.points[wrist] ?: return false
            val head = b.points[Body.NOSE] ?: return false
            return w.v < head.v
        }
    }
}
