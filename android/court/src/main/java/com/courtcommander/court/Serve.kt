package com.courtcommander.court

import kotlin.math.abs

/**
 * Who won a rally, from the serve that starts the next one: in badminton the rally's winner always
 * serves next. It needs no line call, so a rally that ended in the net, in a tangle at the net, or
 * out of view is scored as soon as the next serve is seen.
 *
 * A serve is told from other shots by the laws: struck underarm, below 1.15 m, by a server standing
 * behind the short service line, into the far half. Only a rally's first shot is checked, and only
 * when the rally is known to start there ([RallyStory.startsRally]).
 */
object Serve {
    /** The laws' 1.15 m, with room for the fitted contact point being a little off. */
    const val MAX_HIT_M = 1.5

    /** The server stands behind the short service line, 1.98 m from the net; less a step for fit error. */
    const val MIN_FROM_NET_M = 1.5

    /** Court y the rally was served from, or null when its first shot is not clearly a serve. */
    fun serverY(story: RallyStory, sport: Sport = Sport.BADMINTON): Double? {
        if (!story.startsRally) return null
        val first = story.shots.firstOrNull() ?: return null
        val hit = first.hit ?: return null
        val landing = first.landing ?: return null
        val net = sport.netY
        if (hit.z > MAX_HIT_M || abs(hit.y - net) < MIN_FROM_NET_M) return null
        // Into the other half, past its short service line.
        if ((hit.y < net) == (landing.second < net) || abs(landing.second - net) < MIN_FROM_NET_M) return null
        return hit.y
    }

    /** Within this of the centre line, which service court the server stood in is not used. */
    const val CENTRE_MARGIN_M = 0.3

    /**
     * Whether a serve hit at court x [x] from the near end ([nearEnd]) or the far one came from the service
     * court the score says: the right one on the server's even score, the left on odd ([fromRight]).
     * Facing the net, a server's right is the far sideline (higher x) from the near end, the near one from
     * the far end. Null within [CENTRE_MARGIN_M] of the centre line, where it cannot be told.
     */
    fun courtFits(x: Double, nearEnd: Boolean, fromRight: Boolean, sport: Sport = Sport.BADMINTON): Boolean? {
        val offCentre = x - sport.width / 2
        if (abs(offCentre) < CENTRE_MARGIN_M) return null
        return ((offCentre > 0) == nearEnd) == fromRight
    }

    /** How the court would stand if a team won the point: who is at the near end, and whether its next serve is from the right. */
    data class After(val nearTeam: Team, val serveFromRight: Boolean)

    /**
     * The team that served this rally, so won the one before, with [after] saying how the court would
     * stand once that point is added: a game's last point changes ends before the next serve, and the
     * server's score says which service court they serve from. Null when it is not a clear serve, or
     * both or neither team fit.
     */
    fun winnerBefore(story: RallyStory, after: (Team) -> After, sport: Sport = Sport.BADMINTON): Team? {
        val y = serverY(story, sport) ?: return null
        val x = story.shots.first().hit!!.x
        val nearEnd = y < sport.netY
        return Team.entries.filter { t ->
            val a = after(t)
            if ((if (nearEnd) a.nearTeam else a.nearTeam.other) != t) return@filter false
            courtFits(x, nearEnd, a.serveFromRight, sport) != false
        }.singleOrNull()
    }
}
