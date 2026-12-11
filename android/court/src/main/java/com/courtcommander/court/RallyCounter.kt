package com.courtcommander.court

/**
 * Shots per rally, counted live from the shots [LiveShots] reports.
 *
 * Every shot crosses the net once and the two sides take turns, so the count can be kept honest
 * even when a hit is missed: two shots in a row by the same team mean the other team's shot in
 * between was not seen (behind a player, too blurred), and it is counted anyway. A shuttle lost
 * for a moment and picked up again is the same shot, not a new one. A rally ends when no shot has
 * been seen for [RALLY_GAP_S], or at once when the shuttle is seen lying on the floor ([down]).
 *
 * Between rallies the shuttle is picked up and hit back to the server, which looks like a shot. So
 * for [PAUSE_S] after a rally ends nothing is counted, and a new rally counts only once the serve is
 * returned: a lone shot nobody hits back is a pass to the server far more often than an ace.
 */
class RallyCounter(private val fps: Double, private val callDoubleTouch: Boolean = false) {
    data class State(
        /** 1 for the first rally of the session. */
        val number: Int,
        val shots: Int,
        /** Still being played; false once it has ended. */
        val inPlay: Boolean,
        /** Longest finished or current rally so far, in shots. */
        val longest: Int,
        /** Mean shots per finished rally, or null before any has finished. */
        val average: Double?,
        /** Where the rally's last shot was coming down, in court metres, when its flight was fitted. */
        val lastLanding: Pair<Double, Double>? = null,
        /** The team that hit the rally's last shot, when known. */
        val lastHitter: Team? = null,
        /** Court y where this rally's serve was hit, when known: the half it came from says who won the rally before. */
        val serveY: Double? = null,
        /** How far over the net tape the rally's last shot crossed, metres; below nil it went into the net. */
        val lastNetClear: Double? = null,
        /** Court y where the rally's last shot was hit, when known: whose half it came from. */
        val lastStartY: Double? = null,
        /** The team that ended the rally with a fault seen in the shots (a double touch); its opponents won it. */
        val fault: Team? = null,
        /** Shots between rallies taken for the shuttle being passed back, not play: for the log. */
        val passes: Int = 0,
        /** Times two touches on one side were seen, called or not: for the log. */
        val doubleTouches: Int = 0,
        /** Why a serve nobody returned ended the rally (a fault, or an ace); null for any other ending. */
        val serveEnd: String? = null,
        /** For [serveEnd]: the serve was hit from the near half. */
        val serverNear: Boolean? = null,
        /** For [serveEnd]: the server won the rally (an ace); otherwise the serve was a fault. */
        val ace: Boolean = false,
        /** A shot that can be a serve was hit and waits for its return: the next rally may be starting. */
        val serving: Boolean = false,
        /** The last shot counted for a rally (its serve or a shot in it); false for a pass between rallies. */
        val counted: Boolean = false,
        /** How the rally that just ended ended: "gap" or "down"; null while one is on. */
        val endHow: String? = null,
        /** The rally looks over (a quiet spell, the shuttle down) and is waiting out [CONFIRM_S] to be sure. */
        val ending: Boolean = false,
        /** Court x where this rally's serve was hit, when known: which service court it came from. */
        val serveX: Double? = null,
    )

    private var number = 0
    private var shots = 0
    private var inPlay = false
    private var lastFrame = Int.MIN_VALUE / 2
    private var lastTeam: Team? = null
    private var longest = 0
    private var finished = 0
    private var finishedShots = 0
    private val gapFrames = (RALLY_GAP_S * fps).toInt()
    private val pauseFrames = (PAUSE_S * fps).toInt()
    // Far enough back that the first shot is never in a pause, near enough that subtracting it cannot overflow.
    private var endedAt = Int.MIN_VALUE / 2
    // Shots of a rally not yet counted: its serve, until someone returns it.
    private var pending = 0
    private var lastLanding: Pair<Double, Double>? = null
    private var lastHitter: Team? = null
    private var pendingServeY: Double? = null
    private var pendingServeX: Double? = null
    private var serveX: Double? = null
    private var serveY: Double? = null
    private var lastNetClear: Double? = null
    private var lastStartY: Double? = null
    private var fault: Team? = null
    private var passes = 0
    private var doubleTouches = 0
    // The serve of a rally not yet counted, kept to judge it if nobody returns it.
    private var serveShot: LiveShots.Shot? = null
    private var serveEnd: String? = null
    private var serverNear: Boolean? = null
    private var ace = false
    // A rally that looks over, from this frame, and why; it ends for good once [CONFIRM_S] passes with no rally shot.
    private var endingAt: Int? = null
    private var endingHow: String? = null
    private var endHow: String? = null
    private var lastCounted = false
    private val confirmFrames = (CONFIRM_S * fps).toInt()

    /**
     * The half the score says serves next, near or far; null when unknown. An unreturned serve is
     * judged only from that half: from the other, it is the shuttle knocked back after a rally.
     */
    @Volatile var expectedServerNear: Boolean? = null
    private val doubleTouchFrames = (DOUBLE_TOUCH_S * fps).toInt()

    /** Counts one reported shot; returns the new state. */
    fun shot(frame: Int, s: LiveShots.Shot): State {
        lastCounted = false
        // The owner's flow: serve, the rally's shots, its end, the point, passes, the next serve. A rally
        // that looks over is not over while it is still being played: on the 7 Dec replay a fast shot
        // (99 to 278 km/h) came within a few seconds of half the "ends", and the rest of each rally was
        // taken for passes. A fast shot carries it on; anything slower is the pick-up and a pass.
        if (endingAt != null) {
            if (s.continues) return state()
            if ((s.speedKmh ?: 0.0) >= RESUME_KMH) {
                endingAt = null
                endingHow = null
                // Its quiet spell is over: without this the gap check below would start the ending again.
                lastFrame = frame
            } else {
                passes++
                return state()
            }
        }
        close(frame)
        if (s.continues) {
            if (inPlay || pending > 0) {
                if (s.landing != null) lastLanding = s.landing
                if (s.netClearM != null) lastNetClear = s.netClearM
            }
            return state()
        }
        if (!inPlay && frame - endedAt <= pauseFrames) return state()
        if (!inPlay && pending == 0) {
            lastTeam = null
            // Between rallies the shuttle is picked up and passed to the server: none of that is play.
            // Only a shot that can be a serve opens the next rally.
            if (!couldBeServe(s)) {
                passes++
                return state()
            }
            fault = null
            serveEnd = null
            serverNear = null
            ace = false
        }
        // The same team twice running, the first shot never over the net and the second straight after
        // it: two touches on one side, a fault. Otherwise the other side's shot in between was missed.
        // Only counted unless [callDoubleTouch]: on 9 Dec three rallies in four ended this way from one
        // flight split in two at its top (57 degrees up, then 65 down, 0.15 s apart), not two touches.
        val twoTouches = inPlay && s.team != null && s.team == lastTeam && frame - lastFrame <= doubleTouchFrames && stayedOnSide()
        if (twoTouches) doubleTouches++
        if (twoTouches && callDoubleTouch) {
            shots++
            lastFrame = frame
            lastHitter = s.team
            fault = s.team
            end(frame)
            longest = maxOf(longest, shots)
            return state()
        }
        val missed = s.team != null && s.team == lastTeam
        s.team?.let { lastTeam = it }
        lastFrame = frame
        lastLanding = s.landing
        lastHitter = s.team
        lastNetClear = s.netClearM
        lastStartY = s.startY
        if (!inPlay) {
            if (pending == 0) {
                pendingServeY = s.startY
                pendingServeX = s.startX
                serveShot = s
            }
            pending += if (missed) 2 else 1
            lastCounted = true
            if (pending < MIN_SHOTS) return state()
            serveY = pendingServeY
            serveX = pendingServeX
            number++
            shots = pending
            pending = 0
            inPlay = true
        } else {
            shots += if (missed) 2 else 1
            lastCounted = true
        }
        longest = maxOf(longest, shots)
        return state()
    }

    /**
     * Moves time on to [frame]; returns the new state when the rally just ended (no shot for
     * [RALLY_GAP_S]), else null.
     */
    fun tick(frame: Int): State? = if (close(frame)) state() else null

    private fun beginEnding(frame: Int, how: String) {
        endingAt = frame
        endingHow = how
    }

    /** Ends the rally for good once it has looked over for [CONFIRM_S]; true when it just did. */
    private fun finishIfDue(frame: Int): Boolean {
        val at = endingAt ?: return false
        if (frame - at < confirmFrames) return false
        endHow = endingHow
        endingAt = null
        endingHow = null
        end(at)
        return true
    }

    /**
     * The shuttle is lying on the floor at [frame] ([ShuttleDown]), at [landing] in court metres when
     * it could be placed: the rally is over now, not [RALLY_GAP_S] later. Returns the ended rally,
     * or null when none was in play. A serve nobody returned that comes down was the pass to the
     * server, and is forgotten as [close] forgets it.
     */
    fun down(frame: Int, landing: Pair<Double, Double>?): State? {
        if (pending > 0) return if (unreturnedServe(frame, landing)) state() else null
        if (!inPlay) return null
        landing?.let { lastLanding = it }
        // Ends once nothing fast follows for [CONFIRM_S]: [tick] gives it then.
        if (endingAt == null) beginEnding(frame, "down") else endingHow = "down"
        return null
    }

    fun state() = State(
        number, shots, inPlay, longest, if (finished > 0) finishedShots.toDouble() / finished else null, lastLanding, lastHitter, serveY,
        lastNetClear, lastStartY, fault, passes, doubleTouches, serveEnd, serverNear, ace, serving = pending > 0,
        counted = lastCounted, endHow = endHow.takeIf { !inPlay }, ending = endingAt != null, serveX = serveX,
    )

    /**
     * Whether [s] can be a serve: struck from behind a short service line, below the waist, towards the
     * other half. A shot not placed on the court cannot be: a point is only from a serve to the rally's
     * end (the owner's rule), and on 9 Dec such shots among the passes opened a rally that was scored.
     * A landing not known is let through: the serve's return still has to follow.
     */
    private fun couldBeServe(s: LiveShots.Shot): Boolean {
        val net = Sport.BADMINTON.netY
        val y = s.startY ?: return false
        if (kotlin.math.abs(y - net) < SERVE_FROM_NET_M) return false
        if ((s.startZ ?: 0.0) > SERVE_MAX_Z_M) return false
        val land = s.landing ?: return true
        return (land.second < net) != (y < net)
    }

    /**
     * A serve nobody returned. Judged by the rules of service (doubles): struck below the waist, over the
     * net, into the service court diagonally opposite, a shuttle on a line being in. A fault or an ace
     * ends a rally of one shot, and true is returned; one that cannot be judged, or that came from the
     * half not serving, is forgotten as the shuttle passed back to the server, as before these rules.
     */
    private fun unreturnedServe(frame: Int, lies: Pair<Double, Double>?): Boolean {
        val s = serveShot
        val shots = pending
        pending = 0
        serveShot = null
        endedAt = frame
        if (s == null || shots != 1) return false
        val why = judgeServe(s, lies ?: s.landing) ?: return false
        val net = Sport.BADMINTON.netY
        number++
        this.shots = 1
        inPlay = true
        serveY = s.startY
        lastHitter = s.team
        lastLanding = lies ?: s.landing
        lastNetClear = s.netClearM
        lastStartY = s.startY
        serverNear = s.startY!! < net
        ace = why.first
        serveEnd = why.second
        end(frame)
        return true
    }

    /** True and why for an ace, false and why for a fault, null when the serve cannot be judged. */
    private fun judgeServe(s: LiveShots.Shot, landing: Pair<Double, Double>?): Pair<Boolean, String>? {
        val sport = Sport.BADMINTON
        val net = sport.netY
        val y = s.startY ?: return null
        val near = y < net
        expectedServerNear?.let { if (it != near) return null }
        if ((s.netClearM ?: 0.0) < -SERVE_NET_M) return false to "serve into the net"
        if ((s.startZ ?: 0.0) > SERVE_FAULT_Z_M) return false to "served above the waist"
        val (lx, ly) = landing ?: return null
        // The doubles service court: from the short service line to the long one 0.76 m inside the back
        // line, and from the centre line to the outer sideline, diagonally opposite the server.
        val yIn = if (near) ly in net + SHORT_SERVICE_M - LINE_GIVE_M..sport.length - DOUBLES_LONG_SERVICE_M + LINE_GIVE_M
        else ly in DOUBLES_LONG_SERVICE_M - LINE_GIVE_M..net - SHORT_SERVICE_M + LINE_GIVE_M
        val mid = sport.width / 2
        val xIn = when {
            s.startX == null -> lx in -LINE_GIVE_M..sport.width + LINE_GIVE_M
            s.startX > mid -> lx in -LINE_GIVE_M..mid + LINE_GIVE_M
            else -> lx in mid - LINE_GIVE_M..sport.width + LINE_GIVE_M
        }
        return if (yIn && xIn) true to "ace: the serve landed in and was not returned" else false to "serve out of the service court"
    }

    /** The last shot came down on the half it was hit from, without reaching the net: it never went over. */
    private fun stayedOnSide(): Boolean {
        val net = Sport.BADMINTON.netY
        val from = lastStartY ?: return false
        val land = lastLanding ?: return false
        return lastNetClear == null && (from < net) == (land.second < net)
    }

    private fun close(frame: Int): Boolean {
        if (endingAt != null) return finishIfDue(frame)
        if (frame - lastFrame <= gapFrames) return false
        if (pending > 0) return unreturnedServe(frame, null)
        if (!inPlay) return false
        beginEnding(frame, "gap")
        return false
    }

    private fun end(frame: Int) {
        inPlay = false
        endedAt = frame
        finished++
        finishedShots += shots
    }

    companion object {
        /** Longer than the gap between two shots of one rally (a high clear takes about 2 s), shorter than between rallies. */
        const val RALLY_GAP_S = 3.0

        /** A rally that looks over is waited on this long; a rally shot in it means play went on. */
        const val CONFIRM_S = 3.0

        /** As fast as this or faster is play: nobody passes the shuttle back to the server this hard. */
        const val RESUME_KMH = 60.0

        /** Picking the shuttle up and walking back takes this long at least; shots in it are not play. */
        const val PAUSE_S = 3.0

        /** A serve and its return. */
        const val MIN_SHOTS = 2

        /** Two touches on one side come this close together; a shot over the net and back takes longer. */
        const val DOUBLE_TOUCH_S = 1.0

        // The short service line is 1.98 m from the net; a little short of it allows for where the hit is measured.
        const val SERVE_FROM_NET_M = 1.7

        // A serve must be struck below 1.15 m; this allows for how well the hit's height is measured.
        const val SERVE_MAX_Z_M = 1.4

        // Above this a shot taken as a serve was struck too high: the 1.15 m of the laws and some error.
        const val SERVE_FAULT_Z_M = 1.3

        // Below the tape by this much a serve went into the net.
        const val SERVE_NET_M = 0.1

        const val SHORT_SERVICE_M = 1.98
        const val DOUBLES_LONG_SERVICE_M = 0.76

        // A shuttle on a line is in, and the landing is measured to about this: only further out is it out.
        const val LINE_GIVE_M = 0.15
    }
}
