package com.courtcommander.court

/**
 * How rallies turn into points, games and a match. Implementations replay the
 * whole list of rally winners, so a [Match] never has to patch state.
 */
interface ScoringRules {
    /** The game's winner, or null while it is still being played. */
    fun gameWinner(score: GameScore): Team?

    /** The match after [rallies] (rally winners in order), best of [games] games. */
    fun replay(rallies: List<Team>, firstServer: Team, games: Int): MatchState
}

/** BWF rally scoring: every rally scores, games to 21. */
object BadmintonScoring : ScoringRules {
    /** 21 points, but from 20-all a two-point lead is needed, and 30 always wins. */
    override fun gameWinner(score: GameScore): Team? {
        val (a, b) = score
        return when {
            a == 30 || (a >= 21 && a - b >= 2) -> Team.A
            b == 30 || (b >= 21 && b - a >= 2) -> Team.B
            else -> null
        }
    }

    override fun replay(rallies: List<Team>, firstServer: Team, games: Int): MatchState {
        val needed = games / 2 + 1
        val finished = mutableListOf<GameScore>()
        var game = GameScore(0, 0)
        var server = firstServer
        var note: String? = null
        for (t in rallies) {
            game = game.add(t)
            server = t // the rally winner always serves next
            note = null
            val leader = game.of(t)
            val deciding = finished.size == games - 1
            if (leader == 11 && game.of(t.other) < 11) note = if (deciding) "Interval: change ends" else "Interval"
            gameWinner(game)?.let { w ->
                finished += game
                game = GameScore(0, 0)
                server = w // the game winner serves first in the next game
                note = if (finished.count { it.winner == w } >= needed) null else "Game to $w: change ends"
            }
            if (finished.count { it.winner == Team.A } >= needed || finished.count { it.winner == Team.B } >= needed) break
        }
        val winner = Team.entries.firstOrNull { t -> finished.count { it.winner == t } >= needed }
        if (winner == null && note == null) note = pointNote(game, finished, needed)
        return MatchState(finished, game, server, game.of(server) % 2 == 0, winner, note)
    }

    private fun pointNote(game: GameScore, finished: List<GameScore>, needed: Int): String? {
        for (t in Team.entries) {
            if (gameWinner(game.add(t)) == t) {
                val wouldWinMatch = finished.count { it.winner == t } + 1 >= needed
                return (if (wouldWinMatch) "Match point " else "Game point ") + t
            }
        }
        return null
    }
}

/**
 * USA Pickleball side-out scoring: only the serving side scores, games to
 * [pointsToWin] with a two-point lead and no cap.
 *
 * In doubles both partners serve before the serve passes (server 1, then
 * server 2), except at the start of each game, where the first serving side
 * gets only one server; that is why the opening call is "0-0-2". Each side out
 * starts from the right court, and the server switches court after every point.
 * Ends change after each game and, in the deciding game, when a side first
 * reaches half the target (6 in a game to 11).
 */
class PickleballScoring(val doubles: Boolean = true, val pointsToWin: Int = 11) : ScoringRules {
    override fun gameWinner(score: GameScore): Team? {
        val (a, b) = score
        return when {
            a >= pointsToWin && a - b >= 2 -> Team.A
            b >= pointsToWin && b - a >= 2 -> Team.B
            else -> null
        }
    }

    override fun replay(rallies: List<Team>, firstServer: Team, games: Int): MatchState {
        val needed = games / 2 + 1
        val half = (pointsToWin + 1) / 2
        val finished = mutableListOf<GameScore>()
        val winners = mutableListOf<Team>()
        var game = GameScore(0, 0)
        var opener = firstServer
        var server = opener
        var number = openingNumber()
        var fromRight = true
        var note: String? = null
        for (t in rallies) {
            note = null
            when {
                t == server -> {
                    game = game.add(t)
                    fromRight = !fromRight
                    val deciding = finished.size == games - 1
                    if (deciding && game.of(t) == half && game.of(t.other) < half) note = "Change ends"
                }
                // The partner serves from the court they are standing in, the other one.
                doubles && number == 1 -> {
                    number = 2
                    fromRight = !fromRight
                }
                else -> {
                    server = server.other
                    number = 1
                    // A singles server stands on the side of their score's parity.
                    fromRight = doubles || game.of(server) % 2 == 0
                }
            }
            gameWinner(game)?.let { w ->
                finished += game
                winners += w
                game = GameScore(0, 0)
                // The side that received first in this game serves first in the next.
                opener = opener.other
                server = opener
                number = openingNumber()
                fromRight = true
                note = if (winners.count { it == w } >= needed) null else "Game to $w: change ends"
            }
            if (Team.entries.any { t2 -> winners.count { it == t2 } >= needed }) break
        }
        val winner = Team.entries.firstOrNull { t -> winners.count { it == t } >= needed }
        if (winner == null && note == null) note = pointNote(game, server, winners, needed)
        return MatchState(
            finished = finished,
            current = game,
            server = server,
            serveFromRight = fromRight,
            winner = winner,
            note = note,
            serverNumber = if (doubles) number else null,
            gameWinners = winners,
        )
    }

    /** The score as the server calls it: serving side's score first, then the receivers', then the server number. */
    fun scoreCall(state: MatchState): String {
        val serving = state.current.of(state.server)
        val receiving = state.current.of(state.server.other)
        return listOfNotNull(serving, receiving, state.serverNumber).joinToString("-")
    }

    private fun openingNumber() = if (doubles) 2 else 1

    /** Only the serving side can win the next point, so only it can be on game point. */
    private fun pointNote(game: GameScore, server: Team, winners: List<Team>, needed: Int): String? {
        if (gameWinner(game.add(server)) != server) return null
        val wouldWinMatch = winners.count { it == server } + 1 >= needed
        return (if (wouldWinMatch) "Match point " else "Game point ") + server
    }
}
