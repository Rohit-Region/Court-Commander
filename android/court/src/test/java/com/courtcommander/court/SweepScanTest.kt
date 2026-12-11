package com.courtcommander.court

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin

/**
 * A sweep rendered from a known hall: a court on a wooden floor inside textured walls, filmed from
 * a tripod 2 m behind the near baseline with a lens too narrow for the whole court.
 */
class SweepScanTest {
    private val w = 640
    private val h = 360
    private val f = 686.0 // about 50 degrees across: the near corners cannot be in the playing view
    private val eye = Vec3(3.05, -2.0, 1.5)

    /** World to camera, rows right, down, forward, for a view turned [yawDeg] and tipped down [pitchDeg]. */
    private fun view(yawDeg: Double, pitchDeg: Double): Mat3 {
        val y = Math.toRadians(yawDeg)
        val p = Math.toRadians(pitchDeg)
        val forward = Vec3(sin(y) * cos(p), cos(y) * cos(p), -sin(p))
        val right = Vec3(cos(y), -sin(y), 0.0)
        return Mat3.fromRows(right, forward cross right, forward)
    }

    private fun hash(i: Int, j: Int, k: Int): Double {
        var n = i * 374761393 + j * 668265263 + k * 1274126177
        n = (n xor (n ushr 13)) * 1274126177
        return ((n xor (n ushr 16)) and 0xFFFF) / 65535.0
    }

    /** Smooth noise in 0..1 with features [cell] metres across. */
    private fun noise(a: Double, b: Double, cell: Double, seed: Int): Double {
        val x = a / cell
        val y = b / cell
        val i = floor(x).toInt()
        val j = floor(y).toInt()
        val fx = x - i
        val fy = y - j
        val sx = fx * fx * (3 - 2 * fx)
        val sy = fy * fy * (3 - 2 * fy)
        val top = hash(i, j, seed) * (1 - sx) + hash(i + 1, j, seed) * sx
        val bottom = hash(i, j + 1, seed) * (1 - sx) + hash(i + 1, j + 1, seed) * sx
        return top * (1 - sy) + bottom * sy
    }

    private val sport = Sport.BADMINTON

    private fun shade(d: Vec3): Double {
        // Nearest surface: floor, ceiling, or one of four walls.
        val hits = listOfNotNull(
            (-eye.z / d.z).takeIf { d.z < 0 }?.let { it to 0 },
            ((7.0 - eye.z) / d.z).takeIf { d.z > 0 }?.let { it to 1 },
            ((17.0 - eye.y) / d.y).takeIf { d.y > 0 }?.let { it to 2 },
            ((-6.0 - eye.y) / d.y).takeIf { d.y < 0 }?.let { it to 3 },
            ((9.5 - eye.x) / d.x).takeIf { d.x > 0 }?.let { it to 4 },
            ((-3.4 - eye.x) / d.x).takeIf { d.x < 0 }?.let { it to 5 },
        )
        val (t, side) = hits.minByOrNull { it.first } ?: return 0.0
        val p = eye + d * t
        return when (side) {
            0 -> {
                val onLine = sport.lines.any { l -> p.x in l.x0 - 0.02..l.x1 + 0.02 && p.y in l.y0 - 0.02..l.y1 + 0.02 }
                if (onLine) 235.0 else 95.0 + 40 * noise(p.x, p.y * 0.2, 0.15, 1) + 15 * noise(p.x, p.y, 0.6, 2)
            }
            1 -> 150.0 + 40 * noise(p.x, p.y, 0.8, 3)
            2, 3 -> 50.0 + 150 * noise(p.x, p.z, 0.45, side)
            else -> 50.0 + 150 * noise(p.y, p.z, 0.45, side)
        }
    }

    private fun render(r: Mat3): GrayFrame {
        val px = ByteArray(w * h)
        val back = r.transpose()
        for (v in 0 until h) for (u in 0 until w) {
            var s = 0.0
            for (dv in listOf(0.25, 0.75)) for (du in listOf(0.25, 0.75)) {
                s += shade(back * Vec3((u + du - w / 2.0) / f, (v + dv - h / 2.0) / f, 1.0))
            }
            px[v * w + u] = (s / 4).toInt().coerceIn(0, 255).toByte()
        }
        return GrayFrame(w, h, px)
    }

    private fun project(r: Mat3, p: Vec3): Pixel {
        val c = r * (p - eye)
        return Pixel(f * c.x / c.z + w / 2.0, f * c.y / c.z + h / 2.0)
    }

    @Test
    fun aSweepFindsTheWholeCourtAndPlacesItInThePlayingView() {
        // Across the hall looking low, then back up to the playing view.
        val path = (0..40).map { -50.0 + 2.5 * it to 34.0 } + (1..10).map { k -> 50.0 - 5.0 * k to 34.0 - 2.2 * k }
        val views = path.map { (yaw, pitch) -> view(yaw, pitch) }
        val scan = SweepScan(w, h, f)
        for (r in views) scan.add(render(r))
        val truth = views.last() * views.first().transpose()
        val turnErr = SweepScan.angleDeg(scan.turnSoFar, truth)
        println("turn error over the sweep: %.3f degrees".format(turnErr))

        val result = scan.finish(0)
        val expected = sport.outline.map { (x, y) -> project(views.last(), Vec3(x, y, 0.0)) }
        val worst = expected.maxOf { e -> result.corners.minOf { c -> hypot(c.u - e.u, c.v - e.v) } }
        println("corners ${result.corners.map { "(%.1f, %.1f)".format(it.u, it.v) }} vs ${expected.map { "(%.1f, %.1f)".format(it.u, it.v) }}, worst %.2f px".format(worst))
        // The near corners lie far outside this playing view and still land within a few pixels.
        assertTrue(expected.any { it.v > h })
        assertTrue("corner off by $worst px", worst < 5.0)
        // The far corners, in the playing view, settle onto its lines.
        val far = expected.drop(2).maxOf { e -> result.corners.minOf { c -> hypot(c.u - e.u, c.v - e.v) } }
        assertTrue("far corner off by $far px", far < 2.0)
        assertTrue("turn off by $turnErr degrees", turnErr < 0.25)
        val aim = SweepScan.aim(result.corners, w, h, f, 0)
        println(aim.text)
        assertFalse(aim.inView)
    }

    @Test(expected = SweepScan.Lost::class)
    fun aFrameFromSomewhereElseIsNotTakenForATurn() {
        val scan = SweepScan(w, h, f)
        scan.add(render(view(0.0, 20.0)))
        // Half the hall away in one step: no turn between sampled frames is that large.
        scan.add(render(view(120.0, 20.0)))
    }

    @Test
    fun aimSaysWhichWayToTurnWhenTheCourtWouldFit() {
        // A court seen small, but off to the right and low.
        val corners = listOf(Pixel(500.0, 330.0), Pixel(700.0, 330.0), Pixel(640.0, 200.0), Pixel(540.0, 200.0))
        val aim = SweepScan.aim(corners, w, h, f, 0)
        assertFalse(aim.inView)
        assertTrue(aim.fits)
        assertTrue(aim.text, aim.text.contains("right") && aim.text.contains("down"))
    }
}
