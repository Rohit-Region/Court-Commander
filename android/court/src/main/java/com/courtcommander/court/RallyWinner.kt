package com.courtcommander.court

import kotlin.math.max

/**
 * Who won a rally: the point the scoreboard would otherwise wait for a player to tap. Where the
 * shuttle ended, who touched it last, and which team is at which end settle it.
 *
 * - Down inside a team's half (IN, missed, or touched and dropped on their own side): that team
 *   did not return it, so the other team wins the rally.
 * - OUT: whoever touched it last put it out, so the other team wins. Without the last touch, the
 *   team at the end where it landed wins, since nearly always the other team hit it there.
 * - Into the net: whoever hit it there loses.
 *
 * TOO CLOSE, NO CALL and a rally whose end was not seen give no winner: the players decide those,
 * as without the app. The near half is the phone's half (see [CornerLabels]).
 */
object RallyWinner {
    /** In a deciding game the ends change when the leading side reaches this. */
    const val DECIDER_CHANGE_AT = 11

    /**
     * The team at the near end now, given the team that started the match there. Badminton changes
     * ends after every game, and in the deciding game once the leader reaches [DECIDER_CHANGE_AT].
     */
    fun nearTeam(state: MatchState, startNear: Team, games: Int = 3): Team {
        var changes = state.finished.size
        val deciding = state.finished.size == games - 1
        if (deciding && max(state.current.a, state.current.b) >= DECIDER_CHANGE_AT) changes++
        return if (changes % 2 == 0) startNear else startNear.other
    }

    /** From a line call alone, where nothing says who touched it last. */
    fun winner(verdict: Verdict, landingY: Double, nearTeam: Team, sport: Sport = Sport.BADMINTON): Team? = when (verdict) {
        Verdict.IN -> winner(RallyEnd.IN, landingY, null, nearTeam, sport)
        Verdict.OUT -> winner(RallyEnd.OUT, landingY, null, nearTeam, sport)
        else -> null
    }

    /** Closer to a line than this, live tracking's landing is not trusted to say IN or OUT. */
    const val LIVE_LINE_MARGIN_M = 0.15

    /**
     * False for a live landing too far outside the lines to be where a shuttle came down: on 9 Dec a
     * replayed rally was given to a side from a fit 6 m behind the near baseline, behind the camera.
     */
    fun plausible(landing: Pair<Double, Double>, mode: Mode, sport: Sport = Sport.BADMINTON): Boolean =
        signedMargin(landing.first, landing.second, mode, sport) > -MAX_OUT_M

    // Wider than any real out: a lifted clear overhit, or a shuttle bouncing off the back wall.
    private const val MAX_OUT_M = 3.0

    /**
     * From live tracking at the end of a rally: where its last shot was coming down and which team
     * hit it. Null when the landing is near a line, or on the hitter's own side (a net cord or a
     * miss the tracker read wrong), where only the full check or the players can say.
     */
    fun fromLive(landing: Pair<Double, Double>, hitter: Team?, mode: Mode, nearTeam: Team, sport: Sport = Sport.BADMINTON): Team? {
        val (x, y) = landing
        val margin = signedMargin(x, y, mode, sport)
        if (kotlin.math.abs(margin) < LIVE_LINE_MARGIN_M) return null
        fun teamAt(v: Double) = if (v < sport.netY) nearTeam else nearTeam.other
        if (hitter != null && teamAt(y) == hitter) return null
        return if (margin > 0) teamAt(y).other else hitter?.other ?: teamAt(y)
    }

    /**
     * The best guess when [fromLive] cannot say: the team on whose half it came down lost. Near a line
     * that reads it as in, the commoner ending; on the hitter's own half the hitter lost either way.
     */
    fun guessLive(landing: Pair<Double, Double>, nearTeam: Team, sport: Sport = Sport.BADMINTON): Team =
        if (landing.second < sport.netY) nearTeam.other else nearTeam

    /** [landingY]: court y where it came down; [lastTouchY]: court y of the last player to touch it. */
    fun winner(end: RallyEnd, landingY: Double?, lastTouchY: Double?, nearTeam: Team, sport: Sport = Sport.BADMINTON): Team? {
        fun teamAt(y: Double) = if (y < sport.netY) nearTeam else nearTeam.other
        return when (end) {
            RallyEnd.IN, RallyEnd.OWN_SIDE -> landingY?.let { teamAt(it).other }
            RallyEnd.OUT -> lastTouchY?.let { teamAt(it).other } ?: landingY?.let { teamAt(it) }
            RallyEnd.NET -> lastTouchY?.let { teamAt(it).other }
            RallyEnd.TOO_CLOSE, RallyEnd.UNSEEN -> null
        }
    }
}
