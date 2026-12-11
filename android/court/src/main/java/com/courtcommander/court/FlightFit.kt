package com.courtcommander.court

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/**
 * The shuttle's image positions on the frames where it was found.
 * frames are capture frame indices (increasing, gaps allowed); fps is the true
 * capture rate, not the file's playback rate.
 */
class ShuttleTrack(val frames: IntArray, val u: DoubleArray, val v: DoubleArray, val fps: Double) {
    init {
        require(u.size == frames.size && v.size == frames.size) { "frames, u and v must have the same length" }
    }

    val size: Int get() = frames.size

    internal fun subset(keep: BooleanArray): ShuttleTrack {
        val idx = frames.indices.filter { keep[it] }
        return ShuttleTrack(
            IntArray(idx.size) { frames[idx[it]] },
            DoubleArray(idx.size) { u[idx[it]] },
            DoubleArray(idx.size) { v[idx[it]] },
            fps,
        )
    }
}

/**
 * A fitted flight. p0 and v0 are at the first observation; tFirst is that
 * observation's time from the clip start. landingSpeed is m/s at floor contact.
 */
data class Flight(
    val p0: Vec3,
    val v0: Vec3,
    val landingX: Double,
    val landingY: Double,
    val landingCov: Covariance2,
    val landingSpeed: Double,
    val rmsPx: Double,
    val tFirst: Double,
    /** Fitted with a second phone's sightings as well: the distance measured, not only inferred. */
    val sideSeen: Boolean = false,
) {
    /** Worst-direction 1-sigma, for sanity gating. */
    val landingSigmaM: Double
        get() {
            val (a, b, c) = landingCov
            return sqrt((a + c) / 2 + sqrt((a - c) * (a - c) / 4 + b * b))
        }

    val firstSpeedKmh: Double get() = v0.norm() * 3.6
}

/**
 * Fits a 3D drag-and-gravity flight to a 2D pixel track from one camera.
 *
 * A single image track cannot say how far away the shuttle is. The physics
 * model removes that ambiguity: only one starting position and velocity make
 * the projected curve bend and slow down the way the pixels do. The landing
 * point comes from where the fitted flight meets the floor, which is more
 * accurate than any single frame because a fast shuttle moves 10+ cm per frame
 * even at 240 fps.
 *
 * Mirrors courtcmd/fit.py (fit_flight) and the call gating in courtcmd/pipeline.py.
 */
object FlightFit {
    const val MIN_FRAMES = 6
    const val OUTLIER_PX = 5.0
    const val MIN_APPROACH_COVERAGE = 0.85
    const val APPROACH_FRAMES = 30

    // Physical search box: the shuttle starts above the floor, within a few metres
    // of the court, no faster than about 1.3x the world-record smash.
    private const val V_MAX = 200.0
    private val LOWER = doubleArrayOf(-3.0, -3.0, 0.2, -V_MAX, -V_MAX, -V_MAX)
    private val UPPER = doubleArrayOf(9.1, 16.4, 5.0, V_MAX, V_MAX, V_MAX)
    private val X_SCALE = doubleArrayOf(1.0, 1.0, 1.0, 10.0, 10.0, 10.0)
    private const val F_SCALE_PX = 2.0
    private const val MAX_NFEV = 400
    private val START_HEIGHTS = doubleArrayOf(1.0, 1.8, 2.6, 3.4)
    private val START_SPEED_MULTS = doubleArrayOf(1.5, 4.0)
    // Down the court rather than up: a shuttle near camera height is seen along an almost level
    // line of sight, where a few metres of height is tens of metres of distance.
    private val SHOT_END_DEPTHS = doubleArrayOf(4.0, 7.0, 10.0, 13.0)
    private const val SHOT_SPEED_MULT = 1.5

    /**
     * exposureS shifts each observation to the middle of its motion streak.
     * pixelSigma and modelSigmaM add the detector's and the flight model's own
     * error to the fit's landing covariance.
     *
     * Throws IllegalArgumentException when the track is too short, the first
     * observation is not below any plausible hit height, or the fitted flight
     * never reaches the floor.
     */
    fun fit(
        track: ShuttleTrack,
        cam: CameraPose,
        vt: Double = Physics.DEFAULT_VT,
        exposureS: Double = 0.0,
        pixelSigma: Double = 0.5,
        modelSigmaM: Double = 0.01,
        /**
         * Also start from flights towards points along the line of sight of the last sighting, at a
         * few distances down the court, for a shot followed off the racket and lost high. The landing
         * starts all aim down at the floor under the last sighting, which for a clear lost at the top
         * of the picture is nowhere near.
         */
        shotStarts: Boolean = false,
    ): Flight {
        require(track.size >= MIN_FRAMES) { "Need at least $MIN_FRAMES tracked frames to fit a flight" }
        val tFirst = track.frames[0] / track.fps
        val projector = Projector(cam)
        val k = Physics.dragK(vt)
        val (endX, endY) = cam.imageToFloor(track.u.last(), track.v.last())

        var obs = track
        var times = observationTimes(obs, exposureS)
        val duration = times.last() - times[0]

        var best: LsqResult? = null
        for (z0 in START_HEIGHTS) {
            val p0 = pointAtHeight(cam, obs.u[0], obs.v[0], z0) ?: continue
            val hx = endX - p0.x
            val hy = endY - p0.y
            val dist = hypot(hx, hy)
            for (mult in START_SPEED_MULTS) {
                val speed = max(5.0, mult * dist / max(duration, 1e-3))
                val d = Vec3(hx / max(dist, 1e-6), hy / max(dist, 1e-6), -z0 / max(dist, 1e-6))
                val v0 = d * (speed / d.norm())
                val raw = doubleArrayOf(p0.x, p0.y, p0.z, v0.x, v0.y, v0.z)
                val x0 = DoubleArray(6) { raw[it].coerceIn(LOWER[it] + 1e-6, UPPER[it] - 1e-6) }
                val sol = solve(x0, obs, times, projector, k)
                if (best == null || sol.cost < best.cost) best = sol
            }
            if (!shotStarts) continue
            for (yEnd in SHOT_END_DEPTHS) {
                val end = pointAtDepth(cam, obs.u.last(), obs.v.last(), yEnd) ?: continue
                // Drag slows every shot, so it left the racket faster than its average.
                val v0 = (end - p0) * (SHOT_SPEED_MULT / max(duration, 1e-3))
                val raw = doubleArrayOf(p0.x, p0.y, p0.z, v0.x, v0.y, v0.z)
                val x0 = DoubleArray(6) { raw[it].coerceIn(LOWER[it] + 1e-6, UPPER[it] - 1e-6) }
                val sol = solve(x0, obs, times, projector, k)
                if (best == null || sol.cost < best.cost) best = sol
            }
        }
        requireNotNull(best) { "First observation is not below any plausible hit height; check calibration" }

        // Stray detections (noise, a flicker band) that the tracker accepted: drop
        // points far off the fitted flight and refit, so they can't fail the
        // reprojection check or bend the landing.
        val err = DoubleArray(obs.size) { hypot(best.f[2 * it], best.f[2 * it + 1]) }
        val limit = max(OUTLIER_PX, 4 * median(err))
        val keep = BooleanArray(err.size) { err[it] <= limit }
        if (keep.any { !it } && keep.count { it } >= MIN_FRAMES) {
            obs = obs.subset(keep)
            times = observationTimes(obs, exposureS)
            best = solve(best.x, obs, times, projector, k)
        }

        val params = best.x
        val contact = Physics.floorContact(Vec3(params[0], params[1], params[2]), Vec3(params[3], params[4], params[5]), vt)
            ?: throw IllegalArgumentException("Fitted flight never reaches the floor")
        val landing = landingOnFloor(params, cam, vt)!!
        val rms = sqrt(best.f.sumOf { it * it } / best.f.size)

        val fitCov = landingCov(best, cam, vt, obs.size, landing)
        val landPx = cam.project(Vec3(landing.first, landing.second, 0.0))
        val sigmaPx = pixelSigma * floorMetresPerPixel(cam, landPx.u, landPx.v)
        val extra = sigmaPx * sigmaPx + modelSigmaM * modelSigmaM
        return Flight(
            p0 = Vec3(params[0], params[1], params[2]),
            v0 = Vec3(params[3], params[4], params[5]),
            landingX = landing.first,
            landingY = landing.second,
            landingCov = Covariance2(fitCov.xx + extra, fitCov.xy, fitCov.yy + extra),
            landingSpeed = contact.velocity.norm(),
            rmsPx = rms,
            tFirst = tFirst,
        )
    }

    /**
     * A second phone's sightings of the same flight, from the side: [times] in seconds from the main
     * track's first frame, on the main phone's clock (the link measured the difference between them).
     * [weight] scales its pixels against the main phone's: below 1 for a blurred 30 fps side picture.
     */
    class SideView(val cam: CameraPose, val times: DoubleArray, val u: DoubleArray, val v: DoubleArray, val weight: Double = 1.0) {
        init { require(times.size == u.size && u.size == v.size) { "times, u and v must have the same length" } }
    }

    /**
     * [fit] with a second phone's sightings as well. One phone sees each sighting only as a direction,
     * and the distance along it comes from how a shuttle flies; seen from the side as well, the two
     * directions cross where the shuttle really was, and the flight is held to both. The pings leave the
     * two clocks a millisecond or two apart, so that is fitted too, within [MAX_CLOCK_S]. The main
     * phone's fit is the start; with too few side sightings in the flight's span, or side sightings the
     * fitted flight does not pass through (another shuttle, a glint), it is the answer.
     */
    fun fitTwoView(
        track: ShuttleTrack,
        cam: CameraPose,
        side: SideView?,
        vt: Double = Physics.DEFAULT_VT,
        exposureS: Double = 0.0,
        pixelSigma: Double = 0.5,
        modelSigmaM: Double = 0.01,
        /** As [fit]'s: so with no side phone the answer is exactly the one-phone fit the caller always had. */
        shotStarts: Boolean = true,
    ): Flight {
        val single = fit(track, cam, vt, exposureS, pixelSigma, modelSigmaM, shotStarts)
        if (side == null) return single
        val mainTimes = observationTimes(track, exposureS)
        val span = mainTimes.last() + SIDE_REACH_S
        // Room either side for the clock shift: the simulation runs forward from the first sighting only.
        val keep = side.times.indices.filter { side.times[it] in MAX_CLOCK_S..span }.sortedBy { side.times[it] }
        if (keep.size < MIN_SIDE_SIGHTINGS) return single
        val sideT = DoubleArray(keep.size) { side.times[keep[it]] }
        val sideU = DoubleArray(keep.size) { side.u[keep[it]] }
        val sideV = DoubleArray(keep.size) { side.v[keep[it]] }
        val mainP = Projector(cam)
        val sideP = Projector(side.cam)
        val k = Physics.dragK(vt)
        val mainPos = DoubleArray(3 * mainTimes.size)
        val sidePos = DoubleArray(3 * sideT.size)
        val shifted = DoubleArray(sideT.size)
        val px = DoubleArray(2)
        val nMain = 2 * mainTimes.size
        val resid = { x: DoubleArray ->
            Physics.simulateInto(x, mainTimes, k, substeps = 2, outP = mainPos, outV = null)
            for (i in sideT.indices) shifted[i] = sideT[i] + x[6]
            Physics.simulateInto(x, shifted, k, substeps = 2, outP = sidePos, outV = null)
            val r = DoubleArray(nMain + 2 * sideT.size)
            for (i in mainTimes.indices) {
                mainP.project(mainPos[3 * i], mainPos[3 * i + 1], max(mainPos[3 * i + 2], 0.0), r, 2 * i)
                r[2 * i] -= track.u[i]
                r[2 * i + 1] -= track.v[i]
            }
            for (i in sideT.indices) {
                sideP.project(sidePos[3 * i], sidePos[3 * i + 1], max(sidePos[3 * i + 2], 0.0), px, 0)
                r[nMain + 2 * i] = (px[0] - sideU[i]) * side.weight
                r[nMain + 2 * i + 1] = (px[1] - sideV[i]) * side.weight
            }
            r
        }
        val lower = LOWER + doubleArrayOf(-MAX_CLOCK_S)
        val upper = UPPER + doubleArrayOf(MAX_CLOCK_S)
        val x0 = doubleArrayOf(single.p0.x, single.p0.y, single.p0.z, single.v0.x, single.v0.y, single.v0.z, 0.0)
            .let { raw -> DoubleArray(7) { raw[it].coerceIn(lower[it] + 1e-9, upper[it] - 1e-9) } }
        val best = robustLeastSquares(resid, x0, lower, upper, X_SCALE + doubleArrayOf(CLOCK_SCALE_S), F_SCALE_PX, MAX_NFEV)
        // The side view must agree with the flight, in its own pixels, or it was some other spot.
        val sideRms = sqrt((nMain until best.f.size).sumOf { best.f[it] * best.f[it] } / (best.f.size - nMain)) / side.weight
        val mainRms = sqrt((0 until nMain).sumOf { best.f[it] * best.f[it] } / nMain)
        if (sideRms > MAX_SIDE_RMS_PX || mainRms > max(MAX_SIDE_RMS_PX, 2 * single.rmsPx)) return single
        val params = best.x
        val contact = Physics.floorContact(Vec3(params[0], params[1], params[2]), Vec3(params[3], params[4], params[5]), vt) ?: return single
        val landing = landingOnFloor(params, cam, vt) ?: return single
        val fitCov = landingCov(best, cam, vt, best.f.size / 2, landing)
        val landPx = cam.project(Vec3(landing.first, landing.second, 0.0))
        val sigmaPx = pixelSigma * floorMetresPerPixel(cam, landPx.u, landPx.v)
        val extra = sigmaPx * sigmaPx + modelSigmaM * modelSigmaM
        return Flight(
            p0 = Vec3(params[0], params[1], params[2]),
            v0 = Vec3(params[3], params[4], params[5]),
            landingX = landing.first,
            landingY = landing.second,
            landingCov = Covariance2(fitCov.xx + extra, fitCov.xy, fitCov.yy + extra),
            landingSpeed = contact.velocity.norm(),
            rmsPx = mainRms,
            tFirst = single.tFirst,
            sideSeen = true,
        )
    }

    // The clocks after pinging agree to a millisecond or two; the fit may move them this far, no further.
    private const val MAX_CLOCK_S = 0.006
    private const val CLOCK_SCALE_S = 0.001
    // Side sightings further than this off the fitted flight, on average, belong to something else.
    private const val MAX_SIDE_RMS_PX = 8.0

    // Side sightings this long past the main phone's last are still the same flight (it lost it first).
    private const val SIDE_REACH_S = 0.3
    // Fewer than this from the side add nothing the main phone's fit does not already know.
    private const val MIN_SIDE_SIGHTINGS = 4

    /**
     * A good fit reprojects within a pixel or two, lands with a finite error bar,
     * and starts no faster than the world-record smash (565 km/h).
     */
    fun isTrustworthy(flight: Flight): Boolean {
        val c = flight.landingCov
        return flight.rmsPx < 3.0 && c.xx.isFinite() && c.xy.isFinite() && c.yy.isFinite() &&
            flight.landingSigmaM < 0.25 && flight.firstSpeedKmh < 600
    }

    /**
     * Share of the last APPROACH_FRAMES frames before landing that hold a detection.
     *
     * The approach decides the call. Gaps there mean the shuttle was lost
     * (lights fully off each cycle, say), and the fit's error bar then
     * understates the real error, so the call is refused.
     */
    fun approachCoverage(track: ShuttleTrack): Double {
        val last = track.frames.last()
        return track.frames.count { it > last - APPROACH_FRAMES }.toDouble() / APPROACH_FRAMES
    }

    /**
     * The line call for a fitted flight, or NO_CALL when the fit or the
     * approach coverage cannot be trusted. track is the flight part that was fitted.
     */
    fun call(flight: Flight, track: ShuttleTrack, mode: Mode, sport: Sport = Sport.BADMINTON): Call =
        if (isTrustworthy(flight) && approachCoverage(track) >= MIN_APPROACH_COVERAGE) {
            classify(flight.landingX, flight.landingY, mode, flight.landingCov, sport = sport)
        } else {
            Call(Verdict.NO_CALL, signedMargin(flight.landingX, flight.landingY, mode, sport), flight.landingSigmaM)
        }

    /**
     * Cuts the track where the shuttle stops moving: returns the flight part and
     * the first still frame, or the whole track and null when it never settles.
     */
    fun splitAtLanding(track: ShuttleTrack, stillPx: Double = 1.0, stillFrames: Int = 4): Pair<ShuttleTrack, Int?> {
        val i = restIndex(track.frames, track.u, track.v, track.fps, stillPx, stillFrames) ?: return track to null
        return track.subset(BooleanArray(track.size) { it <= i }) to track.frames[i]
    }

    /** How long a landed shuttle is watched for staying put: well past the pause at the top of a lob. */
    const val SETTLE_S = 0.25

    /** A rest needs watching at least this long; the pause at the top of a lob that ends a track is shorter. */
    const val WATCH_S = 0.08

    /**
     * Index of the point where the shuttle came to rest, or null. Rest is [stillFrames] steps in a
     * row under [stillPx], after which it stays within [SETTLE_PX_PER_STILL_PX] x [stillPx] of that
     * point for [SETTLE_S]. At the top of a high shot seen from behind the
     * court the shuttle hangs almost still on screen for a few frames and then moves off again; a
     * shuttle on the floor drops dead.
     */
    fun restIndex(frames: IntArray, u: DoubleArray, v: DoubleArray, fps: Double, stillPx: Double, stillFrames: Int = 4): Int? {
        if (fps <= LOW_RATE_FPS) return lowRateRestIndex(frames, u, v, fps, stillPx)
        val n = frames.size
        if (n < stillFrames + 2) return null
        val settle = SETTLE_PX_PER_STILL_PX * stillPx
        val window = SETTLE_S * fps
        var run = 0
        for (k in 1 until n) {
            run = if (hypot(u[k] - u[k - 1], v[k] - v[k - 1]) < stillPx) run + 1 else 0
            if (run < stillFrames) continue
            val i = k - stillFrames
            // Watched long enough: a track that ends during the pause at the top of a lob would
            // otherwise pass for a landing.
            if (frames[n - 1] - frames[i] < WATCH_S * fps) return null
            var stays = true
            var j = i + 1
            while (j < n && frames[j] - frames[i] <= window) {
                if (hypot(u[j] - u[i], v[j] - v[i]) > settle) { stays = false; break }
                j++
            }
            if (stays) return i
        }
        return null
    }

    /**
     * Filmed at this rate or less (a phone video), a shuttle lying on the floor is a blurred spot whose
     * middle wanders several pixels from frame to frame, and it often rolls a little after landing.
     */
    const val LOW_RATE_FPS = 60.0

    /** There a shuttle at rest stays within this of where it stopped, in multiples of the still step: 40 pixels at 1080p. */
    const val LOW_RATE_REST_PX_PER_STILL_PX = 40.0

    /** ...for at least this long, and to the end of the path. */
    const val LOW_RATE_REST_S = 0.4

    /**
     * [restIndex] for a low frame rate: the first point the path stays within
     * [LOW_RATE_REST_PX_PER_STILL_PX] x [stillPx] of to its end, at least [LOW_RATE_REST_S] later and
     * seen in at least half the frames since. The top of a lob seen end on hangs as near still, but
     * the path always moves off again.
     */
    private fun lowRateRestIndex(frames: IntArray, u: DoubleArray, v: DoubleArray, fps: Double, stillPx: Double): Int? {
        val n = frames.size
        val reach = LOW_RATE_REST_PX_PER_STILL_PX * stillPx
        // Scanning back from the end finds the earliest point the rest of the path stays near.
        var best: Int? = null
        for (i in n - 2 downTo 0) {
            if ((i + 1 until n).any { hypot(u[it] - u[i], v[it] - v[i]) > reach }) break
            val span = frames[n - 1] - frames[i]
            if (span >= LOW_RATE_REST_S * fps && n - 1 - i >= span / 2) best = i
        }
        return best
    }

    /** Drift allowed after landing, in multiples of the still step: detector jitter, a cork rocking. */
    const val SETTLE_PX_PER_STILL_PX = 3.0

    private fun observationTimes(tr: ShuttleTrack, exposureS: Double) =
        DoubleArray(tr.size) { (tr.frames[it] - tr.frames[0]) / tr.fps + exposureS / 2 }

    private fun solve(x0: DoubleArray, obs: ShuttleTrack, times: DoubleArray, projector: Projector, k: Double): LsqResult {
        val pos = DoubleArray(3 * times.size)
        val resid = { x: DoubleArray ->
            Physics.simulateInto(x, times, k, substeps = 2, outP = pos, outV = null)
            val r = DoubleArray(2 * times.size)
            for (i in times.indices) {
                // The model flight continues below the floor; the shuttle cannot.
                projector.project(pos[3 * i], pos[3 * i + 1], max(pos[3 * i + 2], 0.0), r, 2 * i)
                r[2 * i] -= obs.u[i]
                r[2 * i + 1] -= obs.v[i]
            }
            r
        }
        return robustLeastSquares(resid, x0, LOWER, UPPER, X_SCALE, F_SCALE_PX, MAX_NFEV)
    }

    /** The point on the line of sight through (u, v) that is [y] metres down the court, if in front of the camera. */
    private fun pointAtDepth(cam: CameraPose, u: Double, v: Double, y: Double): Vec3? {
        val c = cam.position
        val d = cam.ray(u, v)
        if (kotlin.math.abs(d.y) < 1e-9) return null
        val s = (y - c.y) / d.y
        return if (s > 0) c + d * s else null
    }

    private fun pointAtHeight(cam: CameraPose, u: Double, v: Double, z: Double): Vec3? {
        val c = cam.position
        val d = cam.ray(u, v)
        if (kotlin.math.abs(d.z) < 1e-9) return null
        val s = (z - c.z) / d.z
        return if (s > 0) c + d * s else null
    }

    /**
     * Floor contact taken through the homography, not the 3D pose.
     *
     * The fit pins down where in the image the flight meets the floor very
     * well, but its 3D position inherits any focal-length error. The refined
     * homography maps that pixel to the floor without needing the focal length.
     */
    private fun landingOnFloor(params: DoubleArray, cam: CameraPose, vt: Double): Pair<Double, Double>? {
        val contact = Physics.floorContact(Vec3(params[0], params[1], params[2]), Vec3(params[3], params[4], params[5]), vt)
            ?: return null
        val px = cam.project(contact.position)
        return cam.imageToFloor(px.u, px.v)
    }

    /** Propagates the fit covariance to the landing point by finite differences. */
    private fun landingCov(sol: LsqResult, cam: CameraPose, vt: Double, nObs: Int, base: Pair<Double, Double>): Covariance2 {
        val infinite = Covariance2(Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY)
        val params = sol.x
        val n = params.size
        val dof = max(1, 2 * nObs - n)
        val s2 = 2 * sol.cost / dof
        val jtj = Array(n) { i -> DoubleArray(n) { j -> sol.jac.sumOf { it[i] * it[j] } } }
        val cov = try {
            Array(n) { col -> solveLinear(jtj, DoubleArray(n) { if (it == col) 1.0 else 0.0 }) }
        } catch (e: IllegalArgumentException) {
            return infinite
        }
        // cov holds columns of the inverse; it is symmetric, so rows and columns agree.
        val g = Array(2) { DoubleArray(n) }
        for (i in 0 until n) {
            val h = 1e-4 * max(1.0, kotlin.math.abs(params[i]))
            val p = params.copyOf()
            p[i] += h
            val moved = landingOnFloor(p, cam, vt) ?: return infinite
            g[0][i] = (moved.first - base.first) / h
            g[1][i] = (moved.second - base.second) / h
        }
        fun entry(a: Int, b: Int): Double {
            var s = 0.0
            for (i in 0 until n) for (j in 0 until n) s += g[a][i] * cov[j][i] * g[b][j]
            return s2 * s
        }
        return Covariance2(entry(0, 0), entry(0, 1), entry(1, 1))
    }

    /** Worst-case floor distance moved by a one-pixel image error at (u, v). */
    internal fun floorMetresPerPixel(cam: CameraPose, u: Double, v: Double): Double {
        val (bx, by) = cam.imageToFloor(u, v)
        val (ax, ay) = cam.imageToFloor(u + 1, v)
        val (cx, cy) = cam.imageToFloor(u, v + 1)
        return max(hypot(ax - bx, ay - by), hypot(cx - bx, cy - by))
    }

    private fun median(a: DoubleArray): Double {
        val s = a.sorted()
        val m = s.size / 2
        return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) / 2
    }

    /** CameraPose.project without allocating, for the fit's inner loop. */
    private class Projector(cam: CameraPose) {
        private val r = cam.rotation.m
        private val t = cam.translation
        private val f = cam.focalPx
        private val cu = cam.width / 2.0
        private val cv = cam.height / 2.0
        private val bend = cam.bend
        private val halfDiagonal = LensBend.halfDiagonal(cam.width, cam.height)

        fun project(x: Double, y: Double, z: Double, out: DoubleArray, at: Int) {
            val cx = r[0] * x + r[1] * y + r[2] * z + t.x
            val cy = r[3] * x + r[4] * y + r[5] * z + t.y
            val cz = r[6] * x + r[7] * y + r[8] * z + t.z
            val du = f * cx / cz
            val dv = f * cy / cz
            val s = LensBend.scale(du / halfDiagonal, dv / halfDiagonal, bend)
            out[at] = du * s + cu
            out[at + 1] = dv * s + cv
        }
    }
}
