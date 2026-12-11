package com.courtcommander.court

import kotlin.math.hypot

/**
 * Shots as they are played, from the live preview: who hit, which shot, a rough speed and angle.
 *
 * Fed one picture at a time on a steady grid of frame numbers (missed pictures leave gaps). A new
 * flight that starts right by a player's racket hand is that player's shot; once enough of it has
 * been seen it is measured from the hitter's hand ([AnchoredShot]) and reported, once.
 */
/** [model]: the flight score's weights, a hall's refit once it has learned from answers ([FlightModel.refit]). */
class LiveShots(
    private val fps: Double,
    width: Int,
    private val sport: Sport = Sport.BADMINTON,
    model: FlightModel = FlightModel.BASE,
    /** The shuttle's fall speed, for fitting a flight on its own when nobody was seen hitting it. */
    private val vt: Double = Physics.DEFAULT_VT,
) {
    private val scale = width / 1920.0

    data class Shot(
        val startFrame: Int,
        val hitter: String?,
        val team: Team?,
        val speedKmh: Double?,
        val launchDeg: Double?,
        val kind: ShotKind?,
        val landing: Pair<Double, Double>?,
        /** The same shot as an earlier flight, picked up again after the shuttle was lost for a moment: not a new shot. */
        val continues: Boolean = false,
        /** Why there is no speed, in a few words for the screen; null when there is one. */
        val noSpeed: String? = null,
        /** Court y (metres from the near baseline) where it was hit, when known: which half a serve came from. */
        val startY: Double? = null,
        /** Measured from the shuttle's flight alone, nobody seen hitting it: a rougher speed. */
        val fromFlight: Boolean = false,
        /** How far the fit from the hitter's hand missed the sightings, px at 1080p; for the log. */
        val handFitPx: Double? = null,
        /** How far the fit of the flight alone missed them, when it was tried; for the log. */
        val flightFitPx: Double? = null,
        /** Why the flight alone gave no speed either, when it was tried; for the log. */
        val flightWhy: String? = null,
        /** Height of the hit, metres, when the flight was fitted: a serve is struck low. */
        val startZ: Double? = null,
        /** Court x (metres from the left doubles sideline) where it was hit, when known: which service court a serve came from. */
        val startX: Double? = null,
        /**
         * How far over the net tape the flight crossed, metres; below nil it went into the net. Null when
         * the flight was not fitted or comes down before reaching the net.
         */
        val netClearM: Double? = null,
    )

    /** The players in one picture, with the racket wrist of each one known. */
    class Seen(val players: List<NamedPlayer>, val racket: Map<String, Int>)

    private val chains = ShuttleChains(fps, width, model = model, flightRules = true)
    private val seen = ArrayDeque<Pair<Int, Seen>>()
    private val reported = HashSet<Int>()
    private var current: List<ShuttleTrack> = emptyList()
    private var lastFrame = -1
    // The team that hit the last shot and when, for taking turns within a rally.
    private var lastTeam: Team? = null
    private var lastHitFrame = Int.MIN_VALUE / 2
    // The last flight-alone fit's miss, px at 1080p, for the log.
    private var lastFlightFitPx: Double? = null
    // Why the last flight-alone fit gave no speed, for the log.
    private var lastFlightWhy: String? = null

    /** Sightings before a shot is reported: about a quarter of a second, enough to tell a lift from a drop. */
    private val reportAt = maxOf(AnchoredShot.MIN_SIGHTINGS, (0.27 * fps).toInt())
    private val keepFrames = (3 * fps).toInt()

    fun players(frame: Int, s: Seen) {
        seen.addLast(frame to s)
        while (seen.size > 1 && seen.first().first < frame - keepFrames) seen.removeFirst()
    }

    /** Adds one picture's shuttle candidates (pixels of the court camera's picture); returns shots ready to report. */
    fun add(frame: Int, candidates: List<Candidate>, cam: CameraPose?): List<Shot> {
        chains.add(frame, candidates)
        chains.forget(frame - keepFrames)
        val out = ArrayList<Shot>()
        current = chains.flights()
        // A flight is forgotten as reported only once the follower has let go of it too: a long flight
        // still held after its start was dropped came back as a new shot on every picture, the same
        // speed listed again and again and the rally's shot count running away.
        reported.retainAll { start -> start >= frame - keepFrames || current.any { it.frames[0] == start } }
        lastFrame = frame
        for (f in current) {
            val start = f.frames[0]
            if (start in reported) continue
            val ended = f.frames.last() < frame - 3
            if (f.size < reportAt && !ended) continue
            if (f.size < AnchoredShot.MIN_SIGHTINGS) continue
            reported += start
            val continues = continuesEarlier(f)
            // A flight picked up again keeps its hitter from before; a new one must start at a racket hand.
            val shot = measure(f, cam, needHitter = !continues) ?: continue
            out += if (continues) shot.copy(continues = true) else shot
        }
        return out
    }

    /** The flight seen most lately, still going or just ended; null when the follower holds none. */
    fun latest(): ShuttleTrack? = current.maxByOrNull { it.frames.last() }

    /**
     * The shuttle's latest path, newest point last, while it is in flight now: the last [max]
     * sightings of the flight seen in the latest picture or the one before. Null between shots.
     */
    fun trail(max: Int = 12): List<Pixel>? {
        val f = current.lastOrNull { it.frames.last() >= lastFrame - 1 } ?: return null
        val from = (f.size - max).coerceAtLeast(0)
        return (from until f.size).map { Pixel(f.u[it], f.v[it]) }
    }

    /**
     * True when [f] starts where an earlier flight, which ended moments before, was heading, and in
     * the same direction: the shuttle passed behind a player or a net post and the follower lost it.
     * A hit turns the shuttle round, so a new shot never carries straight on from the last one.
     */
    private fun continuesEarlier(f: ShuttleTrack): Boolean {
        // Up and out through the top of the picture, back in a second or two later: one shot.
        if (current.any { g -> g !== f && PictureEdge.sameShot(g, f, scale) }) return true
        val start = f.frames[0]
        val fv = velocity(f) ?: return false
        return current.any { g ->
            if (g === f) return@any false
            val gap = start - g.frames.last()
            if (gap !in 1..MAX_LOST_FRAMES) return@any false
            // Along the curve of its last sightings, not a straight line: a shuttle lost at the top of
            // a lift was rising and comes back falling, which is gravity, not a hit.
            val (at, heading) = curveAhead(g, start) ?: return@any false
            val near = hypot(f.u[0] - at.u, f.v[0] - at.v) <= (CONTINUE_GATE_PX + CONTINUE_GATE_PER_FRAME_PX * gap) * scale
            val same = (fv.u * heading.u + fv.v * heading.v) / (hypot(fv.u, fv.v) * hypot(heading.u, heading.v) + 1e-9) >= SAME_DIRECTION
            near && same
        }
    }

    /** Pixels per frame over the first few sightings of a flight. */
    private fun velocity(f: ShuttleTrack): Pixel? {
        if (f.size < 2) return null
        val n = minOf(3, f.size - 1)
        val dt = (f.frames[n] - f.frames[0]).toDouble()
        if (dt <= 0) return null
        return Pixel((f.u[n] - f.u[0]) / dt, (f.v[n] - f.v[0]) / dt)
    }

    /**
     * Where the last few sightings of [g] say the shuttle is at [frame], and which way it is heading
     * there (pixels per frame): a quadratic through them in each picture direction.
     */
    private fun curveAhead(g: ShuttleTrack, frame: Int): Pair<Pixel, Pixel>? {
        val n = minOf(CURVE_POINTS, g.size)
        if (n < 3) return null
        val t0 = g.frames.last()
        val t = DoubleArray(n) { (g.frames[g.size - n + it] - t0).toDouble() }
        val cu = quadratic(t, DoubleArray(n) { g.u[g.size - n + it] }) ?: return null
        val cv = quadratic(t, DoubleArray(n) { g.v[g.size - n + it] }) ?: return null
        val x = (frame - t0).toDouble()
        val at = Pixel(cu[0] + cu[1] * x + cu[2] * x * x, cv[0] + cv[1] * x + cv[2] * x * x)
        val heading = Pixel(cu[1] + 2 * cu[2] * x, cv[1] + 2 * cv[2] * x)
        return at to heading
    }

    /** Least-squares a + b t + c t², or null when the times cannot fix a curve. */
    private fun quadratic(t: DoubleArray, y: DoubleArray): DoubleArray? {
        val m = Array(3) { DoubleArray(3) }
        val r = DoubleArray(3)
        for (i in t.indices) {
            val p = doubleArrayOf(1.0, t[i], t[i] * t[i])
            for (a in 0..2) {
                r[a] += p[a] * y[i]
                for (b in 0..2) m[a][b] += p[a] * p[b]
            }
        }
        return runCatching { solveLinear(m, r) }.getOrNull()
    }

    /**
     * True when most of [f]'s sightings, where the players were seen at about that moment, sat on a
     * player's leg: a yellow shoe or knee sleeve. A real shot can start low by a foot, but it leaves.
     */
    private fun onFeet(f: ShuttleTrack): Boolean {
        val within = maxOf(1, (FEET_LOOK_S * fps).toInt())
        var looked = 0
        var near = 0
        for (i in 0 until f.size) {
            val s = seen.minByOrNull { kotlin.math.abs(it.first - f.frames[i]) }?.takeIf { kotlin.math.abs(it.first - f.frames[i]) <= within }?.second ?: continue
            if (s.players.isEmpty()) continue
            looked++
            if (OnFeet.near(s.players, Pixel(f.u[i], f.v[i]))) near++
        }
        return looked > 0 && near * 2 > looked
    }

    /**
     * Null when the players were seen and nobody's hand was near where the flight began: a yellow
     * shoe, a knee sleeve or a glint on the floor moves like a shuttle, but nobody hit it.
     */
    private fun measure(f: ShuttleTrack, cam: CameraPose?, needHitter: Boolean = true): Shot? {
        val start = f.frames[0]
        val first = Pixel(f.u[0], f.v[0])
        if (onFeet(f)) return null
        val s = seen.minByOrNull { kotlin.math.abs(it.first - start) }?.takeIf { kotlin.math.abs(it.first - start) <= fps / 2 }?.second
        // The sides take turns: within a rally, a hand on the side that did not hit the last shot wins
        // over a nearer one on the side that did, which is usually the far pair seeing the shuttle first.
        val other = lastTeam?.takeIf { start - lastHitFrame <= (RallyCounter.RALLY_GAP_S * fps).toInt() }
        val (hitter, wrist) = s?.let { seen -> other?.let { t -> hitterOf(seen, first, avoid = t) } ?: hitterOf(seen, first) } ?: (null to null)
        // Nobody's hand by where it began, or nobody seen: counted only if it flies as a shuttle does,
        // which a yellow glint, shoe or sleeve does not. Players are missed often (one hidden behind
        // another, a near player cut off by the picture's edge), and every shot they hit still counts.
        if (needHitter && s != null && s.players.isNotEmpty() && hitter == null) return flightOnly(f, cam, start)
        if (needHitter && cam != null && (s == null || s.players.isEmpty())) return flightOnly(f, cam, start)
        hitter?.let { lastTeam = it.team; lastHitFrame = start }
        val bare = Shot(start, hitter?.label, hitter?.team, null, null, null, null, startY = hitter?.floor?.second, startX = hitter?.floor?.first)
        fun none(why: String) = bare.copy(noSpeed = why)
        if (cam == null) return none("no court saved")
        if (s == null) return none("players not seen")
        if (hitter == null || wrist == null) return none("hitter not found")
        if (hitter.floor == null) return none("hitter's feet not seen")
        val hand = hitter.body.points[wrist] ?: return none("racket hand not seen")
        val hit = AnchoredShot.hitPoint(cam, hitter.floor, hand, RacketHands.overhead(hitter.body, wrist)) ?: return none("hit point unclear")
        val early = f.subset(BooleanArray(f.size) { it < MAX_FIT_SIGHTINGS })
        val shot = AnchoredShot.fit(early, cam, hit) ?: return none("too few sightings")
        val per1080 = 1920.0 / cam.width
        // A fit far off its sightings, or faster than any smash, is a wrong hitter or a wrong flight.
        if (shot.rmsPx > MAX_RMS_PX * cam.width / 1920.0) {
            // The hand is read from the player's pose, a picture or two from the hit and through a bent
            // lens: often enough the flight is right and only the start put on it is off. The flight
            // alone, fitted as for a shot nobody was seen hitting, then still gives the speed. Letting
            // the hand point move instead was tried (9 Dec): on a 150 km/h shot it gave 175, the flight
            // alone 141 against a true 145 at its first sighting.
            val alone = flightOnly(f, cam, start)
            val fitPx = shot.rmsPx * per1080
            if (alone?.speedKmh != null) {
                return alone.copy(hitter = hitter.label, team = hitter.team, startY = hitter.floor.second, startX = hitter.floor.first, handFitPx = fitPx, flightFitPx = alone.flightFitPx)
            }
            return none("flight did not fit").copy(handFitPx = fitPx, flightFitPx = lastFlightFitPx, flightWhy = lastFlightWhy)
        }
        if (shot.speedKmh !in MIN_KMH..MAX_KMH) return none("speed out of range")
        if (shot.speedKmh > MOST_KMH) return none("too fast to be right")
        return bare.copy(
            speedKmh = shot.speedKmh, launchDeg = shot.launchDeg, kind = AnchoredShot.kind(shot, sport), landing = shot.landing,
            startZ = shot.hit.z, netClearM = netClear(shot.hit, shot.velocity),
        )
    }

    /**
     * A new flight nobody was seen hitting, measured from its own path: kept when a shuttle's flight
     * fits it (close to its sightings, starting above the floor, on or near the court, at a speed a
     * shot can have); null otherwise, and always without a court.
     */
    private fun flightOnly(f: ShuttleTrack, cam: CameraPose?, start: Int): Shot? {
        lastFlightWhy = "too few sightings"
        if (cam == null || f.size < FlightFit.MIN_FRAMES) return null
        val early = f.subset(BooleanArray(f.size) { it < MAX_FIT_SIGHTINGS })
        lastFlightFitPx = null
        val fl = runCatching { FlightFit.fit(early, cam, vt, shotStarts = true) }.getOrNull() ?: return null
        lastFlightFitPx = fl.rmsPx * 1920.0 / cam.width
        // A path no shuttle's flight fits is a glint, a shoe or a sleeve: a glare-filled picture makes
        // dozens a minute, so it is never shown as a shot.
        lastFlightWhy = "flight did not fit"
        if (fl.rmsPx > MAX_RMS_PX * cam.width / 1920.0) return null
        lastFlightWhy = "starts at the floor"
        if (fl.p0.z <= MIN_START_M) return null
        val p = fl.p0
        lastFlightWhy = "starts off the court"
        if (p.x !in -HIT_MARGIN_M..sport.width + HIT_MARGIN_M || p.y !in -HIT_MARGIN_M..sport.length + HIT_MARGIN_M) return null
        val kmh = fl.firstSpeedKmh
        // Fallen in from above the picture: a shot, but its hit was out of view and the speed here is
        // the fall's, at the end of the flight.
        if (PictureEdge.entersTop(f, scale)) return Shot(start, null, null, null, null, null, fl.landingX to fl.landingY, noSpeed = HIT_UNSEEN, fromFlight = true)
        lastFlightWhy = "speed out of range"
        if (kmh !in MIN_KMH..MOST_KMH) return null
        lastFlightWhy = null
        val launch = Math.toDegrees(kotlin.math.atan2(fl.v0.z, hypot(fl.v0.x, fl.v0.y)))
        // The kind from the same flight: on the wide lens most shots are measured this way (8 Dec replay:
        // 7 of 9), and until 9 Dec every one of them was shown with no kind at all.
        val kind = AnchoredShot.kind(AnchoredShot.Shot(p, fl.v0, fl.rmsPx, fl.landingX to fl.landingY, apexOf(p, fl.v0)), sport)
        return Shot(
            start, null, null, kmh, launch, kind, fl.landingX to fl.landingY, startY = p.y, fromFlight = true, flightFitPx = lastFlightFitPx,
            startZ = p.z, startX = p.x, netClearM = netClear(p, fl.v0),
        )
    }

    /**
     * Height over the net tape where the flight from [p] at [v] reaches the net, as the clip check
     * measures it; null when it comes down before the net. Below nil, the shot went into the net.
     */
    private fun netClear(p: Vec3, v: Vec3): Double? {
        val path = Replay3D.flightPath(p, v, vt) ?: return null
        val ny = sport.netY
        for (j in 0 until path.size - 1) {
            val a = path[j]
            val b = path[j + 1]
            if ((a.y - ny) * (b.y - ny) < 0) {
                val s = (ny - a.y) / (b.y - a.y)
                return a.z + s * (b.z - a.z) - sport.netHeightAtCentreM
            }
        }
        return null
    }

    /** The highest the flight from [p] at [v] climbs before it reaches the floor. */
    private fun apexOf(p: Vec3, v: Vec3): Double {
        val contact = Physics.floorContact(p, v, vt) ?: return p.z
        val ts = DoubleArray(40) { contact.timeS * (it + 1) / 40 }
        return Physics.simulate(p, v, ts, vt).maxOf { it.position.z }.coerceAtLeast(p.z)
    }

    /** The player whose racket hand (or, before it is known, either hand) was nearest where the flight began. */
    private fun hitterOf(s: Seen, first: Pixel, avoid: Team? = null): Pair<NamedPlayer, Int>? {
        var best: Pair<NamedPlayer, Int>? = null
        var bestD = Double.MAX_VALUE
        for (p in s.players) {
            if (avoid != null && p.team == avoid) continue
            val size = RacketHands.bodySize(p.body) ?: continue
            val wrists = s.racket[p.label]?.let { listOf(it) } ?: listOf(Body.LEFT_WRIST, Body.RIGHT_WRIST)
            for (w in wrists) {
                val q = p.body.points[w] ?: continue
                val d = hypot(q.u - first.u, q.v - first.v) / size
                if (d < bestD) { bestD = d; best = p to w }
            }
        }
        // By the first sighting the shuttle has left the racket: a body height covers a fast shot at 30 fps.
        return best?.takeIf { bestD <= MAX_HAND_GAP }
    }

    private companion object {
        const val MAX_FIT_SIGHTINGS = 10

        // A shuttle lost behind a player for up to a fifth of a second at 30 looks a second, picked up
        // within this many pixels (at 1080p) of where it was heading and still going the same way.
        const val MAX_LOST_FRAMES = 6

        // Players are looked for a few times a second; a look this close in time still shows where their feet were.
        const val FEET_LOOK_S = 0.2
        const val CONTINUE_GATE_PX = 40.0
        const val CONTINUE_GATE_PER_FRAME_PX = 15.0
        const val SAME_DIRECTION = 0.8
        const val CURVE_POINTS = 6
        const val MAX_HAND_GAP = 1.2
        const val MAX_RMS_PX = 9.0
        const val HIT_UNSEEN = "hit above the picture"
        const val MIN_KMH = 15.0
        const val MAX_KMH = 450.0

        // A flight fitted as starting lower than this has latched on to something on the floor.
        const val MIN_START_M = 0.25
    }
}
