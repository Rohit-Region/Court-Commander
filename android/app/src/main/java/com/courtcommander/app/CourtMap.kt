package com.courtcommander.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import com.courtcommander.court.Sport
import org.json.JSONArray
import org.json.JSONObject

/** A player on the court map: where their feet are, in court metres (x across, y from the near baseline). */
data class MapDot(val label: String, val teamA: Boolean, val x: Double, val y: Double)

/** A called landing on the court map, in court metres, with its call (IN, OUT, TOO CLOSE). */
data class MapLanding(val x: Double, val y: Double, val label: String) {
    companion object {
        /** Where a shot's fitted flight comes down, uncalled: drawn in the accent, not a call colour. */
        const val SHOT = "SHOT"
    }
}

/** What the court map shows at one moment. */
data class CourtMapState(val players: List<MapDot>, val landings: List<MapLanding>)

/** The court map as the scoring phone sends it to the display, beside the players and shots. */
internal object MapWire {
    const val LANDINGS_KEPT = 6

    fun encode(m: CourtMapState): String = JSONObject().put(
        "map",
        JSONObject()
            .put("p", JSONArray(m.players.map { JSONArray().put(it.label).put(it.teamA).put(cm(it.x)).put(cm(it.y)) }))
            .put("l", JSONArray(m.landings.map { JSONArray().put(cm(it.x)).put(cm(it.y)).put(it.label) })),
    ).toString()

    fun decode(text: String): CourtMapState? {
        val o = JSONObject(text).optJSONObject("map") ?: return null
        val p = o.optJSONArray("p") ?: JSONArray()
        val l = o.optJSONArray("l") ?: JSONArray()
        return CourtMapState(
            (0 until p.length()).map { p.getJSONArray(it).let { a -> MapDot(a.getString(0), a.getBoolean(1), a.getDouble(2), a.getDouble(3)) } },
            (0 until l.length()).map { l.getJSONArray(it).let { a -> MapLanding(a.getDouble(0), a.getDouble(1), a.getString(2)) } },
        )
    }

    // To the centimetre: finer than any foot is placed, and short on the wire.
    private fun cm(v: Double) = Math.round(v * 100) / 100.0
}

/**
 * Where each player is moving, smoothed, with a short fading trail: the pose finder places feet a
 * few times a second and each placing wobbles by a step or so, which on a map reads as jitter.
 */
internal class MapTrails {
    private val now = HashMap<String, MapDot>()
    private val trails = HashMap<String, ArrayDeque<Pair<Double, Double>>>()

    fun update(players: List<MapDot>): List<Pair<MapDot, List<Pair<Double, Double>>>> {
        val seen = players.map { it.label }.toSet()
        now.keys.retainAll(seen)
        trails.keys.retainAll(seen)
        return players.map { p ->
            val last = now[p.label]
            val eased = if (last == null) p else p.copy(x = last.x + (p.x - last.x) * EASE, y = last.y + (p.y - last.y) * EASE)
            now[p.label] = eased
            val trail = trails.getOrPut(p.label) { ArrayDeque() }
            trail.addLast(eased.x to eased.y)
            while (trail.size > TRAIL_POINTS) trail.removeFirst()
            eased to trail.toList()
        }
    }

    private companion object {
        const val EASE = 0.5
        // About three seconds of movement at the four looks a second players get.
        const val TRAIL_POINTS = 12
    }
}

/**
 * The court from above, near baseline at the bottom as the camera sees it: every player as a dot in
 * their team's colour with a short trail of where they just moved, and the latest called landings
 * in their call colour, the newest brightest.
 */
@Composable
fun CourtMap(state: CourtMapState?, modifier: Modifier = Modifier) {
    val trails = remember { MapTrails() }
    val players = remember(state) { trails.update(state?.players.orEmpty()) }
    val landings = state?.landings.orEmpty()
    val text = rememberTextMeasurer()
    val sport = Sport.BADMINTON
    // A margin round the court, so a player behind the baseline or out wide still shows.
    val margin = 1.0
    val wM = sport.width + 2 * margin
    val lM = sport.length + 2 * margin
    Canvas(modifier.aspectRatio((wM / lM).toFloat()).semantics { contentDescription = "Court map: where each player is and where the shuttle landed" }) {
        drawRect(Palette.Ground.copy(alpha = 0.82f))
        val at = topDownCourt(margin)
        landings.forEachIndexed { i, l ->
            val newest = i == landings.lastIndex
            val c = (if (l.label == MapLanding.SHOT) Palette.Accent else callColor(l.label)).copy(alpha = if (newest) 1f else 0.45f)
            drawCircle(c, (if (newest) 6f else 4f) * density, at(l.x, l.y))
            if (newest) drawCircle(c, 10f * density, at(l.x, l.y), style = Stroke(1.5f * density))
        }
        for ((p, trail) in players) {
            val colour = if (p.teamA) MAP_TEAM_A else MAP_TEAM_B
            trail.zipWithNext().forEachIndexed { i, (a, b) ->
                drawLine(colour.copy(alpha = 0.15f + 0.5f * i / trail.size), at(a.first, a.second), at(b.first, b.second), strokeWidth = 2f * density)
            }
            val c = at(p.x, p.y)
            drawCircle(colour, 9f * density, c)
            val laid = text.measure(p.label, TextStyle(color = Palette.Ground, fontSize = 9.sp))
            drawText(laid, topLeft = Offset(c.x - laid.size.width / 2f, c.y - laid.size.height / 2f))
        }
    }
}

/**
 * The badminton court from above, near baseline at the bottom, with [margin] metres round it, filling
 * the width; returns where a court point (metres) lands on the canvas.
 */
internal fun androidx.compose.ui.graphics.drawscope.DrawScope.topDownCourt(margin: Double): (Double, Double) -> Offset {
    val sport = Sport.BADMINTON
    val k = size.width / (sport.width + 2 * margin).toFloat()
    val at = { x: Double, y: Double -> Offset(((x + margin) * k).toFloat(), size.height - ((y + margin) * k).toFloat()) }
    drawRect(Palette.Mat, at(0.0, sport.length), Size((sport.width * k).toFloat(), (sport.length * k).toFloat()))
    for (r in sport.lines) {
        drawRect(Color.White.copy(alpha = 0.85f), at(r.x0, r.y1), Size(((r.x1 - r.x0) * k).toFloat().coerceAtLeast(1f), ((r.y1 - r.y0) * k).toFloat().coerceAtLeast(1f)))
    }
    drawLine(Color.White, at(sport.netPostX.first(), sport.netY), at(sport.netPostX.last(), sport.netY), strokeWidth = 2.5f * density)
    return at
}

// As the players' tags on the picture, so a dot is matched to its player at a glance.
internal val MAP_TEAM_A = Color(0xFF38E1FF)
internal val MAP_TEAM_B = Color(0xFFFFB238)
