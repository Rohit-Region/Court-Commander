package com.courtcommander.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.courtcommander.court.Body
import org.json.JSONArray
import org.json.JSONObject

/**
 * One player as both screens draw them: the body points that matter for play, in fractions of
 * the upright picture so the scoring phone and the display draw them in the same place.
 * [racket] is an index into [JOINTS] (a wrist) once the racket hand is known.
 */
internal data class ShownPlayer(val label: String, val teamA: Boolean, val points: List<Offset?>, val racket: Int?, val overhead: Boolean) {
    companion object {
        /** Nose, shoulders, elbows, wrists, hips, knees, ankles: enough for the skeleton and the racket arm. */
        val JOINTS = listOf(0, 11, 12, 13, 14, 15, 16, 23, 24, 25, 26, 27, 28)
        private val BONES = listOf(
            11 to 12, 11 to 13, 13 to 15, 12 to 14, 14 to 16, 11 to 23, 12 to 24, 23 to 24, 23 to 25, 25 to 27, 24 to 26, 26 to 28,
        ).map { (a, b) -> JOINTS.indexOf(a) to JOINTS.indexOf(b) }

        /** The racket arm, shoulder to elbow to wrist, for whichever wrist [racket] is. */
        fun armOf(racket: Int): List<Int> = when (JOINTS[racket]) {
            Body.LEFT_WRIST -> listOf(11, 13, 15)
            else -> listOf(12, 14, 16)
        }.map { JOINTS.indexOf(it) }

        fun bones() = BONES

        fun from(label: String, teamA: Boolean, body: Body, width: Int, height: Int, racketWrist: Int?, overhead: Boolean) = ShownPlayer(
            label,
            teamA,
            JOINTS.map { i -> body.points[i]?.let { Offset((it.u / width).toFloat(), (it.v / height).toFloat()) } },
            racketWrist?.let { JOINTS.indexOf(it) }?.takeIf { it >= 0 },
            overhead,
        )
    }
}

/** The players in a picture, sent beside the live video as one line of JSON. */
internal object PlayersWire {
    fun encode(players: List<ShownPlayer>): String = JSONObject().put(
        "players",
        JSONArray(players.map { p ->
            JSONObject().put("id", p.label).put("a", p.teamA).put("over", p.overhead).apply { p.racket?.let { put("racket", it) } }.put(
                "pts",
                JSONArray(p.points.map { o -> o?.let { JSONArray().put(round(it.x)).put(round(it.y)) } ?: JSONObject.NULL }),
            )
        }),
    ).toString()

    fun decode(text: String): List<ShownPlayer> {
        val arr = JSONObject(text).optJSONArray("players") ?: return emptyList()
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val pts = o.getJSONArray("pts")
            ShownPlayer(
                o.getString("id"),
                o.optBoolean("a"),
                (0 until pts.length()).map { k -> pts.optJSONArray(k)?.let { Offset(it.getDouble(0).toFloat(), it.getDouble(1).toFloat()) } },
                if (o.has("racket")) o.getInt("racket") else null,
                o.optBoolean("over"),
            )
        }
    }

    // Four decimals is a tenth of a pixel on a 1920 picture; the JSON stays a few hundred bytes.
    private fun round(v: Float) = Math.round(v * 10_000.0) / 10_000.0
}

private val TEAM_A = Color(0xFF38E1FF)
private val TEAM_B = Color(0xFFFFB238)
private val RACKET = Color(0xFFFF3D7F)

/** Skeletons, racket arms and P1 to P4 tags over a picture that fills this box. */
@Composable
internal fun PlayersOverlay(players: List<ShownPlayer>, modifier: Modifier = Modifier.fillMaxSize(), skeletons: Boolean = true) {
    val text = rememberTextMeasurer()
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        for (p in players) {
            val tint = if (p.teamA) TEAM_A else TEAM_B
            fun at(i: Int) = p.points.getOrNull(i)?.let { Offset(it.x * w, it.y * h) }
            if (skeletons) for ((a, b) in ShownPlayer.bones()) {
                val pa = at(a) ?: continue
                val pb = at(b) ?: continue
                drawLine(tint.copy(alpha = 0.85f), pa, pb, 2.dp.toPx(), cap = StrokeCap.Round)
            }
            if (skeletons) p.racket?.let { r ->
                val arm = ShownPlayer.armOf(r).mapNotNull { at(it) }
                arm.zipWithNext().forEach { (a, b) -> drawLine(RACKET, a, b, 4.dp.toPx(), cap = StrokeCap.Round) }
                at(r)?.let { drawCircle(RACKET, 6.dp.toPx(), it) }
            }
            // The tag sits above the head, or above the shoulders when the head was not found.
            val top = listOfNotNull(at(0), at(1), at(2)).minByOrNull { it.y } ?: continue
            val label = p.label + if (p.overhead) " ▲" else ""
            val laid = text.measure(label, TextStyle(color = Color.Black, fontSize = 14.sp, fontWeight = FontWeight.Bold))
            val pad = 4.dp.toPx()
            val boxW = laid.size.width + 2 * pad
            val boxH = laid.size.height + pad
            val x = (top.x - boxW / 2).coerceIn(0f, (w - boxW).coerceAtLeast(0f))
            val y = (top.y - boxH - 6.dp.toPx()).coerceAtLeast(0f)
            drawRoundRect(tint, Offset(x, y), androidx.compose.ui.geometry.Size(boxW, boxH), androidx.compose.ui.geometry.CornerRadius(4.dp.toPx()))
            drawText(laid, topLeft = Offset(x + pad, y + pad / 2))
        }
    }
}

/**
 * Steadies the players between looks. The pose model's points wobble by a few pixels from one look
 * to the next even on a player standing still, and a player is now and then not found for a look;
 * drawn raw, the skeletons shiver and blink. Each point is eased towards its new place, unless it
 * jumped further than a real move could be blurred into (then it goes straight there), and a player
 * not found is kept on screen, as last seen, for [holdMs].
 *
 * A look is already [apply]'s `leadMs` old when it is drawn and stays up until the next one, so a
 * moving player is drawn ahead by their own movement over that time, capped at [MAX_LEAD]: on the
 * 7 Dec replay tags trailed walking players by about 75 px without it.
 */
internal class PlayerSmoother(private val holdMs: Long = 600) {
    private val last = HashMap<String, Pair<ShownPlayer, Long>>()
    // Each player's raw points at their last look, for how fast they are moving.
    private val raw = HashMap<String, Pair<ShownPlayer, Long>>()

    fun apply(fresh: List<ShownPlayer>, nowMs: Long, leadMs: Long = 0): List<ShownPlayer> {
        val out = ArrayList<ShownPlayer>()
        for (p in fresh) {
            val prev = last[p.label]?.first
            val eased = if (prev == null) p else blend(prev, p)
            last[p.label] = eased to nowMs
            out += lead(eased, raw[p.label], p, nowMs, leadMs)
            raw[p.label] = p to nowMs
        }
        val freshAt = out.mapNotNull { anchor(it) }
        for ((label, seen) in last) {
            if (out.any { it.label == label } || nowMs - seen.second > holdMs) continue
            // A held player where someone is now standing is that same person under a new name: kept,
            // one person wore two tags (7 Dec replay: P4 and P1 over one player) until the hold ran out.
            val at = anchor(seen.first)
            if (at != null && freshAt.any { (it - at).getDistance() < SAME_PLACE }) continue
            out += seen.first
        }
        last.entries.removeAll { nowMs - it.value.second > holdMs }
        raw.entries.removeAll { nowMs - it.value.second > holdMs }
        return out
    }

    /** [eased] moved on by the player's movement since their last look, over [leadMs]. */
    private fun lead(eased: ShownPlayer, before: Pair<ShownPlayer, Long>?, now: ShownPlayer, nowMs: Long, leadMs: Long): ShownPlayer {
        if (before == null || leadMs <= 0) return eased
        val dt = nowMs - before.second
        if (dt <= 0 || dt > MAX_LEAD_GAP_MS) return eased
        // The whole body moves together: one shift from the points seen both times keeps the tag on the body.
        val moves = now.points.indices.mapNotNull { i -> val a = before.first.points.getOrNull(i); val b = now.points[i]; if (a != null && b != null) b - a else null }
        if (moves.isEmpty()) return eased
        val mean = Offset(moves.map { it.x }.average().toFloat(), moves.map { it.y }.average().toFloat())
        if (mean.getDistance() > JUMP) return eased
        var shift = mean * (leadMs.toFloat() / dt)
        if (shift.getDistance() > MAX_LEAD) shift = shift * (MAX_LEAD / shift.getDistance())
        return eased.copy(points = eased.points.map { it?.plus(shift) })
    }

    // Where the tag goes: the head, else the higher shoulder.
    private fun anchor(p: ShownPlayer): Offset? = listOfNotNull(p.points.getOrNull(0), p.points.getOrNull(1), p.points.getOrNull(2)).minByOrNull { it.y }

    private fun blend(old: ShownPlayer, new: ShownPlayer): ShownPlayer = new.copy(
        points = new.points.indices.map { i ->
            val a = old.points.getOrNull(i)
            val b = new.points[i]
            when {
                b == null -> a
                a == null -> b
                (b - a).getDistance() > JUMP -> b
                else -> a + (b - a) * EASE
            }
        },
    )

    private companion object {
        // Share of the new place taken each look: steady without lagging behind a lunge.
        const val EASE = 0.7f
        // Further than this, as a share of the picture, in one look is a real move, not wobble.
        const val JUMP = 0.08f
        // Closer than this, as a share of the picture, two tags would sit on one person.
        const val SAME_PLACE = 0.05f
        // Furthest a tag is led ahead, as a share of the picture: about a stride at the far end.
        const val MAX_LEAD = 0.04f
        // Looks further apart than this say nothing about how fast someone is moving now.
        const val MAX_LEAD_GAP_MS = 1_200L
    }
}
