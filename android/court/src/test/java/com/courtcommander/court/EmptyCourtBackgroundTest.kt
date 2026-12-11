package com.courtcommander.court

import com.courtcommander.court.DetectFixtures.double
import com.courtcommander.court.DetectFixtures.ints
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

/**
 * A call made against a background of the empty court taken at another time
 * (the court snapshot), instead of one built from the clip itself, must land
 * within 2 mm of the clip's own, with the same verdict and speeds within 1%.
 * The stand-in for the snapshot is another rendered clip's background of the
 * same court, as is and with the exposure changed, which the row gain has to
 * take up.
 */
class EmptyCourtBackgroundTest {
    private val c = DetectFixtures.case("smash_on_sideline")

    private fun analyseWith(background: GrayFrame): ClipAnalysis {
        @Suppress("UNCHECKED_CAST")
        val cal = DetectFixtures.root["calibration"] as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        fun pixels(k: String) = (cal[k] as List<List<Number>>).map { Pixel(it[0].toDouble(), it[1].toDouble()) }
        val size = cal.ints("size")
        val cam = CameraPose.fromCorners(pixels("corners"), size[0], size[1], postTops = pixels("net_post_tops"))
        // One sample is its own median: the background comes out as given.
        return analyse(
            listOf(background),
            DetectFixtures.frames(c),
            c.double("fps"),
            cam,
            Mode.valueOf(DetectFixtures.root["mode"] as String),
            exposureS = DetectFixtures.root.double("exposure"),
            threads = 4,
        )
    }

    private fun scaled(bg: GrayFrame, gain: Double) =
        GrayFrame(bg.width, bg.height, ByteArray(bg.pixels.size) { ((bg.pixels[it].toInt() and 0xFF) * gain).toInt().coerceIn(0, 255).toByte() })

    @Test
    fun snapshotBackgroundGivesTheSameCall() {
        val own = analyseWith(DetectFixtures.background(c))
        val other = DetectFixtures.background(DetectFixtures.case("drop_mid_court"))
        for ((label, bg) in listOf("other clip" to other, "other clip, 15% darker" to scaled(other, 0.85), "other clip, 10% brighter" to scaled(other, 1.1))) {
            val got = analyseWith(bg)
            val moved = hypot(got.flight.landingX - own.flight.landingX, got.flight.landingY - own.flight.landingY)
            println(
                "empty court from $label: landing moved ${"%.2f".format(moved * 1000)} mm, margin ${"%.1f".format(got.call.marginM * 100)} cm " +
                    "against ${"%.1f".format(own.call.marginM * 100)}, first speed ${"%.1f".format(got.firstSpeedKmh)} against ${"%.1f".format(own.firstSpeedKmh)} km/h, " +
                    "${got.framesTracked} frames tracked against ${own.framesTracked}",
            )
            assertEquals(label, own.call.verdict, got.call.verdict)
            assertEquals(label, 0.0, moved, 0.002)
            assertEquals(label, own.trusted, got.trusted)
            assertEquals(label, 0.0, abs(got.firstSpeedKmh!! / own.firstSpeedKmh!! - 1), 0.01)
            assertEquals(label, 0.0, abs(got.landingSpeedKmh!! / own.landingSpeedKmh!! - 1), 0.01)
        }
    }
}
