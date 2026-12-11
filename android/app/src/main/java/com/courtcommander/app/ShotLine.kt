package com.courtcommander.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.courtcommander.court.LiveShots
import com.courtcommander.court.Team
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * One shot as the screens list it, live: who hit it, its name, and a rough speed and angle from the
 * preview (marked with ~, since the preview is 30 pictures a second, not 240). [frame] tells shots apart.
 * [n] is the shot's number in its rally, the same count the rally badge shows.
 */
internal data class ShotLine(val frame: Int, val hitter: String?, val teamA: Boolean?, val kind: String?, val kmh: Int?, val deg: Int?, val noSpeed: String? = null, val n: Int? = null) {
    val text: String
        get() = listOfNotNull(
            n?.let { "Shot $it" },
            hitter ?: "?",
            kind ?: "SHOT",
            kmh?.let { "~$it km/h" },
            deg?.let { "$it°" },
            // Said, not hidden: a missing speed with its reason is something that can be fixed on court.
            noSpeed?.takeIf { kmh == null }?.let { "no speed: $it" },
        ).joinToString(" · ")

    companion object {
        fun of(s: LiveShots.Shot) = ShotLine(
            s.startFrame, s.hitter, s.team?.let { it == Team.A }, s.kind?.label,
            s.speedKmh?.roundToInt(), s.launchDeg?.roundToInt(), s.noSpeed,
        )

        fun encode(l: ShotLine): String = JSONObject().put(
            "shot",
            JSONObject().put("f", l.frame).apply {
                l.hitter?.let { put("id", it) }
                l.teamA?.let { put("a", it) }
                l.kind?.let { put("kind", it) }
                l.kmh?.let { put("kmh", it) }
                l.deg?.let { put("deg", it) }
                l.noSpeed?.let { put("why", it) }
                l.n?.let { put("n", it) }
            },
        ).toString()

        /** The shot in one line of stream data, or null when the line is about something else (the players). */
        fun decode(text: String): ShotLine? {
            val o = JSONObject(text).optJSONObject("shot") ?: return null
            fun int(k: String) = if (o.has(k)) o.getInt(k) else null
            return ShotLine(
                o.getInt("f"), o.optString("id").ifEmpty { null }, if (o.has("a")) o.getBoolean("a") else null,
                o.optString("kind").ifEmpty { null }, int("kmh"), int("deg"), o.optString("why").ifEmpty { null }, int("n"),
            )
        }

        /** Keeps the newest few, newest last. */
        fun keep(list: List<ShotLine>, add: ShotLine, max: Int = 4) = (list + add).takeLast(max)

        /**
         * How long shot lines stay up with no new shot. A speed left showing after its rally reads as
         * the speed of whatever is played next, which looks like the screen is stuck.
         */
        const val SHOWN_MS = 8_000L
    }
}

private val TEAM_A_SHOT = Color(0xFF38E1FF)
private val TEAM_B_SHOT = Color(0xFFFFB238)

/** The latest shots, newest at the bottom, in the hitter's team colour. */
@Composable
internal fun ShotLines(lines: List<ShotLine>, modifier: Modifier = Modifier) {
    if (lines.isEmpty()) return
    Column(
        modifier.background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        lines.forEachIndexed { i, l ->
            val tint = when (l.teamA) {
                true -> TEAM_A_SHOT
                false -> TEAM_B_SHOT
                null -> Color.White
            }
            // The newest shot reads first at a glance; older ones fade back.
            Text(
                l.text, color = tint.copy(alpha = if (i == lines.lastIndex) 1f else 0.65f),
                fontSize = if (i == lines.lastIndex) 18.sp else 14.sp, fontWeight = FontWeight.Bold,
            )
        }
    }
}

/** The rally count as both screens show it: this rally's shots so far, and the session's longest and average. */
internal data class RallyLine(val number: Int, val shots: Int, val inPlay: Boolean, val longest: Int, val average: Double?) {
    companion object {
        fun of(s: com.courtcommander.court.RallyCounter.State) = RallyLine(s.number, s.shots, s.inPlay, s.longest, s.average)

        fun encode(r: RallyLine): String = JSONObject().put(
            "rally",
            JSONObject().put("n", r.number).put("shots", r.shots).put("play", r.inPlay).put("longest", r.longest).apply {
                r.average?.let { put("avg", Math.round(it * 10) / 10.0) }
            },
        ).toString()

        /** The rally count in one line of stream data, or null when the line is about something else. */
        fun decode(text: String): RallyLine? {
            val o = JSONObject(text).optJSONObject("rally") ?: return null
            return RallyLine(o.getInt("n"), o.getInt("shots"), o.optBoolean("play"), o.optInt("longest"), if (o.has("avg")) o.getDouble("avg") else null)
        }
    }
}

/** "Rally 12 · 7 shots" while it is played, then its final count, with the session's longest and average below. */
@Composable
internal fun RallyBadge(r: RallyLine?, modifier: Modifier = Modifier) {
    if (r == null || r.number == 0) return
    Column(modifier.background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 6.dp)) {
        Text(
            "Rally ${r.number} · ${r.shots} ${if (r.shots == 1) "shot" else "shots"}" + if (r.inPlay) "" else " ✓",
            color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold,
        )
        val extra = listOfNotNull(
            "Longest ${r.longest}".takeIf { r.longest > 0 },
            r.average?.let { "Average ${"%.1f".format(it)}" },
        ).joinToString(" · ")
        if (extra.isNotEmpty()) Text(extra, color = Color.White.copy(alpha = 0.7f), fontSize = 13.sp)
    }
}

/** Whether the scoring phone has a court to call against, as one line of stream data. */
internal object CourtStatus {
    fun encode(ready: Boolean): String = JSONObject().put("court", JSONObject().put("ready", ready)).toString()

    /** True or false when the line is about the court, else null. */
    fun decode(text: String): Boolean? = JSONObject(text).optJSONObject("court")?.optBoolean("ready")
}
