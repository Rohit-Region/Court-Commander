package com.courtcommander.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.courtcommander.court.Match
import com.courtcommander.court.MatchState
import com.courtcommander.court.Team
import com.courtcommander.court.Replay3D
import org.json.JSONArray
import org.json.JSONObject

/**
 * The match being played, shared by the Score tab, the call card and the
 * second-phone display. Compose state, so every screen redraws on a point;
 * the display server reads it from its own thread, which snapshot state allows.
 */
object Scoreboard {
    var nameA by mutableStateOf("Team A")
    var nameB by mutableStateOf("Team B")
    var lastCall by mutableStateOf<RallyCall?>(null)

    private var match = Match()
    var state: MatchState by mutableStateOf(match.state)
        private set

    fun name(t: Team) = if (t == Team.A) nameA else nameB

    /** The team at the phone's end now: the ends change by the rules as games are played. */
    fun nearTeamNow(): Team = com.courtcommander.court.RallyWinner.nearTeam(state, startNear)

    /** Where [t] is playing now, so "Team A" can be told from "Team B" on court: nearest the phone or the far end. */
    fun side(t: Team) = if (t == nearTeamNow()) "near side" else "far side"

    /** [t]'s name with where it is playing: what a point button and a point message say. */
    fun withSide(t: Team) = "${name(t)} · ${side(t)}"

    /** Whose half court y [y] is in, and which end that is: where a shuttle came down. */
    fun halfOf(y: Double): String {
        val near = nearTeamNow()
        val t = if (y < com.courtcommander.court.Sport.BADMINTON.netY) near else near.other
        return "${name(t)} half · ${if (t == near) "near" else "far"}"
    }

    /** Give the rally from its line call, after a few seconds to cancel, instead of waiting for a tap. */
    var autoPoints by mutableStateOf(true)

    /** The side at the phone's end when the match started; the ends then change by the rules. */
    var startNear by mutableStateOf(Team.A)

    private var settingsLoaded = false

    fun loadSettings(context: android.content.Context) {
        if (settingsLoaded) return
        settingsLoaded = true
        val p = prefs(context)
        autoPoints = p.getBoolean("auto_points", true)
        startNear = if (p.getString("start_near", "A") == "B") Team.B else Team.A
    }

    fun saveSettings(context: android.content.Context) =
        prefs(context).edit().putBoolean("auto_points", autoPoints).putString("start_near", startNear.name).apply()

    private fun prefs(context: android.content.Context) = context.getSharedPreferences("score", android.content.Context.MODE_PRIVATE)

    /** Who won the rally by this call, or null when the call leaves it to the players or the score is not automatic. */
    fun autoWinner(call: RallyCall): Team? {
        if (!autoPoints || state.winner != null) return null
        val verdict = when (call.label) {
            "IN" -> com.courtcommander.court.Verdict.IN
            "OUT" -> com.courtcommander.court.Verdict.OUT
            else -> return null
        }
        val y = call.landingY ?: return null
        return com.courtcommander.court.RallyWinner.winner(verdict, y, nearTeamNow())
    }

    /**
     * The winner by the side of the line the landing was read on, for a call not sure enough to make
     * (NO CALL, TOO CLOSE): null when automatic points are off or the landing is not known. Waiting for
     * a tap held the score up into the next rally (9 Dec); a misread is one Undo away.
     */
    fun guessWinner(call: RallyCall): Team? {
        if (!autoPoints || state.winner != null) return null
        if (call.label != "NO CALL" && call.label != "TOO CLOSE") return null
        val y = call.landingY ?: return null
        val verdict = if (call.marginCm >= 0) com.courtcommander.court.Verdict.IN else com.courtcommander.court.Verdict.OUT
        return com.courtcommander.court.RallyWinner.winner(verdict, y, nearTeamNow())
    }

    /**
     * The winner of a rally that ended with no line call (into the net, or dropped on the toucher's
     * own side), from its story; null when automatic points are off or the story cannot say.
     */
    fun storyWinner(story: com.courtcommander.court.RallyStory): Team? {
        if (!autoPoints || state.winner != null) return null
        return story.winner(com.courtcommander.court.RallyWinner.nearTeam(state, startNear))
    }

    /**
     * The winner of the rally before [story], from who serves it: the rally's winner serves next.
     * Null when automatic points are off or its first shot is not clearly a serve.
     */
    fun serveWinner(story: com.courtcommander.court.RallyStory): Team? {
        if (!autoPoints || state.winner != null) return null
        // The ends after that point: a game's last point changes ends before the next serve.
        return com.courtcommander.court.Serve.winnerBefore(story, { t ->
            match.point(t)
            val after = com.courtcommander.court.Serve.After(com.courtcommander.court.RallyWinner.nearTeam(match.state, startNear), match.state.serveFromRight)
            match.undo()
            after
        })
    }

    /**
     * Who won the rally before a serve from the near half ([near]) or the far one: the winner serves,
     * from the end they are at once that point is on the score (a game's last point changes ends).
     * Null when automatic points are off, or neither team fits.
     */
    fun serverWon(near: Boolean): Team? {
        if (!autoPoints || state.winner != null) return null
        return Team.entries.singleOrNull { t ->
            match.point(t)
            val nearNow = com.courtcommander.court.RallyWinner.nearTeam(match.state, startNear)
            match.undo()
            (if (near) nearNow else nearNow.other) == t
        }
    }

    /** Every point played so far in the match, to tell whether a rally has been scored. */
    fun pointsPlayed(): Int = state.finished.sumOf { it.a + it.b } + state.current.a + state.current.b

    /** A point to [t]; [how] says where it came from (a tap, a line call, a serve, live tracking), for the log. */
    fun point(t: Team, how: String = "tap") {
        match.point(t)
        state = match.state
        SessionLog.event("point", "team" to t, "how" to how, "score" to "${state.current.a}-${state.current.b}", "game" to state.finished.size + 1)
    }

    fun undo() {
        match.undo()
        state = match.state
    }

    fun newMatch(firstServer: Team = Team.A) {
        match = Match(firstServer)
        state = match.state
        lastCall = null
    }

    /** What the second-phone page polls. */
    fun json(): String {
        val s = state
        return JSONObject()
            .put("a", JSONObject().put("name", nameA).put("points", s.current.a).put("games", s.gamesWon(Team.A)))
            .put("b", JSONObject().put("name", nameB).put("points", s.current.b).put("games", s.gamesWon(Team.B)))
            .put("server", s.server.name)
            .put("serveFromRight", s.serveFromRight)
            .put("games", JSONArray(s.finished.map { it.toString() }))
            .put("winner", s.winner?.let(::name) ?: JSONObject.NULL)
            .put("note", s.note?.replace(" A", " " + nameA)?.replace(" B", " " + nameB) ?: JSONObject.NULL)
            .put(
                "call",
                lastCall?.let {
                    JSONObject().put("rally", it.rally).put("label", it.label).put("marginCm", it.marginCm).put("sigmaCm", it.sigmaCm)
                        .put("speedKmh", it.speedKmh ?: JSONObject.NULL).put("speedText", it.speedText() ?: JSONObject.NULL)
                        .put("speedLabel", it.speedLabel.key)
                        .put("landingHidden", it.landingHidden)
                        // The rest lets a Display-tab phone replay the call in 3D, not just print it.
                        .put("verdict", it.verdict)
                        .put("landingX", it.landingX ?: JSONObject.NULL).put("landingY", it.landingY ?: JSONObject.NULL)
                        .put("singles", it.singles)
                        .put("phone", it.phoneAt?.let { p -> JSONArray(listOf(p.x, p.y, p.z)) } ?: JSONObject.NULL)
                        .put(
                            "flight",
                            it.flightPath?.let { path ->
                                // Millimetres are finer than any line call needs and keep each poll small.
                                JSONArray(Replay3D.encode(path).map { v -> Math.round(v * 1000) / 1000.0 })
                            } ?: JSONObject.NULL,
                        )
                } ?: JSONObject.NULL,
            )
            .toString()
    }
}
