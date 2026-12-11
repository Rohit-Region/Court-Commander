package com.courtcommander.court

import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.sqrt

/** Position and velocity of the shuttle at one instant, in court metres and metres per second. */
data class FlightState(val position: Vec3, val velocity: Vec3)

/** Where and when a flight first reaches the floor; timeS is from the flight's start. */
data class FloorContact(val timeS: Double, val position: Vec3, val velocity: Vec3)

/**
 * Shuttle flight model: gravity plus quadratic drag.
 *
 *     dv/dt = -g z_hat - k |v| v,   k = g / vt^2
 *
 * vt is the terminal velocity (about 6.5 to 6.9 m/s for feather shuttles), so
 * k is measurable per shuttle tube with a drop test. Spin and the flip after
 * impact are ignored; they matter little once the shuttle is stable in flight.
 *
 * Mirrors courtcmd/physics.py step for step (same RK4 step counts), so fits
 * agree with the Python to well under a millimetre.
 */
object Physics {
    const val G = 9.81
    val DEFAULT_VT: Double = Sport.BADMINTON.terminalVelocity

    fun dragK(vt: Double = DEFAULT_VT): Double = G / (vt * vt)

    /**
     * Positions and velocities at each requested time (seconds from p0/v0), via RK4.
     *
     * Times must be non-decreasing and start at or after 0. The flight continues
     * below the floor; callers clip at z = 0 themselves.
     */
    fun simulate(p0: Vec3, v0: Vec3, times: DoubleArray, vt: Double = DEFAULT_VT, substeps: Int = 8): List<FlightState> {
        val p = DoubleArray(3 * times.size)
        val v = DoubleArray(3 * times.size)
        simulateInto(doubleArrayOf(p0.x, p0.y, p0.z, v0.x, v0.y, v0.z), times, dragK(vt), substeps, p, v)
        return times.indices.map { i ->
            FlightState(Vec3(p[3 * i], p[3 * i + 1], p[3 * i + 2]), Vec3(v[3 * i], v[3 * i + 1], v[3 * i + 2]))
        }
    }

    /**
     * Runs a flight backwards in time from (p0, v0) to where it was hit: the first point, going back,
     * where it is coming down through [hitZ] (forwards: rising off the racket), or where it leaves the
     * court by [marginM] (hit from beyond the lines). Null when neither happens within [tMax] seconds, or
     * the speed going back passes [maxSpeed] (drag runs backwards as a push, and a path that was never
     * a shuttle's runs away). The state returned is in forward time: the velocity the shuttle left with.
     */
    fun backToHit(
        p0: Vec3, v0: Vec3, vt: Double = DEFAULT_VT, hitZ: Double = 2.2, marginM: Double = 1.5,
        sport: Sport = Sport.BADMINTON, dt: Double = 1.0 / 1200, tMax: Double = 2.5, maxSpeed: Double = 125.0,
    ): FlightState? {
        val k = dragK(vt)
        // Backwards, with w = -v: dp/dtau = w, dw/dtau = (0, 0, -g) + k|w|w.
        var px = p0.x; var py = p0.y; var pz = p0.z
        var wx = -v0.x; var wy = -v0.y; var wz = -v0.z
        fun acc(ax: Double, ay: Double, az: Double): DoubleArray {
            val sp = sqrt(ax * ax + ay * ay + az * az)
            return doubleArrayOf(k * sp * ax, k * sp * ay, -G + k * sp * az)
        }
        var t = 0.0
        while (t < tMax) {
            // RK4 on (p, w).
            val a1 = acc(wx, wy, wz)
            val w2x = wx + a1[0] * dt / 2; val w2y = wy + a1[1] * dt / 2; val w2z = wz + a1[2] * dt / 2
            val a2 = acc(w2x, w2y, w2z)
            val w3x = wx + a2[0] * dt / 2; val w3y = wy + a2[1] * dt / 2; val w3z = wz + a2[2] * dt / 2
            val a3 = acc(w3x, w3y, w3z)
            val w4x = wx + a3[0] * dt; val w4y = wy + a3[1] * dt; val w4z = wz + a3[2] * dt
            val a4 = acc(w4x, w4y, w4z)
            val nx = px + dt / 6 * (wx + 2 * w2x + 2 * w3x + w4x)
            val ny = py + dt / 6 * (wy + 2 * w2y + 2 * w3y + w4y)
            val nz = pz + dt / 6 * (wz + 2 * w2z + 2 * w3z + w4z)
            wx += dt / 6 * (a1[0] + 2 * a2[0] + 2 * a3[0] + a4[0])
            wy += dt / 6 * (a1[1] + 2 * a2[1] + 2 * a3[1] + a4[1])
            wz += dt / 6 * (a1[2] + 2 * a2[2] + 2 * a3[2] + a4[2])
            val descending = wz < 0
            px = nx; py = ny; pz = nz
            t += dt
            if (sqrt(wx * wx + wy * wy + wz * wz) > maxSpeed) return null
            val outside = px < -marginM || px > sport.width + marginM || py < -marginM || py > sport.length + marginM
            if ((descending && pz <= hitZ) || outside) return FlightState(Vec3(px, py, pz), Vec3(-wx, -wy, -wz))
        }
        return null
    }

    /**
     * [backToHit] with the racket height a player would use there: overhead (2.2 m) from the back of
     * the court, low (1 m) near the net, where lifts and net returns are struck from below the tape.
     * Assuming 2.2 m for a lift struck at 1 m left a quarter of its speed off.
     */
    fun backToHitAtRacket(p0: Vec3, v0: Vec3, vt: Double = DEFAULT_VT, sport: Sport = Sport.BADMINTON): FlightState? {
        val high = backToHit(p0, v0, vt, HIGH_HIT_Z, sport = sport) ?: return null
        if (kotlin.math.abs(high.position.y - sport.netY) > NEAR_NET_M) return high
        return backToHit(p0, v0, vt, LOW_HIT_Z, sport = sport) ?: high
    }

    private const val HIGH_HIT_Z = 2.2
    private const val LOW_HIT_Z = 1.0
    // Struck this close to the net, a shot that climbs into the air was hit from low down.
    private const val NEAR_NET_M = 2.5

    /** First point where the trajectory reaches z = 0, or null if it is still airborne after tMax. */
    fun floorContact(p0: Vec3, v0: Vec3, vt: Double = DEFAULT_VT, dt: Double = 1.0 / 2400, tMax: Double = 5.0): FloorContact? {
        if (p0.z <= 0) return FloorContact(0.0, p0, v0)
        val k = dragK(vt)
        val s = doubleArrayOf(p0.x, p0.y, p0.z, v0.x, v0.y, v0.z)
        val next = DoubleArray(6)
        val scratch = DoubleArray(24)
        var t = 0.0
        while (t < tMax) {
            rk4(s, dt, k, next, scratch)
            if (next[2] <= 0) {
                // Linear interpolation inside the last step, as the Python does.
                val frac = s[2] / (s[2] - next[2])
                fun at(i: Int) = s[i] + frac * (next[i] - s[i])
                return FloorContact(t + frac * dt, Vec3(at(0), at(1), at(2)), Vec3(at(3), at(4), at(5)))
            }
            next.copyInto(s)
            t += dt
        }
        return null
    }

    /**
     * Back-extrapolates along a near-straight fast segment, where drag
     * dominates gravity: v(x) = v0 exp(-k x).
     */
    fun speedAtRacket(speed: Double, distanceFromRacket: Double, vt: Double = DEFAULT_VT): Double =
        speed * exp(dragK(vt) * distanceFromRacket)

    /**
     * The fit calls this hundreds of times per shot, so it works on flat
     * arrays: state is (x, y, z, vx, vy, vz); outP and outV get 3 values per time.
     */
    internal fun simulateInto(state0: DoubleArray, times: DoubleArray, k: Double, substeps: Int, outP: DoubleArray, outV: DoubleArray?) {
        val s = state0.copyOf(6)
        val next = DoubleArray(6)
        val scratch = DoubleArray(24)
        var t = 0.0
        for (i in times.indices) {
            val span = times[i] - t
            if (span > 0) {
                val n = maxOf(1, ceil(span * 240 * substeps).toInt())
                val h = span / n
                repeat(n) {
                    rk4(s, h, k, next, scratch)
                    next.copyInto(s)
                }
                t = times[i]
            }
            outP[3 * i] = s[0]; outP[3 * i + 1] = s[1]; outP[3 * i + 2] = s[2]
            if (outV != null) {
                outV[3 * i] = s[3]; outV[3 * i + 1] = s[4]; outV[3 * i + 2] = s[5]
            }
        }
    }

    /** One classic RK4 step of the state s into out; scratch holds the four stage velocities and accelerations. */
    private fun rk4(s: DoubleArray, h: Double, k: Double, out: DoubleArray, scratch: DoubleArray) {
        // scratch[0..11]: velocities k1p..k4p; scratch[12..23]: accelerations k1v..k4v.
        for (stage in 0 until 4) {
            val w = when (stage) {
                0 -> 0.0
                3 -> h
                else -> 0.5 * h
            }
            val prev = 12 + 3 * (stage - 1)
            val vx = if (stage == 0) s[3] else s[3] + w * scratch[prev]
            val vy = if (stage == 0) s[4] else s[4] + w * scratch[prev + 1]
            val vz = if (stage == 0) s[5] else s[5] + w * scratch[prev + 2]
            val drag = -k * sqrt(vx * vx + vy * vy + vz * vz)
            scratch[3 * stage] = vx; scratch[3 * stage + 1] = vy; scratch[3 * stage + 2] = vz
            scratch[12 + 3 * stage] = drag * vx
            scratch[12 + 3 * stage + 1] = drag * vy
            scratch[12 + 3 * stage + 2] = drag * vz - G
        }
        for (j in 0 until 3) {
            out[j] = s[j] + h / 6 * (scratch[j] + 2 * scratch[3 + j] + 2 * scratch[6 + j] + scratch[9 + j])
            out[3 + j] = s[3 + j] + h / 6 * (scratch[12 + j] + 2 * scratch[15 + j] + 2 * scratch[18 + j] + scratch[21 + j])
        }
    }
}
