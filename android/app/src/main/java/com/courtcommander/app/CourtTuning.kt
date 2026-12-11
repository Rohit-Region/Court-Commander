package com.courtcommander.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.courtcommander.court.CourtPoints
import com.courtcommander.court.Sport

/**
 * The court from above, for "Any 4 crossings": circle [active] is put on whichever crossing is tapped,
 * and the next circle becomes the active one. The camera's end is at the bottom.
 */
@Composable
internal fun CrossingPicker(marks: List<Pair<Double, Double>>, active: Int, onActive: (Int) -> Unit, onPick: (Int, Pair<Double, Double>) -> Unit) {
    val sport = Sport.BADMINTON
    val crossings = androidx.compose.runtime.remember { CourtPoints.crossings(sport) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            (0 until 4).forEach { i -> ChoiceChip("Circle ${i + 1}", selected = active == i, onClick = { onActive(i) }) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Canvas(
                Modifier.height(DIAGRAM_HEIGHT).width(DIAGRAM_HEIGHT * (sport.width / sport.length).toFloat()).pointerInput(active) {
                    detectTapGestures { tap ->
                        val k = size.height / sport.length
                        val x = tap.x / k
                        val y = (size.height - tap.y) / k
                        val pick = crossings.minBy { (cx, cy) -> (cx - x) * (cx - x) + (cy - y) * (cy - y) }
                        onPick(active, pick)
                        onActive((active + 1) % 4)
                    }
                },
            ) {
                val k = size.height / sport.length.toFloat()
                fun at(x: Double, y: Double) = Offset(x.toFloat() * k, size.height - y.toFloat() * k)
                drawRect(Palette.Ground)
                for (l in sport.lines) {
                    val a = at(l.x0, l.y1)
                    drawRect(Palette.Chalk, topLeft = a, size = Size(maxOf(1f, ((l.x1 - l.x0) * k).toFloat()), maxOf(1f, ((l.y1 - l.y0) * k).toFloat())))
                }
                drawLine(Palette.Muted, at(-0.2, sport.netY), at(sport.width + 0.2, sport.netY), strokeWidth = 2f)
                crossings.forEach { (x, y) -> drawCircle(Palette.Muted, radius = 4f, center = at(x, y)) }
                val paint = android.graphics.Paint().apply {
                    color = Palette.Ground.toArgb()
                    textSize = 26f
                    textAlign = android.graphics.Paint.Align.CENTER
                    isFakeBoldText = true
                }
                marks.forEachIndexed { i, (x, y) ->
                    val c = at(x, y)
                    drawCircle(if (i == active) Palette.TooClose else Palette.Accent, radius = 15f, center = c)
                    drawContext.canvas.nativeCanvas.drawText("${i + 1}", c.x, c.y + 9f, paint)
                }
            }
            SupportingText(
                "Tap a crossing for circle ${active + 1}. Dots are every place two lines cross; your end of the court is at the bottom. " +
                    "Spread the four out, and keep three of them off any one line.",
                Modifier.weight(1f),
            )
        }
        if (!CourtPoints.usable(marks)) {
            Text("These four crossings cannot fix the court: pick four different ones, no three on one line.", color = Palette.Out, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/**
 * Small steps for lining the drawn court up with the paint: the whole court slid along the floor, and
 * each sideline moved in or out on its own. [outer] is the outline in picture fractions; [onOuter]
 * gets the adjusted one.
 */
@Composable
internal fun CourtFineTune(outer: List<Offset>, bend: Double, w: Int, h: Int, onOuter: (List<Offset>) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Move the court", style = MaterialTheme.typography.labelLarge, color = Palette.Chalk)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("◀" to ScreenWay.LEFT, "▲" to ScreenWay.UP, "▼" to ScreenWay.DOWN, "▶" to ScreenWay.RIGHT).forEach { (arrow, way) ->
                SecondaryButton(arrow, onClick = { onOuter(slideCourt(outer, way, SLIDE_STEP_M, bend, w, h)) })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Gap between the sidelines", color = Palette.Chalk, modifier = Modifier.weight(1f))
            SecondaryButton("Narrower", onClick = { onOuter(widenCourt(outer, -WIDEN_STEP_PX, bend, w, h)) })
            SecondaryButton("Wider", onClick = { onOuter(widenCourt(outer, WIDEN_STEP_PX, bend, w, h)) })
        }
        sidelineNames(outer).forEach { (name, side) ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("$name sideline", color = Palette.Chalk, modifier = Modifier.weight(1f))
                SecondaryButton("In", onClick = { onOuter(nudgeSide(outer, side, -SIDE_STEP_PX, bend, w, h)) })
                SecondaryButton("Out", onClick = { onOuter(nudgeSide(outer, side, SIDE_STEP_PX, bend, w, h)) })
            }
        }
        SupportingText("On the picture: drag inside the court to move it all, pinch with two fingers to widen or narrow the gap between the sidelines, or drag a bar on a side to move just that line. The buttons do the same in small steps. Then Snap to paint.")
    }
}

/** Marks as saved: "x,y;x,y;x,y;x,y" in court metres. */
internal fun marksToString(marks: List<Pair<Double, Double>>): String = marks.joinToString(";") { (x, y) -> "$x,$y" }

/** Marks from [marksToString], or the outer corners when there are none or they do not read. */
internal fun marksFrom(saved: String?): List<Pair<Double, Double>> =
    saved?.split(';')?.mapNotNull { p -> p.split(',').takeIf { it.size == 2 }?.let { (x, y) -> x.toDoubleOrNull()?.let { a -> y.toDoubleOrNull()?.let { b -> a to b } } } }
        ?.takeIf { it.size == 4 } ?: DEFAULT_MARKS

private val DIAGRAM_HEIGHT = 240.dp
private const val SLIDE_STEP_M = 0.05
private const val SIDE_STEP_PX = 3.0
private const val WIDEN_STEP_PX = 6.0
