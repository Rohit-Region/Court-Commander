package com.courtcommander.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Where the shuttle is in the picture: its latest path (newest last) while it flies, and where the
 * latest measured shot is going to land. Fractions of the upright picture, like [ShownPlayer].
 */
internal data class ShuttleMark(val trail: List<Offset>, val landing: Offset?) {
    companion object {
        fun encode(m: ShuttleMark): String = JSONObject().put(
            "shuttle",
            JSONObject().put("pts", JSONArray(m.trail.map { JSONArray().put(r(it.x)).put(r(it.y)) })).apply {
                m.landing?.let { put("land", JSONArray().put(r(it.x)).put(r(it.y))) }
            },
        ).toString()

        /** The mark in one line of stream data, or null when the line is about something else. */
        fun decode(text: String): ShuttleMark? {
            val o = JSONObject(text).optJSONObject("shuttle") ?: return null
            val pts = o.optJSONArray("pts") ?: JSONArray()
            fun at(a: JSONArray) = Offset(a.getDouble(0).toFloat(), a.getDouble(1).toFloat())
            return ShuttleMark((0 until pts.length()).map { at(pts.getJSONArray(it)) }, o.optJSONArray("land")?.let(::at))
        }

        private fun r(v: Float) = Math.round(v * 10_000.0) / 10_000.0
    }
}

private val SHUTTLE = Color(0xFFFFF04D)
private val OUTLINE = Color(0xFF101418)
private val LANDING = Color(0xFFFF3D7F)

/**
 * The shuttle as both screens draw it: a fading trail behind, a bright dot with a dark ring (so it
 * shows on a light wall and a dark floor alike) and an arrow showing which way it is going; and a
 * ring on the floor where the latest shot is predicted to land.
 */
@Composable
internal fun ShuttleOverlay(mark: ShuttleMark?, modifier: Modifier = Modifier.fillMaxSize()) {
    if (mark == null) return
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val pts = mark.trail.map { Offset(it.x * w, it.y * h) }
        pts.zipWithNext().forEachIndexed { i, (a, b) ->
            val fade = (i + 1f) / pts.size
            drawLine(SHUTTLE.copy(alpha = 0.15f + 0.7f * fade), a, b, (1.5f + 2.5f * fade).dp.toPx(), cap = StrokeCap.Round)
        }
        pts.lastOrNull()?.let { head ->
            drawCircle(OUTLINE, 9.dp.toPx(), head)
            drawCircle(SHUTTLE, 6.dp.toPx(), head)
            // Which way it is heading, from the last few sightings; nothing when it barely moved.
            val back = pts.getOrNull(pts.size - 4) ?: pts.first()
            val dx = head.x - back.x
            val dy = head.y - back.y
            if (hypot(dx, dy) > 4.dp.toPx()) {
                val a = atan2(dy, dx)
                val tip = Offset(head.x + cos(a) * 22.dp.toPx(), head.y + sin(a) * 22.dp.toPx())
                drawLine(SHUTTLE, head, tip, 2.5.dp.toPx(), cap = StrokeCap.Round)
                for (side in listOf(-1, 1)) {
                    val wing = a + Math.PI.toFloat() + side * 0.5f
                    drawLine(SHUTTLE, tip, Offset(tip.x + cos(wing) * 8.dp.toPx(), tip.y + sin(wing) * 8.dp.toPx()), 2.5.dp.toPx(), cap = StrokeCap.Round)
                }
            }
        }
        mark.landing?.let { l ->
            val c = Offset(l.x * w, l.y * h)
            // Flattened like a spot on the floor seen at an angle.
            drawOval(LANDING, Offset(c.x - 16.dp.toPx(), c.y - 7.dp.toPx()), androidx.compose.ui.geometry.Size(32.dp.toPx(), 14.dp.toPx()), style = Stroke(3.dp.toPx()))
            drawCircle(LANDING, 2.5.dp.toPx(), c)
        }
    }
}
