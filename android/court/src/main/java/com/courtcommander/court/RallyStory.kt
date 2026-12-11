package com.courtcommander.court

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sign
import kotlin.math.sqrt

/** What the flight fit says about one shot: off the racket, at the top, and over the net. */
/** A player's place on the court at one moment: their name, team and feet in court metres. */
data class PlacedPlayer(val label: String, val teamA: Boolean, val x: Double, val y: Double)

/** Faster than any shot this app will see: club players top out well under it, and a fit above it has gone wrong. */
const val MOST_KMH = 300.0

/** How far outside the court lines a hit may be and still be believed: a player stretching, or behind the baseline. */
const val HIT_MARGIN_M = 1.5

/**
 * This shot with its speed, angle and kind dropped when they cannot be right: a speed over [MOST_KMH],
 * or a flight that starts well off the court. Both come from a shuttle passing close to the lens,
 * whose size and blur the fit misreads. Where it went and how the rally ended are kept.
 */
fun ShotFacts.trusted(sport: Sport = Sport.BADMINTON): ShotFacts {
    val h = hit
    val why = when {
        (speedKmh ?: 0.0) > MOST_KMH -> "too fast to be right"
        h != null && (h.x !in -HIT_MARGIN_M..sport.width + HIT_MARGIN_M || h.y !in -HIT_MARGIN_M..sport.length + HIT_MARGIN_M) -> "started off the court"
        else -> return this
    }
    return copy(speedKmh = null, launchDeg = null, kind = null, noSpeed = why)
}

data class ShotFacts(
    val startFrame: Int,
    val endFrame: Int,
    /** Speed at the first sighting, which is close to off the racket for a shot seen from the hit. */
    val speedKmh: Double?,
    /** Above level at the first sighting; negative is a shot hit down. */
    val launchDeg: Double?,
    val apexM: Double?,
    /** Height over the tape where the path crosses the net plane; negative is into the net. */
    val netClearanceM: Double?,
    /** Where it was first seen, in court metres: at the racket for a shot followed from the hit. */
    val hit: Vec3? = null,
    /** Where its fitted path meets the floor, seen or not. */
    val landing: Pair<Double, Double>? = null,
    /** Its name, for a shot hit from the near half that fits one; null otherwise. */
    val kind: ShotKind? = null,
    /** Why there is no speed, in a few words for the screen; null when there is one. */
    val noSpeed: String? = null,
    /** Who hit it (P1 to P4), when the players were followed; null when not known. */
    val hitter: String? = null,
    /** Where it was first seen in the picture, pixels: what the hitter is found from. */
    val startPx: Pixel? = null,
    /** Its fitted velocity at [hit], m/s: with [hit], its whole flight can be drawn again ([Replay3D.flightPath]). */
    val velocity: Vec3? = null,
    /** Where each player stood as the shot began, court metres: the court map in a replay. */
    val players: List<PlacedPlayer> = emptyList(),
    /**
     * The hit was out of view (above the picture) and [speedKmh], [launchDeg] and [hit] were worked back
     * to it from the flight that was seen ([Physics.backToHit]): sound physics, but on an assumed racket
     * height, so less sure than a shot seen off the racket.
     */
    val speedEstimated: Boolean = false,
    /** Measured by two phones: the side phone's sightings were fitted with the main phone's ([Flight.sideSeen]). */
    val bothPhones: Boolean = false,
) {
    /** Hit from the far half: measured, but not named. */
    val farSide: Boolean get() = hit != null && hit.y >= Sport.BADMINTON.netY
}

/**
 * How a rally ended. [OWN_SIDE]: touched by a racket and dropped in the toucher's own half, a fault
 * like a miss; told apart from [IN] so the card says what happened.
 */
enum class RallyEnd(val label: String) { IN("IN"), OUT("OUT"), TOO_CLOSE("TOO CLOSE"), NET("NET"), OWN_SIDE("HITTER'S SIDE"), UNSEEN("NOT SEEN") }

/** How the ending was found: seen at rest, carried on to an unseen floor, into the net, or not at all. */
enum class EndSeen { SEEN, PREDICTED, NET, UNSEEN }

/**
 * The story of a rally from its shuttle tracks: every shot fitted in 3D, and how the rally ended.
 *
 * A line call used to need the shuttle seen lying on the floor. Most rallies end with it lost just
 * before, behind a player or in floor glare. Reading the whole rally instead, each shot gets its
 * speed, launch angle, highest point and height over the net from the flight fit, and the last
 * shot says how the rally ended: seen at rest, predicted on to the floor under [HiddenLanding]'s
 * limits, into the net, or not seen. Mirrors courtcmd/rally.py.
 */
data class RallyStory(
    val shots: List<ShotFacts>,
    val end: RallyEnd,
    val seen: EndSeen,
    val call: Call?,
    /** Where the shuttle ended on the floor, court metres; null for a net or an unseen ending. */
    val landing: Pair<Double, Double>? = null,
    /** Court y of the player who touched the shuttle last, near or far half; null when not known. */
    val lastTouchY: Double? = null,
    /** False when its first shot may be mid-rally: shuttle play was seen just before it. */
    val startsRally: Boolean = true,
) {
    val fastestKmh: Double? get() = shots.mapNotNull { it.speedKmh }.maxOrNull()

    /** Who won the rally, with [nearTeam] at the near end; null when the story cannot say. */
    fun winner(nearTeam: Team, sport: Sport = Sport.BADMINTON): Team? = RallyWinner.winner(end, landing?.second, lastTouchY, nearTeam, sport)

    companion object {
        /** Shots closer than this belong to one rally: a rally has a hit at least every second or so. */
        const val RALLY_GAP_S = 1.0

        /** Image turn that marks a hit inside one track, in degrees, as [HiddenLanding] uses. */
        private const val HIT_TURN_DEG = 60.0

        /** A shot fitted worse than this is not described: its numbers would be made up. */
        private const val MAX_RMS_PX = 4.0

        /** Slower than any shot; a shuttle tossed back to the server, or a fit gone wrong. */
        private const val MIN_SPEED_KMH = 10.0

        /** Lower than any racket reaches; the fit's search stops just under this. */
        private const val MIN_HIT_HEIGHT_M = 0.25

        /** Faster than any shuttle ever hit: the fit has gone wrong. */
        private const val MAX_SPEED_KMH = 500.0

        /** A fitted floor contact within this of the last sighting was watched happen. */
        private const val SEEN_TO_FLOOR_S = 0.02

        /** Height of the net tape at the centre; it rises to the post height at the sides. */
        private const val NET_TAPE_M = 1.524

        /**
         * A landing less certain than this is not a call, close or otherwise: the shot is too short
         * or too far away to say where it came down.
         */
        const val MAX_CALL_SIGMA_M = 0.5

        /** Tracks in start order, grouped into rallies; within a rally the track that ends last comes last. */
        fun group(tracks: List<ShuttleTrack>): List<List<ShuttleTrack>> {
            val out = ArrayList<MutableList<ShuttleTrack>>()
            for (t in tracks.sortedBy { it.frames.first() }) {
                val g = out.lastOrNull()
                if (g != null && t.frames.first() - g.maxOf { it.frames.last() } <= RALLY_GAP_S * t.fps) g += t else out += mutableListOf(t)
            }
            return out.map { g -> g.sortedBy { it.frames.last() } }
        }

        fun tell(
            tracks: List<ShuttleTrack>,
            cam: CameraPose,
            mode: Mode,
            vt: Double,
            vtSigma: Double,
            exposureS: Double = 0.0,
            sport: Sport = Sport.BADMINTON,
            /**
             * A second phone's sightings over a shot's span, when two phones film the court: each shot is
             * then fitted with both views. Null for one phone, as ever.
             */
            side: ((ShuttleTrack) -> FlightFit.SideView?)? = null,
        ): RallyStory {
            val shots = ArrayList<ShotFacts>()
            val parts = ArrayList<ShuttleTrack>()
            var lastTrack: ShuttleTrack? = null
            var lastFlight: Flight? = null
            val edge = max(cam.width, cam.height) / 1920.0
            for (t in tracks.sortedBy { it.frames.last() }) {
                for (part in shotsOf(t, stillPx(cam)) { rmsOf(it, cam, vt, exposureS) }) {
                    val (flying, _) = FlightFit.splitAtLanding(part, stillPx(cam))
                    val (flight, why) = fitWithReason(flying, cam, vt, exposureS, side)
                    var shot = describe(part, flight, vt, sport).copy(noSpeed = why)
                    // Fallen in from above the picture: the hit was out of view, and the fit's first speed is the fall's.
                    if (PictureEdge.entersTop(part, edge)) {
                        // The fit's first speed is the fall's; the hit is worked back from it instead.
                        shot = flight?.let { backToHit(shot, it, vt, sport) }
                            ?: shot.copy(speedKmh = null, launchDeg = null, kind = null, noSpeed = HIT_ABOVE)
                    }
                    val rose = parts.lastOrNull()
                    if (rose != null && PictureEdge.sameShot(rose, part, edge)) {
                        // The same shot back in view: the hit and its speed stay with the part that left, the landing comes from this one.
                        shots[shots.lastIndex] = shots.last().copy(endFrame = shot.endFrame, landing = shot.landing ?: shots.last().landing)
                    } else {
                        shots += shot
                    }
                    parts += part
                    lastTrack = part
                    lastFlight = flight
                }
            }
            val track = lastTrack ?: return RallyStory(shots, RallyEnd.UNSEEN, EndSeen.UNSEEN, null)
            val touchY = lastTouchY(shots)

            fun ended(call: Call, landing: Pair<Double, Double>, seen: EndSeen) =
                RallyStory(shots, endOf(call, landing, touchY, sport), seen, call, landing, touchY)

            // Seen at rest on the floor: the flight up to there is fitted on its own and called.
            val (flying, rest) = FlightFit.splitAtLanding(track, stillPx(cam))
            if (rest != null) {
                fitOrNull(flying, cam, vt, exposureS, side)?.let { f ->
                    val call = FlightFit.call(f, flying, mode, sport)
                    if (call.verdict != Verdict.NO_CALL) return ended(call, f.landingX to f.landingY, EndSeen.SEEN)
                }
                // Too little flight to fit, as after a racket touch that drops it dead, but lying
                // still on the floor: where it lies is read straight off the floor.
                restingCall(track, rest, cam, mode, sport)?.let { (call, at) -> return ended(call, at, EndSeen.SEEN) }
            }
            val flight = lastFlight ?: return RallyStory(shots, RallyEnd.UNSEEN, EndSeen.UNSEEN, null, null, touchY)
            // Followed right down to the floor without lying still after: the landing was seen too.
            if (reachesFloorInView(flight, track, vt, exposureS)) {
                val call = FlightFit.call(flight, track, mode, sport)
                if (call.verdict != Verdict.NO_CALL) return ended(call, flight.landingX to flight.landingY, EndSeen.SEEN)
            }
            if (intoNet(flight, track, vt, exposureS, sport)) return RallyStory(shots, RallyEnd.NET, EndSeen.NET, null, null, touchY)

            val hidden = HiddenLanding.predict(track, cam, mode, vt, vtSigma, exposureS, sport)
            if (hidden != null) {
                val c = hidden.flight.landingCov
                if (sqrt(max(c.xx, c.yy)) <= MAX_CALL_SIGMA_M) return ended(hidden.call, hidden.flight.landingX to hidden.flight.landingY, EndSeen.PREDICTED)
            }
            return RallyStory(shots, RallyEnd.UNSEEN, EndSeen.UNSEEN, null, null, touchY)
        }

        const val HIT_ABOVE = "hit above the picture"

        /** Pixels of tap and rest jitter a shuttle lying on the floor is placed within. */
        private const val REST_PX = 2.0

        /**
         * The call for a shuttle lying still at frame [rest], from where it lies on the floor, or null
         * when that point is off the floor's picture. Its uncertainty is what [REST_PX] covers there.
         */
        internal fun restingCall(track: ShuttleTrack, rest: Int, cam: CameraPose, mode: Mode, sport: Sport): Pair<Call, Pair<Double, Double>>? {
            val i = track.frames.indexOf(rest).takeIf { it >= 0 } ?: return null
            val u = track.u[i]
            val v = track.v[i]
            val at = runCatching { cam.imageToFloor(u, v) }.getOrNull() ?: return null
            if (!at.first.isFinite() || !at.second.isFinite()) return null
            val du = runCatching { cam.imageToFloor(u + REST_PX, v) }.getOrNull() ?: return null
            val dv = runCatching { cam.imageToFloor(u, v + REST_PX) }.getOrNull() ?: return null
            val sx = max(abs(du.first - at.first), abs(dv.first - at.first))
            val sy = max(abs(du.second - at.second), abs(dv.second - at.second))
            return classify(at.first, at.second, mode, Covariance2(sx * sx, 0.0, sy * sy), sport = sport) to at
        }

        /**
         * Court y of whoever touched the shuttle last. The last fitted shot says where it was hit from;
         * a shorter last part after it (a touch too brief to fit, which split the track) was played by
         * whoever stood where that shot was coming down.
         */
        private fun lastTouchY(shots: List<ShotFacts>): Double? {
            val k = shots.indexOfLast { it.hit != null }
            if (k < 0) return null
            return if (k == shots.lastIndex) shots[k].hit!!.y else shots[k].landing?.second
        }

        /** Parts of one track between sharp turns in its image motion (hits), each long enough to fit. */
        internal fun splitAtHits(track: ShuttleTrack, k: Int = 3, maxWindow: Int = 12): List<ShuttleTrack> {
            val n = track.size
            val cuts = listOf(0) + Turns.at(track.frames, track.u, track.v, HIT_TURN_DEG, k, maxWindow) + n
            return cuts.zipWithNext().filter { (a, b) -> b - a >= FlightFit.MIN_FRAMES }
                .map { (a, b) -> track.subset(BooleanArray(n) { it in a until b }) }
        }

        /**
         * A whole that fits this much worse than its parts is two shots, however well it fits: a hit
         * changes the flight's speed at once, and one flight can only bend round it.
         */
        private const val SMOOTH_TURN_RATIO = 2.0

        /**
         * Neighbouring [parts] put back together where one shuttle flight explains them both. The top
         * of a high shot coming toward the camera turns sharply in the picture, a hit to [splitAtHits],
         * above all at 30 fps; a real hit leaves a path no single flight fits. [rms] is a fit's error in
         * pixels, or null when nothing fits.
         */
        internal fun joinSmoothTurns(parts: List<ShuttleTrack>, rms: (ShuttleTrack) -> Double?): List<ShuttleTrack> {
            if (parts.size < 2) return parts
            val out = mutableListOf(parts[0])
            for (p in parts.drop(1)) {
                val a = out.last()
                val whole = ShuttleTrack(a.frames + p.frames, a.u + p.u, a.v + p.v, a.fps)
                val r = rms(whole)
                val worstPart = maxOf(rms(a) ?: 0.0, rms(p) ?: 0.0, 1.0)
                if (r != null && r < MAX_RMS_PX && r <= SMOOTH_TURN_RATIO * worstPart) out[out.lastIndex] = whole else out += p
            }
            return out
        }

        /**
         * [t]'s shots: its flight split at hits, with the shuttle lying on the floor after the landing
         * kept on the last shot. Split first, the wobble of a shuttle at rest would pass for hits.
         */
        private fun shotsOf(t: ShuttleTrack, still: Double = 1.0, rms: (ShuttleTrack) -> Double?): List<ShuttleTrack> {
            val (flying, rest) = FlightFit.splitAtLanding(t, still)
            val parts = joinSmoothTurns(splitAtHits(flying), rms)
            if (rest == null || parts.isEmpty()) return parts
            val from = parts.last().frames.first()
            return parts.dropLast(1) + t.subset(BooleanArray(t.size) { t.frames[it] >= from })
        }

        private fun rmsOf(t: ShuttleTrack, cam: CameraPose, vt: Double, exposureS: Double): Double? {
            val (flying, _) = FlightFit.splitAtLanding(t, stillPx(cam))
            if (flying.size < FlightFit.MIN_FRAMES) return null
            return runCatching { FlightFit.fit(flying, cam, vt, exposureS, shotStarts = true).rmsPx }.getOrNull()
        }

        /** Rest threshold in pixels, scaled with the picture as the tracker scales it. */
        private fun stillPx(cam: CameraPose) = max(0.5, max(cam.width, cam.height) / 1920.0)

        private fun fitOrNull(t: ShuttleTrack, cam: CameraPose, vt: Double, exposureS: Double, side: ((ShuttleTrack) -> FlightFit.SideView?)? = null): Flight? =
            fitWithReason(t, cam, vt, exposureS, side).first

        /** The fitted flight, or null and why: a missing speed with its reason is something to put right. */
        private fun fitWithReason(
            t: ShuttleTrack, cam: CameraPose, vt: Double, exposureS: Double, side: ((ShuttleTrack) -> FlightFit.SideView?)? = null,
        ): Pair<Flight?, String?> {
            if (t.size < FlightFit.MIN_FRAMES) return null to "too few sightings"
            val f = runCatching { FlightFit.fitTwoView(t, cam, side?.invoke(t), vt, exposureS) }.getOrNull() ?: return null to "no flight fits"
            // Slower than a hand toss, or started on the floor where the fit's search stops: the fit
            // has latched on to a pick-up or bounced off its limits, and its numbers mean nothing.
            return when {
                f.rmsPx >= MAX_RMS_PX -> null to "flight did not fit"
                f.firstSpeedKmh !in MIN_SPEED_KMH..MAX_SPEED_KMH -> null to "speed out of range"
                f.p0.z <= MIN_HIT_HEIGHT_M -> null to "started on the floor"
                else -> f to null
            }
        }

        private fun describe(part: ShuttleTrack, f: Flight?, vt: Double, sport: Sport): ShotFacts {
            val start = part.frames.first()
            val end = part.frames.last()
            val first = Pixel(part.u.first(), part.v.first())
            if (f == null) return ShotFacts(start, end, null, null, null, null, startPx = first)
            val launch = Math.toDegrees(atan2(f.v0.z, hypot(f.v0.x, f.v0.y)))
            val path = Replay3D.flightPath(f.p0, f.v0, vt)
            val apex = path?.maxOfOrNull { it.z }
            val net = path?.let { netCrossing(it, sport) }?.let { it.z - NET_TAPE_M }
            val landing = f.landingX to f.landingY
            val kind = apex?.let { ShotKind.of(f.p0, landing, f.firstSpeedKmh, launch, it, sport) }
            return ShotFacts(start, end, f.firstSpeedKmh, launch, apex, net, f.p0, landing, kind, startPx = first, velocity = f.v0, bothPhones = f.sideSeen).trusted(sport)
        }

        /**
         * [shot] fallen in from above the picture, told from its hit: the seen flight run back to where it
         * was struck. Null when it cannot be (a path no shuttle could have flown, or one with no believable
         * hit in or near the court), and the shot then keeps no speed.
         */
        private fun backToHit(shot: ShotFacts, f: Flight, vt: Double, sport: Sport): ShotFacts? {
            val hit = Physics.backToHitAtRacket(f.p0, f.v0, vt, sport) ?: return null
            val v = hit.velocity
            val kmh = v.norm() * 3.6
            if (kmh !in MIN_BACK_KMH..MAX_BACK_KMH) return null
            val launch = Math.toDegrees(atan2(v.z, hypot(v.x, v.y)))
            val path = Replay3D.flightPath(hit.position, v, vt)
            val apex = path?.maxOfOrNull { it.z }
            val net = path?.let { netCrossing(it, sport) }?.let { it.z - NET_TAPE_M }
            val landing = f.landingX to f.landingY
            val kind = apex?.let { ShotKind.of(hit.position, landing, kmh, launch, it, sport) }
            return shot.copy(
                speedKmh = kmh, launchDeg = launch, apexM = apex ?: shot.apexM, netClearanceM = net ?: shot.netClearanceM,
                hit = hit.position, kind = kind, noSpeed = null, velocity = v, speedEstimated = true,
            )
        }

        // Speeds a hit worked back from the fall must lie between: a soft lift to past a pro smash.
        private const val MIN_BACK_KMH = 15.0
        private const val MAX_BACK_KMH = 420.0

        /** Where a path first crosses the net plane, or null if it stays on one side. */
        private fun netCrossing(path: List<Vec3>, sport: Sport): Vec3? {
            val ny = sport.netY
            for (j in 0 until path.size - 1) {
                val a = path[j]
                val b = path[j + 1]
                if (sign(a.y - ny) * sign(b.y - ny) < 0) {
                    val s = (ny - a.y) / (b.y - a.y)
                    return Vec3(a.x + s * (b.x - a.x), ny, a.z + s * (b.z - a.z))
                }
            }
            return null
        }

        private fun reachesFloorInView(f: Flight, track: ShuttleTrack, vt: Double, exposureS: Double): Boolean {
            val tLast = (track.frames.last() - track.frames.first()) / track.fps + exposureS / 2
            val contact = Physics.floorContact(f.p0, f.v0, vt) ?: return false
            return contact.timeS <= tLast + SEEN_TO_FLOOR_S
        }

        /** The path after the last sighting meets the net plane below the tape, over the court. */
        private fun intoNet(f: Flight, track: ShuttleTrack, vt: Double, exposureS: Double, sport: Sport): Boolean {
            val tLast = (track.frames.last() - track.frames.first()) / track.fps + exposureS / 2
            val contact = Physics.floorContact(f.p0, f.v0, vt) ?: return false
            if (contact.timeS <= tLast) return false
            val ts = DoubleArray(60) { tLast + (contact.timeS - tLast) * it / 59 }
            val after = Physics.simulate(f.p0, f.v0, ts, vt).map { it.position }
            val cross = netCrossing(after, sport) ?: return false
            return cross.z < NET_TAPE_M && cross.x in -0.5..sport.width + 0.5
        }

        private fun endOf(call: Call, landing: Pair<Double, Double>, touchY: Double?, sport: Sport) = when (call.verdict) {
            // In the court, but in the half of the player who touched it last: they dropped it.
            Verdict.IN -> if (touchY != null && (touchY < sport.netY) == (landing.second < sport.netY)) RallyEnd.OWN_SIDE else RallyEnd.IN
            Verdict.OUT -> RallyEnd.OUT
            else -> RallyEnd.TOO_CLOSE
        }
    }
}
