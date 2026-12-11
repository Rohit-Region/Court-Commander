package com.courtcommander.court

import kotlin.math.abs

/**
 * The name players give a shot, read from its fitted flight: where it was hit from and how high,
 * which way it left the racket, how fast, how high it went, and where it comes down.
 *
 * Only shots hit from the near half are named. The camera stands behind that half, so the near
 * player is large and close and the hit point is well measured; on the far half a metre of depth is
 * a few pixels, and a drop and a smash differ by little more than that.
 *
 * The hit point is where the shuttle was first seen, which is at the racket for a shot followed
 * from the hit and a little after it otherwise. The boundaries are where players would argue
 * (a fast drop or a slow smash); they are a start, to be tuned on real rallies.
 */
enum class ShotKind(val label: String) {
    SMASH("SMASH"),
    DROP("DROP"),
    LIFT("LIFT"),
    CLEAR("CLEAR"),
    NET_SHOT("NET SHOT"),
    DRIVE("DRIVE"),
    /** Slow, flat or gently rising from mid-court: a push or a defensive block. */
    PUSH("PUSH");

    companion object {
        /** Contact above this is overhead: smashes, drops and clears are hit from up here. */
        const val OVERHEAD_M = 1.9

        /** Contact below this is underarm: lifts and net shots are hit from down here. */
        const val UNDERARM_M = 1.3

        /** A smash leaves the racket at least this fast; slower and downward is a drop or a push. */
        const val SMASH_KMH = 110.0

        /** A drive is flat and at least this fast; slower and flat is a push, left unnamed. */
        const val DRIVE_KMH = 70.0

        /** Steeper than this up is a lift or clear, not a flat shot. */
        const val UP_DEG = 15.0

        /** Steeper than this down is hit down: a smash, or a steep drop. */
        const val DOWN_DEG = -5.0

        /** Flatter than this either way is a drive. */
        const val FLAT_DEG = 12.0

        /** Landing within this of the net is short: drops and net shots land here, about the short service line. */
        const val SHORT_M = 2.5

        /** Landing at least this far past the net is deep: lifts and clears land here. */
        const val DEEP_M = 4.5

        /** Hit within this of the net is from the front court: net shots and most lifts. */
        const val FRONT_M = 2.2

        /** A drive stays below this; a higher flat-ish shot is a defensive push or a clear. */
        const val DRIVE_APEX_M = 2.6

        /**
         * The shot's name, or null when it is hit from the far half or falls back on the hitter's side.
         * A clear case by the rules below; otherwise the nearest name by direction, speed and length,
         * since a shot shown as plain SHOT tells the players nothing (owner's ask, 10 Dec).
         * [hit] is where it was first seen and [landing] where its path meets the floor, in court metres.
         */
        fun of(hit: Vec3, landing: Pair<Double, Double>, speedKmh: Double, launchDeg: Double, apexM: Double, sport: Sport = Sport.BADMINTON): ShotKind? {
            val net = sport.netY
            // Near half only, and going over towards the far half: a shuttle seen falling back
            // towards the hitter is a mishit or a pick-up, not a shot.
            if (hit.y >= net || landing.second <= net) return null
            val fromNet = net - hit.y
            val past = landing.second - net
            return when {
                hit.z >= OVERHEAD_M && launchDeg <= DOWN_DEG && speedKmh >= SMASH_KMH -> SMASH
                hit.z >= OVERHEAD_M && fromNet > FRONT_M && past <= SHORT_M && launchDeg < UP_DEG -> DROP
                hit.z >= OVERHEAD_M && launchDeg > DOWN_DEG && past >= DEEP_M -> CLEAR
                hit.z <= UNDERARM_M && fromNet <= FRONT_M && past <= SHORT_M && apexM < DRIVE_APEX_M -> NET_SHOT
                hit.z <= UNDERARM_M && launchDeg >= UP_DEG && past >= DEEP_M -> LIFT
                abs(launchDeg) <= FLAT_DEG && apexM < DRIVE_APEX_M && speedKmh >= DRIVE_KMH -> DRIVE
                else -> nearest(hit.z, fromNet, past, speedKmh, launchDeg, apexM)
            }
        }

        /** The closest name for a shot between the clear cases: by which way it left, then speed and length. */
        private fun nearest(z: Double, fromNet: Double, past: Double, speedKmh: Double, launchDeg: Double, apexM: Double): ShotKind = when {
            launchDeg <= DOWN_DEG -> if (speedKmh >= SMASH_KMH) SMASH else DROP
            launchDeg >= UP_DEG -> when {
                past >= DEEP_M -> if (z >= OVERHEAD_M) CLEAR else LIFT
                fromNet <= FRONT_M -> NET_SHOT
                apexM < DRIVE_APEX_M + 0.5 -> PUSH
                else -> LIFT
            }
            speedKmh >= DRIVE_KMH -> DRIVE
            fromNet <= FRONT_M && past <= SHORT_M -> NET_SHOT
            z >= OVERHEAD_M && past <= SHORT_M -> DROP
            else -> PUSH
        }
    }
}
