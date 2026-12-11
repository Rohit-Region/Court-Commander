package com.courtcommander.court

/** The two sides of the net. */
enum class Team { A, B;
    val other get() = if (this == A) B else A
}

/** Score of one game. */
data class GameScore(val a: Int, val b: Int) {
    fun of(t: Team) = if (t == Team.A) a else b
    fun add(t: Team) = if (t == Team.A) copy(a = a + 1) else copy(b = b + 1)

    /** The winner under badminton rules; other sports ask their [ScoringRules]. */
    val winner: Team? get() = BadmintonScoring.gameWinner(this)

    override fun toString() = "$a-$b"
}

/** Everything a scoreboard shows, worked out from the rallies played so far. */
data class MatchState(
    val finished: List<GameScore>,
    val current: GameScore,
    val server: Team,
    /** The server serves from the right service court on an even score, from the left on an odd one. */
    val serveFromRight: Boolean,
    val winner: Team?,
    /** What the umpire would say now, if anything: interval, change ends, game point, match point. */
    val note: String?,
    /** 1 or 2 in pickleball doubles, where both partners serve before a side out; null otherwise. */
    val serverNumber: Int? = null,
    /** Winner of each game in [finished]; a finished score alone does not say who won under every rule set. */
    val gameWinners: List<Team> = finished.mapNotNull { it.winner },
) {
    fun gamesWon(t: Team) = gameWinners.count { it == t }
}

/**
 * A match under some [ScoringRules]: best of [games] games.
 * Only the order of rally winners is stored, so undo is exact and the state is
 * always recomputed from the rallies rather than patched.
 */
class Match(
    private val firstServer: Team = Team.A,
    private val games: Int = 3,
    private val rules: ScoringRules = BadmintonScoring,
) {
    private val rallies = mutableListOf<Team>()

    val state: MatchState get() = rules.replay(rallies, firstServer, games)

    val ralliesPlayed: Int get() = rallies.size

    /** Records that [team] won the rally; ignored once the match is over. */
    fun point(team: Team) {
        if (state.winner == null) rallies += team
    }

    fun undo(): Boolean = rallies.removeLastOrNull() != null

    companion object {
        fun replay(rallies: List<Team>, firstServer: Team, games: Int): MatchState =
            BadmintonScoring.replay(rallies, firstServer, games)
    }
}
