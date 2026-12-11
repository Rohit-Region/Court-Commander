package com.courtcommander.court

import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/**
 * A shot's speed and angle from a few low-rate sightings, with the start fixed at the hitter.
 *
 * [FlightFit] finds depth from how a flight bends and slows, which needs many sharp sightings.
 * The live preview gives about six blurred ones in the first fifth of a second. But the hitter is
 * known: their feet are on the floor where the court camera puts them, and their racket hand is
 * on the line of sight through its pixel, so the hit point is fixed in 3D. What is left is the
 * velocity off the racket and when, between two pictures, the hit happened: four numbers, which a
 * handful of sightings settle.
 */
object AnchoredShot {
    /** Sightings a speed needs: a fifth of a second at 30 fps. */
    const val MIN_SIGHTINGS = 5

    // The racket head is about this far past the hand: up from a raised hand, out from a low one.
    private const val RACKET_REACH_M = 0.45

    private const val V_MAX = 160.0

    // The hand is not straight above the feet (arms reach out, the racket is longer still), so the
    // hit point may move this far from where [hitPoint] puts it: sideways and up or down as the camera
    // sees it, never nearer or further, which is the one thing the feet are there to fix.
    private const val SHIFT_ACROSS_M = 0.6
    private const val SHIFT_UP_M = 0.1
    private val X_SCALE = doubleArrayOf(10.0, 10.0, 10.0, 0.01, 0.2, 0.2)
    private const val F_SCALE_PX = 3.0
    private val TARGET_DEPTHS = doubleArrayOf(2.0, 5.0, 8.0, 11.0, 14.0)
    private const val SPEED_MULT = 1.4

    data class Shot(
        val hit: Vec3,
        val velocity: Vec3,
        val rmsPx: Double,
        val landing: Pair<Double, Double>?,
        val apexM: Double,
    ) {
        val speedKmh: Double get() = velocity.norm() * 3.6
        val launchDeg: Double get() = Math.toDegrees(atan2(velocity.z, hypot(velocity.x, velocity.y)))
    }

    /**
     * Where the racket met the shuttle: on the vertical line above [feet] (court metres), at the
     * height whose picture is nearest the racket [wrist], plus the racket's reach. Null when the
     * wrist cannot be on that line from this camera.
     */
    fun hitPoint(cam: CameraPose, feet: Pair<Double, Double>, wrist: Pixel, overhead: Boolean): Vec3? {
        // The picture of a vertical line is a line; walk up it to the point nearest the wrist.
        var bestZ = Double.NaN
        var bestD = Double.MAX_VALUE
        var z = 0.0
        while (z <= 3.5) {
            val p = Vec3(feet.first, feet.second, z)
            if (cam.depth(p) > 0.2) {
                val q = cam.project(p)
                val d = hypot(q.u - wrist.u, q.v - wrist.v)
                if (d < bestD) { bestD = d; bestZ = z }
            }
            z += 0.02
        }
        if (bestZ.isNaN()) return null
        val reach = if (overhead) RACKET_REACH_M else RACKET_REACH_M / 2
        return Vec3(feet.first, feet.second, (bestZ + reach).coerceIn(0.2, 3.8))
    }

    /**
     * Fits the shot leaving [hit] to [track] (pixels, frames at the track's fps). [hitBeforeS] is how
     * long before the first sighting the hit can have been: one picture's gap at most.
     */
    fun fit(track: ShuttleTrack, cam: CameraPose, hit: Vec3, vt: Double = Physics.DEFAULT_VT, hitBeforeS: Double = 1.5 / track.fps): Shot? {
        if (track.size < MIN_SIGHTINGS) return null
        val times = DoubleArray(track.size) { (track.frames[it] - track.frames[0]) / track.fps }
        val k = Physics.dragK(vt)
        val lower = doubleArrayOf(-V_MAX, -V_MAX, -V_MAX, 0.0, -SHIFT_ACROSS_M, -SHIFT_UP_M)
        val upper = doubleArrayOf(V_MAX, V_MAX, V_MAX, hitBeforeS, SHIFT_ACROSS_M, SHIFT_UP_M)
        val look = Vec3(hit.x - cam.position.x, hit.y - cam.position.y, 0.0).normalized()
        val across = Vec3(-look.y, look.x, 0.0)
        fun startOf(x: DoubleArray) = Vec3(hit.x + across.x * x[4], hit.y + across.y * x[4], max(hit.z + x[5], 0.1))
        val pos = DoubleArray(3 * times.size)
        val shifted = DoubleArray(times.size)
        val resid = { x: DoubleArray ->
            for (i in times.indices) shifted[i] = times[i] + x[3]
            val p0 = startOf(x)
            Physics.simulateInto(doubleArrayOf(p0.x, p0.y, p0.z, x[0], x[1], x[2]), shifted, k, substeps = 4, outP = pos, outV = null)
            val r = DoubleArray(2 * times.size)
            for (i in times.indices) {
                val p = Vec3(pos[3 * i], pos[3 * i + 1], max(pos[3 * i + 2], 0.0))
                if (cam.depth(p) <= 0.05) {
                    r[2 * i] = 1e4; r[2 * i + 1] = 1e4
                    continue
                }
                val q = cam.project(p)
                r[2 * i] = q.u - track.u[i]
                r[2 * i + 1] = q.v - track.v[i]
            }
            r
        }
        val tLast = times.last() + hitBeforeS / 2
        var best: LsqResult? = null
        for (depth in TARGET_DEPTHS) {
            val target = pointAtDepth(cam, track.u.last(), track.v.last(), depth) ?: continue
            // Drag slows every shot, so it left the racket faster than its average.
            val v0 = (target - hit) * (SPEED_MULT / max(tLast, 1e-3))
            val x0 = doubleArrayOf(v0.x, v0.y, v0.z, hitBeforeS / 2, 0.0, 0.0).mapIndexed { i, x -> x.coerceIn(lower[i] + 1e-6, upper[i] - 1e-6) }.toDoubleArray()
            val sol = robustLeastSquares(resid, x0, lower, upper, X_SCALE, F_SCALE_PX, 200)
            if (best == null || sol.cost < best.cost) best = sol
        }
        val sol = best ?: return null
        val v = Vec3(sol.x[0], sol.x[1], sol.x[2])
        val start = startOf(sol.x)
        val rms = sqrt(sol.f.sumOf { it * it } / sol.f.size)
        val contact = Physics.floorContact(start, v, vt)
        var apex = start.z
        if (contact != null) {
            val steps = 40
            val ts = DoubleArray(steps) { contact.timeS * (it + 1) / steps }
            Physics.simulate(start, v, ts, vt).forEach { apex = max(apex, it.position.z) }
        }
        return Shot(start, v, rms, contact?.let { it.position.x to it.position.y }, apex)
    }

    /**
     * The shot's name, from either half: a shot from the far half is turned round first, since the
     * names only depend on how the shot travels relative to the hitter's own side of the net.
     */
    fun kind(shot: Shot, sport: Sport = Sport.BADMINTON): ShotKind? {
        val landing = shot.landing ?: return null
        val far = shot.hit.y > sport.netY
        val hit = if (far) Vec3(sport.width - shot.hit.x, sport.length - shot.hit.y, shot.hit.z) else shot.hit
        val land = if (far) (sport.width - landing.first) to (sport.length - landing.second) else landing
        return ShotKind.of(hit, land, shot.speedKmh, shot.launchDeg, shot.apexM, sport)
    }

    private fun pointAtDepth(cam: CameraPose, u: Double, v: Double, y: Double): Vec3? {
        val c = cam.position
        val d = cam.ray(u, v)
        if (kotlin.math.abs(d.y) < 1e-9) return null
        val s = (y - c.y) / d.y
        return if (s > 0) c + d * s else null
    }
}
