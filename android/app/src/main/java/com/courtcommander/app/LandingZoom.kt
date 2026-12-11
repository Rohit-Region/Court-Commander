package com.courtcommander.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.courtcommander.court.Court
import com.courtcommander.court.Mode
import com.courtcommander.court.rallyBounds

// Outside the court is the mat's darker surround; the cork is shuttle-cork beige so it stands out on both.
private val FLOOR_OUT = Color(0xFF0F2B23)
private val FLOOR_IN = Palette.Mat
private val LINE = Palette.Chalk
private val CORK = Color(0xFFD9C7A0)

/** The boundary line nearest a landing, and how far inside it the landing is (negative = outside). */
data class NearestLine(val name: String, val marginM: Double)

fun nearestLine(x: Double, y: Double, singles: Boolean): NearestLine {
    val b = rallyBounds(if (singles) Mode.SINGLES else Mode.DOUBLES)
    return listOf(
        NearestLine("left sideline", x - b.xMin),
        NearestLine("right sideline", b.xMax - x),
        NearestLine("near baseline", y - b.yMin),
        NearestLine("far baseline", b.yMax - y),
    ).minBy { kotlin.math.abs(it.marginM) }
}

/**
 * A close-up of the floor around the landing, seen from above: outside on the
 * left, the 4 cm line, the court on the right. The ring is two standard
 * deviations, the zone the true landing almost surely falls in. This is the
 * picture that lets players accept a 1 cm call.
 */
@Composable
fun LandingZoom(
    marginM: Double, sigmaM: Double, color: Color, lineName: String, modifier: Modifier = Modifier,
    /** Predicted from the flight, not seen: no cork is drawn where none was seen, only the range it fell in. */
    predicted: Boolean = false,
) {
    // The window grows for landings far from the line so the cork stays in view.
    val windowCm = maxOf(40.0, kotlin.math.abs(marginM * 100) * 2.4 + 20)
    Box(modifier) {
        Canvas(Modifier.fillMaxSize()) {
            val pxPerCm = (size.width / windowCm).toFloat()
            val lineX = size.width / 2 - 2 * pxPerCm // the line is drawn centred in the window
            drawRect(FLOOR_OUT, size = Size(lineX, size.height))
            drawRect(FLOOR_IN, topLeft = Offset(lineX, 0f), size = Size(size.width - lineX, size.height))
            val lineW = (Court.LINE_WIDTH * 100).toFloat() * pxPerCm
            drawRect(LINE, topLeft = Offset(lineX, 0f), size = Size(lineW, size.height))
            val cx = lineX + (marginM * 100).toFloat() * pxPerCm
            val cy = size.height / 2
            val ring = if (predicted) Palette.TooClose else color
            drawCircle(ring.copy(alpha = 0.15f), radius = (2 * sigmaM * 100).toFloat() * pxPerCm, center = Offset(cx, cy))
            drawCircle(
                ring, radius = (2 * sigmaM * 100).toFloat() * pxPerCm, center = Offset(cx, cy),
                style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))),
            )
            if (predicted) drawCircle(ring, radius = 2.dp.toPx(), center = Offset(cx, cy))
            else drawCircle(CORK, radius = maxOf(3.dp.toPx(), pxPerCm), center = Offset(cx, cy))
            // A 10 cm scale bar, so the distances read without numbers.
            val y = size.height - 10.dp.toPx()
            drawLine(LINE, Offset(8.dp.toPx(), y), Offset(8.dp.toPx() + 10 * pxPerCm, y), 2.dp.toPx())
        }
        Text("OUTSIDE", color = Palette.Chalk.copy(alpha = 0.6f), fontSize = 10.sp, modifier = Modifier.align(Alignment.TopStart).padding(6.dp))
        Text("COURT", color = Palette.Chalk.copy(alpha = 0.6f), fontSize = 10.sp, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp))
        Text(lineName, color = Palette.Chalk.copy(alpha = 0.85f), fontSize = 10.sp, modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp))
        if (predicted) {
            Text(
                "PREDICTED: landing not seen, it fell inside the ring", color = Palette.TooClose, fontSize = 11.sp,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 22.dp),
            )
        }
        Text("10 cm", color = Palette.Chalk.copy(alpha = 0.6f), fontSize = 10.sp, modifier = Modifier.align(Alignment.BottomStart).padding(start = 8.dp, bottom = 14.dp))
    }
}
