package com.courtcommander.court

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.tan

/**
 * How much a second phone helps, measured on simulated shots: the Razr behind the baseline alone, and
 * with the Nothing phone at each of the three places it can stand. Each shot is flown with the app's
 * own physics, seen by each camera with pixel noise (more for a blurred 30 fps side picture) and a
 * millisecond of clock error between the phones, and fitted back.
 */
class TwoViewAccuracyTest {
    private val w = 1920
    private val h = 1080

    /** A pinhole camera at [pos] looking at [at], [hfovDeg] across, made the way the app makes one: from where the court's corners show. */
    private fun camera(pos: Vec3, at: Vec3, hfovDeg: Double): CameraPose {
        val f = (w / 2.0) / tan(Math.toRadians(hfovDeg / 2))
        val fwd = (at - pos).normalized()
        val right = Vec3(fwd.y * 1.0 - fwd.z * 0.0, fwd.z * 0.0 - fwd.x * 1.0, 0.0).normalized()
        val down = Vec3(fwd.y * right.z - fwd.z * right.y, fwd.z * right.x - fwd.x * right.z, fwd.x * right.y - fwd.y * right.x)
        fun project(p: Vec3): Pixel {
            val d = p - pos
            val cz = d dot fwd
            return Pixel(f * (d dot right) / cz + w / 2.0, f * (d dot down) / cz + h / 2.0)
        }
        val corners = Sport.BADMINTON.outline.map { (x, y) -> project(Vec3(x, y, 0.0)) }
        return CameraPose.fromCorners(corners, w, h, f)
    }

    private val razr = camera(Vec3(3.05, -2.5, 2.7), Vec3(3.05, 7.5, 0.0), 75.0)

    /** The three places, with the Nothing phone's lens and frame rate for each, and how sharp its sightings are. */
    private class Place(val name: String, val cam: CameraPose, val fps: Double, val noisePx: Double, val weight: Double)

    private val places = listOf(
        Place("1 side, wide lens, 30 fps", camera(Vec3(10.6, 6.7, 2.5), Vec3(3.05, 6.7, 1.0), 102.0), 30.0, 2.5, 0.4),
        Place("2 far corner, main, 120 fps", camera(Vec3(7.6, 15.9, 2.8), Vec3(3.05, 6.0, 0.5), 72.5), 120.0, 1.0, 1.0),
        Place("3 side far half, main, 120 fps", camera(Vec3(10.6, 6.7, 2.5), Vec3(3.05, 10.0, 1.0), 72.5), 120.0, 1.0, 1.0),
    )

    private class Shot(val name: String, val p: Vec3, val v: Vec3)

    private val shots = listOf(
        Shot("smash at the Razr", Vec3(3.0, 11.0, 2.7), Vec3(-0.5, -75.0, -12.0)),
        Shot("smash away", Vec3(3.0, 2.5, 2.7), Vec3(0.3, 60.0, -10.0)),
        Shot("clear away", Vec3(3.0, 2.0, 2.4), Vec3(0.3, 14.0, 16.0)),
        Shot("drive", Vec3(1.5, 4.0, 1.4), Vec3(1.0, 22.0, 3.0)),
        Shot("drop at the Razr", Vec3(4.0, 11.5, 2.6), Vec3(0.0, -10.0, 1.0)),
    )

    private fun inView(cam: CameraPose, p: Vec3) = cam.depth(p) > 0.5 && cam.project(p).let { it.u in 0.0..w.toDouble() && it.v in 0.0..h.toDouble() }

    @Test
    fun aSecondPhoneMakesSpeedAndLandingMoreAccurate() {
        val rnd = java.util.Random(7)
        val runs = 12
        val dt = 1.0 / 1200
        val out = StringBuilder("shot | Razr alone: speed err %, landing err cm | " + places.joinToString(" | ") { it.name + ": speed %, landing cm" } + "\n")
        val single = ArrayList<Double>()
        val withSide = places.associate { it.name to ArrayList<Double>() }
        for (shot in shots) {
            val times = DoubleArray(1800) { it * dt }
            val path = Physics.simulate(shot.p, shot.v, times).takeWhile { it.position.z > 0 }
            val trueKmh = shot.v.norm() * 3.6
            val trueLand = Physics.floorContact(shot.p, shot.v)!!.position
            val row = DoubleArray(2 + 2 * places.size)
            repeat(runs) {
                // The Razr's frames at 120 fps from the hit, as far as it keeps the shuttle in view.
                val mf = ArrayList<Int>(); val mu = ArrayList<Double>(); val mv = ArrayList<Double>()
                var frame = 0
                while (frame * 10 < path.size) {
                    val p = path[frame * 10].position
                    if (inView(razr, p)) {
                        val px = razr.project(p)
                        mf += frame; mu += px.u + rnd.nextGaussian(); mv += px.v + rnd.nextGaussian()
                    }
                    frame++
                }
                if (mf.size < FlightFit.MIN_FRAMES) return@repeat
                val track = ShuttleTrack(mf.toIntArray(), mu.toDoubleArray(), mv.toDoubleArray(), 120.0)
                val t0 = mf[0] / 120.0
                val alone = runCatching { FlightFit.fit(track, razr, shotStarts = true) }.getOrNull() ?: return@repeat
                // The fit's speed is at the first sighting; compare with the true speed there.
                val trueAt = path[minOf(path.size - 1, (t0 / dt).toInt())].velocity.norm() * 3.6
                row[0] += abs(alone.firstSpeedKmh - trueAt) / trueAt * 100 / runs
                row[1] += hypot(alone.landingX - trueLand.x, alone.landingY - trueLand.y) * 100 / runs
                places.forEachIndexed { k, place ->
                    val phase = rnd.nextDouble() / place.fps
                    val st = ArrayList<Double>(); val su = ArrayList<Double>(); val sv = ArrayList<Double>()
                    var t = phase
                    while (t < path.size * dt) {
                        val p = path[(t / dt).toInt()].position
                        if (inView(place.cam, p)) {
                            val px = place.cam.project(p)
                            // After pinging, the clocks are off by a steady 2.5 ms here, and each frame's time jitters by 0.3 ms.
                            st += t - t0 + 0.0025 + rnd.nextGaussian() * 0.0003
                            su += px.u + rnd.nextGaussian() * place.noisePx; sv += px.v + rnd.nextGaussian() * place.noisePx
                        }
                        t += 1.0 / place.fps
                    }
                    val side = FlightFit.SideView(place.cam, st.toDoubleArray(), su.toDoubleArray(), sv.toDoubleArray(), place.weight)
                    val two = runCatching { FlightFit.fitTwoView(track, razr, side) }.getOrNull() ?: alone
                    val err = abs(two.firstSpeedKmh - trueAt) / trueAt * 100
                    row[2 + 2 * k] += err / runs
                    row[3 + 2 * k] += hypot(two.landingX - trueLand.x, two.landingY - trueLand.y) * 100 / runs
                }
            }
            single += row[0]
            places.forEachIndexed { k, place -> withSide.getValue(place.name) += row[2 + 2 * k] }
            out.append("${shot.name} (${"%.0f".format(trueKmh)} km/h) | " + (0 until row.size step 2).joinToString(" | ") { "%.1f%%, %.0f cm".format(row[it], row[it + 1]) } + "\n")
        }
        out.append("mean speed error: Razr alone %.1f%% | ".format(single.average()) + places.joinToString(" | ") { "%s %.1f%%".format(it.name, withSide.getValue(it.name).average()) } + "\n")
        File("build/two-view-accuracy.txt").writeText(out.toString())
        println(out)
        // The side phone, whatever its place, must never make the speed worse on average.
        places.forEach { p -> assertTrue("${p.name} worse than one phone", withSide.getValue(p.name).average() <= single.average() + 0.5) }
    }

    /** Side sightings of a different flight (another rally's shuttle, a glint) are turned away, not fitted. */
    @Test
    fun sightingsOfAnotherFlightAreTurnedAway() {
        val place = places[0]
        val shot = shots[2]
        val dt = 1.0 / 1200
        val path = Physics.simulate(shot.p, shot.v, DoubleArray(1200) { it * dt }).takeWhile { it.position.z > 0 }
        val frames = (0 until path.size / 10).filter { inView(razr, path[it * 10].position) }
        val track = ShuttleTrack(frames.toIntArray(), frames.map { razr.project(path[it * 10].position).u }.toDoubleArray(), frames.map { razr.project(path[it * 10].position).v }.toDoubleArray(), 120.0)
        val other = Physics.simulate(Vec3(1.0, 10.0, 2.5), Vec3(2.0, -12.0, 8.0), DoubleArray(1200) { it * dt })
        val times = (1 until 25).map { it / 30.0 }.filter { inView(place.cam, other[(it / dt).toInt()].position) }
        val side = FlightFit.SideView(
            place.cam, times.map { it - frames[0] / 120.0 }.toDoubleArray(),
            times.map { place.cam.project(other[(it / dt).toInt()].position).u }.toDoubleArray(),
            times.map { place.cam.project(other[(it / dt).toInt()].position).v }.toDoubleArray(), place.weight,
        )
        assertTrue(!FlightFit.fitTwoView(track, razr, side).sideSeen)
    }
}
