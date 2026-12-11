package com.courtcommander.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Line icons drawn here rather than pulled from the Material icon library,
 * which is not on the classpath and would add megabytes for a handful of
 * glyphs. They are tinted by Icon, so the drawing colour does not matter.
 */
object CourtIcons {
    val Play: ImageVector by lazy { icon("Play") { moveTo(8f, 5f); lineTo(19f, 12f); lineTo(8f, 19f); close() } }

    val Score: ImageVector by lazy {
        icon("Score") {
            roundRect(3f, 5f, 21f, 19f, 2f)
            moveTo(12f, 5f); lineTo(12f, 19f)
            moveTo(6.5f, 10f); lineTo(8.5f, 9f); lineTo(8.5f, 15f)
            moveTo(15f, 9f); lineTo(17.5f, 9f); lineTo(17.5f, 15f); lineTo(15f, 15f)
        }
    }

    val Display: ImageVector by lazy {
        icon("Display") {
            roundRect(3f, 4f, 21f, 16f, 2f)
            moveTo(12f, 16f); lineTo(12f, 20f)
            moveTo(8f, 20f); lineTo(16f, 20f)
        }
    }

    val History: ImageVector by lazy {
        icon("History") {
            circle(12f, 12f, 9f)
            moveTo(12f, 7f); lineTo(12f, 12f); lineTo(15.5f, 14f)
        }
    }

    val PhoneCheck: ImageVector by lazy {
        icon("PhoneCheck") {
            roundRect(6.5f, 2.5f, 17.5f, 21.5f, 2.5f)
            moveTo(9.5f, 12f); lineTo(11.3f, 14f); lineTo(14.8f, 10f)
        }
    }

    val Analyse: ImageVector by lazy {
        icon("Analyse") {
            // A film frame under a magnifier: looking into a video already filmed.
            roundRect(3f, 5f, 15f, 15f, 1.5f)
            moveTo(6f, 5f); lineTo(6f, 15f)
            moveTo(12f, 5f); lineTo(12f, 15f)
            circle(16f, 15f, 4f)
            moveTo(19f, 18f); lineTo(21.5f, 20.5f)
        }
    }

    val Record: ImageVector by lazy {
        icon("Record") {
            circle(12f, 12f, 9f)
            circle(12f, 12f, 3.5f)
        }
    }

    val Settings: ImageVector by lazy {
        icon("Settings") {
            moveTo(4f, 7f); lineTo(20f, 7f)
            moveTo(4f, 17f); lineTo(20f, 17f)
            circle(9f, 7f, 2.5f)
            circle(15f, 17f, 2.5f)
        }
    }

    val Refresh: ImageVector by lazy {
        icon("Refresh") {
            moveTo(20f, 12f)
            arcTo(8f, 8f, 0f, true, true, 17.6f, 6.3f)
            moveTo(20f, 3.5f); lineTo(20f, 8f); lineTo(15.5f, 8f)
        }
    }

    val Delete: ImageVector by lazy {
        icon("Delete") {
            moveTo(4f, 7f); lineTo(20f, 7f)
            moveTo(9f, 7f); lineTo(9f, 4f); lineTo(15f, 4f); lineTo(15f, 7f)
            moveTo(6f, 7f); lineTo(7f, 20f); lineTo(17f, 20f); lineTo(18f, 7f)
        }
    }

    val Share: ImageVector by lazy {
        icon("Share") {
            moveTo(12f, 15f); lineTo(12f, 3f)
            moveTo(7.5f, 7.5f); lineTo(12f, 3f); lineTo(16.5f, 7.5f)
            moveTo(5f, 12f); lineTo(5f, 20f); lineTo(19f, 20f); lineTo(19f, 12f)
        }
    }

    val Download: ImageVector by lazy {
        icon("Download") {
            moveTo(12f, 3f); lineTo(12f, 15f)
            moveTo(7.5f, 10.5f); lineTo(12f, 15f); lineTo(16.5f, 10.5f)
            moveTo(5f, 20f); lineTo(19f, 20f)
        }
    }

    val ChevronRight: ImageVector by lazy { icon("ChevronRight") { moveTo(9f, 6f); lineTo(15f, 12f); lineTo(9f, 18f) } }
    val ChevronLeft: ImageVector by lazy { icon("ChevronLeft") { moveTo(15f, 6f); lineTo(9f, 12f); lineTo(15f, 18f) } }

    val Close: ImageVector by lazy { icon("Close") { moveTo(6f, 6f); lineTo(18f, 18f); moveTo(18f, 6f); lineTo(6f, 18f) } }
    /** A court inside a turning arrow: turns the drawn court a quarter turn on screen. */
    val TurnCourt: ImageVector by lazy {
        icon("TurnCourt") {
            moveTo(10f, 9f); lineTo(14f, 9f); lineTo(14f, 15f); lineTo(10f, 15f); close()
            moveTo(19f, 12f); arcTo(7f, 7f, 0f, true, true, 12f, 5f)
            moveTo(12f, 5f); lineTo(14.5f, 2.5f)
            moveTo(12f, 5f); lineTo(14.5f, 7.5f)
        }
    }
    val ChevronDown: ImageVector by lazy { icon("ChevronDown") { moveTo(6f, 9f); lineTo(12f, 15f); lineTo(18f, 9f) } }

    private fun icon(name: String, draw: PathBuilder.() -> Unit) =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = draw,
        ).build()

    private fun PathBuilder.circle(cx: Float, cy: Float, r: Float) {
        moveTo(cx - r, cy)
        arcToRelative(r, r, 0f, true, true, 2 * r, 0f)
        arcToRelative(r, r, 0f, true, true, -2 * r, 0f)
        close()
    }

    private fun PathBuilder.roundRect(l: Float, t: Float, r: Float, b: Float, rad: Float) {
        moveTo(l + rad, t)
        lineTo(r - rad, t); arcTo(rad, rad, 0f, false, true, r, t + rad)
        lineTo(r, b - rad); arcTo(rad, rad, 0f, false, true, r - rad, b)
        lineTo(l + rad, b); arcTo(rad, rad, 0f, false, true, l, b - rad)
        lineTo(l, t + rad); arcTo(rad, rad, 0f, false, true, l + rad, t)
        close()
    }
}
