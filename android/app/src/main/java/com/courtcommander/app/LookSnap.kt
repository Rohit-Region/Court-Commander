package com.courtcommander.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.courtcommander.court.Body
import com.courtcommander.court.CameraPose
import com.courtcommander.court.NamedPlayer
import com.courtcommander.court.Sport
import com.courtcommander.court.Vec3
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Now and then, the picture live player finding looked at, with the court as drawn, everyone the finder
 * saw (white) and those named as players (green), saved beside the session log. "Players not found"
 * on court says nothing of why: a picture shows at once whether the finder saw nobody, or saw people
 * the court as drawn put off the court.
 */
internal object LookSnap {
    private const val KEPT = 60

    fun save(context: Context, bmp: Bitmap, scale: Double, cam: CameraPose?, bodies: List<Body>, named: List<NamedPlayer>) {
        runCatching {
            val dir = context.getExternalFilesDir("logs/looks") ?: return
            val out = bmp.copy(Bitmap.Config.ARGB_8888, true)
            val canvas = Canvas(out)
            val line = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 3f; isAntiAlias = true }
            cam?.let { c ->
                line.color = Color.CYAN
                val s = Sport.BADMINTON
                val corners = s.outline.map { (x, y) -> Vec3(x, y, 0.0) }
                if (corners.all { c.depth(it) > 0.1 }) {
                    val px = corners.map { c.project(it) }
                    for (i in px.indices) {
                        val a = px[i]
                        val b = px[(i + 1) % px.size]
                        canvas.drawLine((a.u / scale).toFloat(), (a.v / scale).toFloat(), (b.u / scale).toFloat(), (b.v / scale).toFloat(), line)
                    }
                }
            }
            fun box(b: Body, colour: Int) {
                val pts = b.points.filterNotNull()
                if (pts.isEmpty()) return
                line.color = colour
                canvas.drawRect(
                    (pts.minOf { it.u } / scale).toFloat(), (pts.minOf { it.v } / scale).toFloat(),
                    (pts.maxOf { it.u } / scale).toFloat(), (pts.maxOf { it.v } / scale).toFloat(), line,
                )
            }
            bodies.forEach { box(it, Color.WHITE) }
            named.forEach { box(it.body, Color.GREEN) }
            val name = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + "-p${named.size}-of${bodies.size}.jpg"
            File(dir, name).outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 70, it) }
            out.recycle()
            dir.listFiles().orEmpty().sortedBy { it.name }.dropLast(KEPT).forEach { it.delete() }
        }
    }
}
