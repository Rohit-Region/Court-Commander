package com.courtcommander.app

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.PixelCopy
import com.courtcommander.court.Body
import com.courtcommander.court.CameraPose
import com.courtcommander.court.PlayerNames
import com.courtcommander.court.RacketHands
import com.courtcommander.court.Team
import com.courtcommander.court.Pixel
import com.courtcommander.court.LiveShots
import com.courtcommander.court.RallyCounter
import com.courtcommander.court.StillSpots
import com.courtcommander.court.PlayerNamer
import com.courtcommander.court.PlayerHold
import com.courtcommander.court.NamedPlayer
import androidx.compose.ui.geometry.Offset
import com.courtcommander.court.YellowShuttleDetector
import com.courtcommander.court.CourtArea
import com.courtcommander.court.LineMatch
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Finds the players in the live preview: a person detector puts a box round everyone, then the
 * body-pose model reads each box on its own. One pass over the whole picture misses far players,
 * who are only about 100 pixels tall; cut out on their own they are found as well as near ones.
 *
 * Runs on its own thread on a copy of the preview (the 240 fps session has no spare output). The
 * shuttle is looked for in every picture; the players a few times a second on a second thread, so
 * the person finder, the heaviest work here, never holds up a look at the shuttle.
 */
internal object PlayerTracker {
    private const val TAG = "PlayerTracker"
    private const val LONG_SIDE = 1280

    /** What the court and score say right now; set by the Play screen. */
    class Court(val cam: CameraPose?, val nearTeam: Team, val doubles: Boolean, val width: Int, val height: Int, val turnDegrees: Int = 0)

    @Volatile var court: Court? = null

    /** A match is being filmed in automatic mode; set by the Play screen. Tracking also runs while the display watches. */
    @Volatile var watching = false
    // When the loop last went round, for the watchdog.
    @Volatile private var loopAt = 0L

    /** A fitting court is saved; set by the Play screen and passed on to the display. */
    @Volatile var courtReady = false
    @Volatile private var running = false
    @Volatile private var listener: ((List<ShownPlayer>) -> Unit)? = null
    @Volatile private var shotListener: ((ShotLine) -> Unit)? = null
    @Volatile private var shuttleListener: ((ShuttleMark?) -> Unit)? = null
    @Volatile private var rallyListener: ((RallyLine) -> Unit)? = null
    @Volatile private var wonListener: ((RallyWon) -> Unit)? = null
    @Volatile private var serveListener: ((RallyServe) -> Unit)? = null
    @Volatile private var mapListener: ((CourtMapState) -> Unit)? = null

    // A predicted landing stays on screen this long: long enough to see where the shot went.
    private const val LANDING_SHOWN_MS = 1_500L

    // The shuttle is looked for this often; followed at 30 a second it was found as well as at 240.
    private const val LOOKS_PER_S = 30

    // A shuttle resting this far outside the court lines, in metres, is in a hand, not on the floor.
    private const val LIES_OFF_COURT_M = 1.0
    // The short service line is 1.98 m from the net; a little short of it allows for where the hit is measured.
    private const val SERVE_FROM_NET_M = 1.7
    // Below the tape by this much the flight went into the net; nearer, the fit cannot tell a net cord from a skim over.
    private const val INTO_NET_M = 0.1

    // A shuttle about a metre from the lens, in a 1280 x 720 copy; the court limit is the detector's own.
    private const val HOME_MAX_AREA = 4_000
    private const val COURT_MAX_AREA_1080 = 400

    // The shuttle is searched for over the court and this far round it, up to this height, as the
    // line checks do: the lens rim, roof lights and benches hold glare but never a shot in play.
    private const val SHUTTLE_MARGIN_M = 1.5
    private const val SHUTTLE_HEIGHT_M = 9.0

    // Reading the preview copy: tried both ways this many times, half a second apart, then the way
    // whose white lines sit on the saved court by at least this much more brightness is kept.
    private const val COPY_TRIES = 8
    private const val COPY_TRY_FRAMES = 15
    private const val COPY_MARGIN = 3.0
    private const val COPY_MIN_CONTRAST = 5.0

    // Uptime of the last picture a shuttle flight was being followed in, and since when pictures have
    // been looked at on a saved court with no break of over a second; the calls read both.
    @Volatile private var flightSeenAt = 0L
    @Volatile private var finderRef: PoseFinder? = null
    @Volatile private var trackingSince = Long.MAX_VALUE
    private const val TRACKING_BREAK_MS = 1_000L
    private const val BREAK_LOG_MS = 60_000L
    private const val RECENT_MS = 3_000L
    // Nobody found for this long while watching: shots stop counting, and the screen says why.
    const val PLAYERS_LOST_MS = 5_000L

    /**
     * True when live tracking watched the whole time since [from] (uptime) and followed no shuttle
     * flight in it: nothing to call there, so the 240 fps check can be skipped. Any doubt (tracking
     * paused for heat, no court, a break in the looks) says false, and the piece is checked.
     */
    fun quietSince(from: Long): Boolean = running && flightsFollowed >= PROVEN_FLIGHTS && trackingSince <= from && flightSeenAt < from

    // Shots live tracking has reported since it started. Until it has followed a few, a quiet piece may
    // only mean it cannot see this shuttle (a new hall, odd light), and nothing is skipped on its word.
    @Volatile private var flightsFollowed = 0
    private const val PROVEN_FLIGHTS = 5

    /** Set while the ready check is open: the tracker looks before watching starts, so it can say what it sees. */
    @Volatile var checking = false

    // When players were last found, and how many; read by the ready check and the not-seen warning.
    @Volatile private var playersSeenAt = 0L
    // When the last look picture was saved, and how often one is.
    private var snapAt = 0L
    private const val SNAP_MS = 30_000L
    @Volatile var playersFound = 0
        private set
    /** People the finder saw at the last look before the court as drawn left any out; see [PoseFinder.lastPeople]. */
    @Volatile var peopleSeen = 0
        private set
    // The best of each over the last few seconds: one look misses someone often, and a check that
    // flickers between found and not found says nothing.
    @Volatile private var playersBestAt = 0L
    @Volatile private var playersBest = 0
    @Volatile private var peopleBestAt = 0L
    @Volatile private var peopleBest = 0

    /** The most players named in one look over the last [ms]. */
    fun playersLately(ms: Long = RECENT_MS): Int = if (SystemClock.uptimeMillis() - playersBestAt <= ms) playersBest else playersFound

    /** The most people seen in one look over the last [ms], named or not. */
    /** The court as drawn hid the players from the finder, which now searches the whole picture; see [PoseFinder.courtMisleads]. */
    fun courtMisleads(): Boolean = finderRef?.courtMisleads == true

    fun peopleLately(ms: Long = RECENT_MS): Int = if (SystemClock.uptimeMillis() - peopleBestAt <= ms) peopleBest else peopleSeen
    @Volatile private var lostLogged = false

    /** How long no player has been found while looking on a saved court, ms; null when not looking. */
    fun playersMissingMs(): Long? =
        if (running && trackingSince != Long.MAX_VALUE) SystemClock.uptimeMillis() - maxOf(playersSeenAt, trackingSince) else null

    // When each rally the live tracker closed had its last flight (uptime), newest last; a few minutes' worth.
    private val rallyEnds = java.util.concurrent.ConcurrentLinkedDeque<Long>()

    /** True when live tracking closed a rally whose last flight fell in [from]..[to], whatever else is known. */
    fun rallyEndedIn(from: Long, to: Long): Boolean = rallyEnds.any { it in from..to }

    /**
     * For a long session: true when live tracking was proven and watching for all of [from]..[to] and
     * closed no rally whose last flight fell in it, so the piece holds no landing worth a full check.
     * Any doubt says false.
     */
    fun noRallyEndedIn(from: Long, to: Long): Boolean =
        running && flightsFollowed >= PROVEN_FLIGHTS && trackingSince <= from && endsLately(rallyEnds.peekLast(), from) && rallyEnds.none { it in from..to }

    /** True when a shuttle flight was followed at or after [since] (uptime). */
    fun flightSince(since: Long): Boolean = flightSeenAt >= since

    /** The players' places on the court and the latest landings, for the court map; empty without a court. */
    @Volatile private var landings: List<MapLanding> = emptyList()

    /** A called landing for the court map, the newest last; a few are kept. */
    fun markLanding(x: Double, y: Double, label: String) {
        landings = (landings + MapLanding(x, y, label)).takeLast(MapWire.LANDINGS_KEPT)
    }

    fun clearLandings() { landings = emptyList() }

    /** Why tracking is not running, for the screen; null while it works. */
    @Volatile var problem: String? = null
        private set

    fun start(
        context: Context,
        onPlayers: (List<ShownPlayer>) -> Unit,
        onShot: (ShotLine) -> Unit = {},
        onShuttle: (ShuttleMark?) -> Unit = {},
        onRally: (RallyLine) -> Unit = {},
        onMap: (CourtMapState) -> Unit = {},
        onWon: (RallyWon) -> Unit = {},
        onServe: (RallyServe) -> Unit = {},
    ) {
        mapListener = onMap
        wonListener = onWon
        serveListener = onServe
        listener = onPlayers
        shotListener = onShot
        shuttleListener = onShuttle
        rallyListener = onRally
        if (running) return
        running = true
        val app = context.applicationContext
        val looper = thread(name = TAG, isDaemon = true) {
            // One bad picture must not blind the rest of a match: on the 7 Dec replay the loop died
            // twice mid-match, its error only in the system log, and every rally after it was missed.
            // It is logged where the session's other events are, and the loop starts again.
            var crashes = 0
            while (running) {
                val failed = runCatching { loop(app) }.exceptionOrNull() ?: break
                crashes++
                Log.w(TAG, "crashed", failed)
                val at = failed.stackTrace.take(12).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
                SessionLog.event("tracker_crash", "n" to crashes, "error" to "${failed.javaClass.simpleName}: ${failed.message}", "at" to at)
                if (crashes > MAX_RESTARTS) {
                    problem = "Player tracking stopped: ${failed.message}"
                    break
                }
                Thread.sleep(RESTART_MS)
            }
            running = false
        }
        // A loop that stops moving says nothing by itself (9 and 10 Dec replays: tracking went silent
        // mid-match, no error). Where it is stuck, from its own stack, is the one clue worth having.
        thread(name = "$TAG-watch", isDaemon = true) {
            var told = 0L
            while (running) {
                Thread.sleep(STUCK_CHECK_MS)
                val at = loopAt
                val now = SystemClock.uptimeMillis()
                if (watching && at > 0 && now - at > STUCK_MS && at != told) {
                    told = at
                    val stack = looper.stackTrace.take(18).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
                    SessionLog.event("tracker_stuck", "secs" to (now - at) / 1000, "state" to looper.state, "at" to stack)
                }
            }
        }
    }

    fun stop() {
        running = false
        listener = null
        shotListener = null
        shuttleListener = null
        rallyListener = null
        wonListener = null
        serveListener = null
        mapListener = null
    }

    private fun loop(context: Context) {
        val finder = PoseFinder(context)
        finderRef = finder
        val power = context.getSystemService(PowerManager::class.java)
        val copier = HandlerThread("PlayerCopy").apply { start() }
        val handler = Handler(copier.looper)
        // Players are found on their own thread, on their own copy of the picture; what they found comes
        // back with the picture's frame number for the shot follower, which only this thread touches.
        val playerWorker = Executors.newSingleThreadExecutor { r -> Thread(r, "PlayerFinder").apply { isDaemon = true } }
        var breaks = 0
        var longestBreak = 0L
        var breaksLoggedAt = 0L
        val playerBusy = AtomicBoolean(false)
        val lookTimes = LookTimes()
        val seenQueue = ConcurrentLinkedQueue<Pair<Int, LiveShots.Seen>>()
        // Set when a new court starts the names again; the player thread acts on it before its next look.
        val freshNames = AtomicBoolean(true)
        // The rally in play, for the movement log written on the player thread.
        var rallyInPlay: Int? = null
        var playerBitmap: Bitmap? = null
        // Whether the preview copy comes out already turned upright or as the camera wrote it (phones
        // differ); null until the court lines have said which. Raw copies are turned here.
        var copyRaw: Boolean? = null
        var copyAsIs = 0.0
        var copyTurned = 0.0
        var copyTries = 0
        var rawBitmap: Bitmap? = null
        var altBitmap: Bitmap? = null
        var bitmap: Bitmap? = null
        var planes: Planes? = null
        var shots: LiveShots? = null
        var shuttle: YellowShuttleDetector? = null
        var shotsFor: Court? = null
        // The hall's learning grows as calls run; when it has learned more, the follower starts afresh with it.
        var learnedFor = -1
        var still: StillSpots? = null
        var down: com.courtcommander.court.ShuttleDown? = null
        val t0 = SystemClock.uptimeMillis()
        var lastFrame = -1
        var playersAt = 0L
        var lookedAt = 0L
        var landing: Offset? = null
        var landingAt = 0L
        var markShown = false
        // Kept for the whole session: a new court or a turned phone does not start the count again.
        val rally = RallyCounter(LOOKS_PER_S.toDouble())
        var rallyStarted = 0
        // The rally a fault already ended, so it is not ended twice.
        var faultEnded = 0
        fun sendRally(r: RallyCounter.State) {
            val line = RallyLine.of(r)
            rallyListener?.invoke(line)
            LiveVideo.sendData(RallyLine.encode(line))
        }
        problem = null
        var idleWhy: String? = null
        var beatAt = 0L
        try {
            while (running) {
                val started = SystemClock.uptimeMillis()
                loopAt = started
                val thermal = power.currentThermalStatus
                val view = LiveVideo.previewView()
                val c = court
                // Nobody would see or use what is found: Play open during setup, no display connected.
                val wanted = watching || checking || LiveVideo.hasViewer()
                if (!wanted || view == null || c == null || !view.holder.surface.isValid || thermal >= PowerManager.THERMAL_STATUS_CRITICAL) {
                    // Logged once per stop: on 9 Dec tracking went silent mid-replay with nothing in the log to say why.
                    val why = when {
                        !wanted -> "not_wanted"
                        view == null -> "no_preview"
                        c == null -> "no_court"
                        !view.holder.surface.isValid -> "preview_surface_gone"
                        else -> "too_hot"
                    }
                    if (why != idleWhy) { SessionLog.event("tracker_idle", "why" to why, "watching" to watching); idleWhy = why }
                    trackingSince = Long.MAX_VALUE
                    Thread.sleep(if (thermal >= PowerManager.THERMAL_STATUS_CRITICAL) 2_000 else 300)
                    continue
                }
                if (idleWhy != null) { SessionLog.event("tracker_resumed", "was" to idleWhy); idleWhy = null }
                val (w, h) = LiveVideo.size(c.width, c.height)
                val bmp = bitmap?.takeIf { it.width == w && it.height == h } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bitmap?.recycle(); bitmap = it }
                // A new court or a turned phone starts the shot follower afresh: old chains are in the old picture.
                val newCourt = shotsFor?.let { it.width != c.width || it.height != c.height || it.cam !== c.cam } != false
                // On a saved court the empty court names the hall, as it does for calls: the phone may have
                // just started, with no call yet to have said which hall this is.
                if (newCourt && c.cam != null) CourtSnapshot.loadBackground(context)?.let { HallLearning.useHall(com.courtcommander.court.HallPrint.of(it)) }
                if (newCourt || (c.cam != null && HallLearning.flightsLearned() != learnedFor)) {
                    learnedFor = HallLearning.flightsLearned()
                    // The shuttle's yellow under this hall's lights, and the flight score refit from the
                    // answers given here: shoes, shirts and glare this hall showed are turned away live too.
                    shots = LiveShots(
                        LOOKS_PER_S.toDouble(), c.width, model = if (c.cam == null) com.courtcommander.court.FlightModel.BASE else HallLearning.model,
                        vt = ShuttleType.measured(context) ?: ShuttleType.load(context).terminalVelocity,
                    )
                    // With no court saved the phone is being tried out at home, where the shuttle is a metre or
                    // two away and far bigger in the picture than across a court ever is. On court the limit
                    // stays tight, so yellow shirts and bags are never taken for a shuttle.
                    shuttle = if (c.cam == null) YellowShuttleDetector(w, h, HOME_MAX_AREA * w * h / (1280 * 720)) else YellowShuttleDetector(w, h, limits = HallLearning.limits())
                    c.cam?.let { cam ->
                        val k = w.toDouble() / c.width
                        shuttle!!.searchOnly(CourtArea.box(cam, SHUTTLE_MARGIN_M, SHUTTLE_HEIGHT_M)?.let { b ->
                            CourtArea.Box((b.x0 * k).toInt(), (b.y0 * k).toInt(), kotlin.math.ceil(b.x1 * k).toInt().coerceAtMost(w), kotlin.math.ceil(b.y1 * k).toInt().coerceAtMost(h))
                        })
                    }
                    if (newCourt) {
                        planes = Planes(w, h)
                        still = StillSpots(c.width, c.height, LOOKS_PER_S.toDouble())
                        down = com.courtcommander.court.ShuttleDown(LOOKS_PER_S.toDouble(), c.width)
                        // A new court means new places, so names and the hands learned for them start again.
                        freshNames.set(true)
                        copyRaw = if (c.cam == null || c.turnDegrees == 0) false else null
                        copyAsIs = 0.0; copyTurned = 0.0; copyTries = 0
                        shotsFor = c
                    }
                }
                // Pictures sit on a steady grid of frame numbers, so a slow copy leaves a gap, not a squeezed path.
                val frame = ((started - t0) * LOOKS_PER_S / 1000).toInt()
                val (rw, rh) = if (c.turnDegrees % 180 != 0) h to w else w to h
                fun raw(): Bitmap = rawBitmap?.takeIf { it.width == rw && it.height == rh } ?: Bitmap.createBitmap(rw, rh, Bitmap.Config.ARGB_8888).also { rawBitmap?.recycle(); rawBitmap = it }
                val copied = frame > lastFrame && if (copyRaw == true) copy(view, raw(), handler).also { if (it) turnInto(raw(), bmp, c.turnDegrees) } else copy(view, bmp, handler)
                if (copied) {
                    lastFrame = frame
                    val cam = c.cam
                    if (copyRaw == null && cam != null && frame % COPY_TRY_FRAMES == 0 && copy(view, raw(), handler)) {
                        val alt = altBitmap?.takeIf { it.width == w && it.height == h } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { altBitmap?.recycle(); altBitmap = it }
                        turnInto(raw(), alt, c.turnDegrees)
                        val k = c.width.toDouble() / w
                        copyAsIs += LineMatch.contrast(w, h, cam, k, { x, y -> lumaOf(bmp.getPixel(x, y)) })
                        copyTurned += LineMatch.contrast(w, h, cam, k, { x, y -> lumaOf(alt.getPixel(x, y)) })
                        if (++copyTries >= COPY_TRIES) {
                            val a = copyAsIs / copyTries
                            val b = copyTurned / copyTries
                            copyRaw = b >= COPY_MIN_CONTRAST && b > a + COPY_MARGIN
                            SessionLog.event("preview_copy", "turned_here" to copyRaw, "as_is" to "%.1f".format(a), "turned" to "%.1f".format(b), "degrees" to c.turnDegrees)
                            // One picture of each reading, to see afterwards what the person finder was given.
                            runCatching {
                                val d = java.io.File(context.filesDir, "debug").apply { mkdirs() }
                                java.io.File(d, "copy_as_is.jpg").outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 80, it) }
                                java.io.File(d, "copy_turned.jpg").outputStream().use { alt.compress(Bitmap.CompressFormat.JPEG, 80, it) }
                            }
                            if (copyRaw == true) turnInto(raw(), bmp, c.turnDegrees)
                        }
                    }
                    // A pause past the break restarts "watching since", which stops pieces being skipped;
                    // counted and logged once a minute, to see how often a hot, busy phone stalls here.
                    if (trackingSince != Long.MAX_VALUE && started - lookedAt > TRACKING_BREAK_MS) {
                        breaks++
                        longestBreak = maxOf(longestBreak, started - lookedAt)
                    }
                    if (breaks > 0 && started - breaksLoggedAt >= BREAK_LOG_MS) {
                        SessionLog.event("tracking_breaks", "count" to breaks, "longest_s" to longestBreak / 1000.0)
                        breaks = 0
                        longestBreak = 0L
                        breaksLoggedAt = started
                    }
                    when {
                        c.cam == null || newCourt -> trackingSince = Long.MAX_VALUE
                        trackingSince == Long.MAX_VALUE || started - lookedAt > TRACKING_BREAK_MS -> trackingSince = started
                    }
                    lookedAt = started
                    LiveVideo.feed(bmp)
                    val scale = c.width.toDouble() / w
                    if (started - playersAt >= gapFor(thermal) && playerBusy.compareAndSet(false, true)) {
                        playersAt = started
                        val pb = playerBitmap?.takeIf { it.width == w && it.height == h } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { playerBitmap = it }
                        android.graphics.Canvas(pb).drawBitmap(bmp, 0f, 0f, null)
                        val lookFrame = frame
                        val inPlay = rallyInPlay
                        playerWorker.execute {
                            try {
                                val t0 = System.nanoTime()
                                val seen = findPlayers(context, finder, pb, scale, c, started, inPlay, freshNames, gapFor(thermal))
                                lookTimes.add((System.nanoTime() - t0) / 1_000_000, seen.players.size, gapFor(thermal), finder.lastPeople)
                                seenQueue.add(lookFrame to seen)
                            } catch (e: Exception) {
                                Log.w(TAG, "player look failed", e)
                            } finally {
                                playerBusy.set(false)
                            }
                        }
                    }
                    while (true) {
                        val (f, seen) = seenQueue.poll() ?: break
                        shots!!.players(f, seen)
                    }
                    val pl = planes!!.from(bmp)
                    // Into the court camera's pixels, area too. A close shuttle at home is scored as a
                    // court-sized one: the flight score was learned from court clips, where a big spot is a shirt.
                    val courtMax = (COURT_MAX_AREA_1080 * c.width * c.height / (1920.0 * 1080.0)).toInt()
                    val cands = shuttle!!.detect(pl.luma, pl.blue, pl.red).map {
                        val area = (it.area * scale * scale).toInt()
                        it.copy(u = it.u * scale, v = it.v * scale, area = if (c.cam == null) area.coerceAtMost(courtMax) else area)
                    }
                    fun rallyEnded(r: RallyCounter.State, how: String) {
                        rallyEnds.addLast(flightSeenAt)
                        while (rallyEnds.size > 64) rallyEnds.pollFirst()
                        sendRally(r)
                        val mode = if (c.doubles) com.courtcommander.court.Mode.DOUBLES else com.courtcommander.court.Mode.SINGLES
                        val land = r.lastLanding?.takeIf { com.courtcommander.court.RallyWinner.plausible(it, mode) }
                        val net = com.courtcommander.court.Sport.BADMINTON.netY
                        // Who hit the last shot: seen, or the team on the half it was hit from.
                        val hitter = r.lastHitter ?: r.lastStartY?.let { y -> if (y < net) c.nearTeam else c.nearTeam.other }
                        // Into the net: its flight crossed the net line below the tape. Its landing, read from the
                        // flight as though the net were not there, would give the rally to the wrong side.
                        val intoNet = r.fault == null && (r.lastNetClear ?: 0.0) < -INTO_NET_M && hitter != null
                        // An unreturned serve judged by the rules of service: an ace to the server, a fault to the receivers.
                        val server = r.serverNear?.let { if (it) c.nearTeam else c.nearTeam.other }
                        val team = when {
                            r.serveEnd != null && server != null -> if (r.ace) server else server.other
                            r.fault != null -> r.fault!!.other
                            intoNet -> hitter!!.other
                            else -> land?.let { com.courtcommander.court.RallyWinner.fromLive(it, r.lastHitter, mode, c.nearTeam) }
                        }
                        val end = when { r.serveEnd != null -> if (r.ace) "ace" else "serve_fault"; r.fault != null -> "double_touch"; intoNet -> "net"; else -> how }
                        SessionLog.event(
                            "rally_end", "n" to r.number, "shots" to r.shots, "landing" to land?.let { "%.2f,%.2f".format(it.first, it.second) }, "hitter" to hitter,
                            "winner" to team, "how" to end, "net_clear" to r.lastNetClear?.let { "%.2f".format(it) }, "passes" to r.passes, "double_touches" to r.doubleTouches,
                        )
                        when {
                            r.serveEnd != null && team != null -> wonListener?.invoke(RallyWon(r.number, team, land, why = r.serveEnd))
                            r.fault != null || intoNet -> wonListener?.invoke(RallyWon(r.number, team!!, land, why = if (intoNet) "into the net" else "two touches on one side"))
                            land != null -> wonListener?.invoke(
                                if (team != null) RallyWon(r.number, team, land)
                                else RallyWon(r.number, com.courtcommander.court.RallyWinner.guessLive(land, c.nearTeam), land, guessed = true),
                            )
                            // Where it came down was not seen (mist, a player in the way): the side that
                            // hit last most often won, as their shot was not returned. A guess, open to a
                            // tap; a rally left unscored stalls the match, which is worse.
                            hitter != null -> wonListener?.invoke(RallyWon(r.number, hitter, null, guessed = true))
                        }
                    }
                    // The half the score says serves, so an unreturned serve is judged only from there.
                    rally.expectedServerNear = Scoreboard.state.server.let { t -> t == Scoreboard.nearTeamNow() }
                    rally.tick(frame)?.let { rallyEnded(it, it.endHow ?: "gap") }
                    // About once a second, so a display that connects late hears it soon.
                    if (frame % LOOKS_PER_S == 0) LiveVideo.sendData(CourtStatus.encode(courtReady))
                    rallyInPlay = rally.state().takeIf { it.inPlay }?.number
                    val newShots = shots!!.add(frame, still!!.keep(cands), c.cam)
                    // Every spot, still ones too: a shuttle lying where its flight came down ends the rally now.
                    down!!.add(frame, cands, shots!!.latest())?.let { p ->
                        // Where it lies is where it landed, unless that is nowhere near the court: then it
                        // was caught in a hand, above the floor, and the flight's own landing is better.
                        val lies = c.cam?.imageToFloor(p.u, p.v)?.takeIf { (x, y) ->
                            val sport = com.courtcommander.court.Sport.BADMINTON
                            x in -LIES_OFF_COURT_M..sport.width + LIES_OFF_COURT_M && y in -LIES_OFF_COURT_M..sport.length + LIES_OFF_COURT_M
                        }
                        SessionLog.event("shuttle_down", "lies" to lies?.let { "%.2f,%.2f".format(it.first, it.second) }, "in_play" to rally.state().inPlay)
                        rally.down(frame, lies)?.let { rallyEnded(it, "down") }
                    }
                    for (shot in newShots) {
                        // Every shot the screens show, with its speed or why there is none, to see afterwards how many got one.
                        SessionLog.event(
                            "live_shot", "kmh" to shot.speedKmh?.let { Math.round(it) }, "why" to shot.noSpeed, "hitter" to shot.hitter,
                            "hand_fit_px" to shot.handFitPx?.let { "%.1f".format(it) }, "flight_fit_px" to shot.flightFitPx?.let { "%.1f".format(it) }, "flight_why" to shot.flightWhy,
                            "kind" to shot.kind, "deg" to shot.launchDeg?.let { Math.round(it) }, "team" to shot.team,
                            "flight_only" to shot.fromFlight, "continues" to shot.continues,
                        )
                        flightsFollowed++
                        val r = rally.shot(frame, shot)
                        sendRally(r)
                        // Two touches on one side end the rally at once.
                        if (r.fault != null && !r.inPlay && r.number != faultEnded) {
                            faultEnded = r.number
                            rallyEnded(r, "double_touch")
                            continue
                        }
                        if (r.number > rallyStarted) {
                            rallyStarted = r.number
                            SessionLog.event("rally_start", "n" to r.number, "serve_y" to r.serveY?.let { "%.2f".format(it) })
                            // A serve is hit from behind a short service line; a shot from nearer the net is not one.
                            val net = com.courtcommander.court.Sport.BADMINTON.netY
                            r.serveY?.takeIf { kotlin.math.abs(it - net) >= SERVE_FROM_NET_M }?.let { y -> serveListener?.invoke(RallyServe(r.number, y < net, r.serveX)) }
                        }
                        // A shuttle picked up again after being lost is the shot already listed.
                        if (shot.continues) continue
                        // The rally's first shot is its serve, whatever its flight would be named; a shot
                        // with no rally on or starting is the shuttle passed back to the server. Labelled by
                        // the last rally's count, passes showed as "Shot 1 · SERVE" again and again.
                        val pass = !r.counted && !r.serving
                        val line = ShotLine.of(shot).let { l ->
                            when {
                                pass -> l.copy(n = null, kind = SHUTTLE_PASS)
                                r.serving || (r.inPlay && r.shots == 1) -> l.copy(n = 1, kind = "SERVE")
                                else -> l.copy(n = r.shots)
                            }
                        }
                        shotListener?.invoke(line)
                        LiveVideo.sendData(ShotLine.encode(line))
                        val land = shot.landing
                        val cam = c.cam
                        if (land != null && cam != null) {
                            val px = cam.project(com.courtcommander.court.Vec3(land.first, land.second, 0.0))
                            landing = Offset((px.u / c.width).toFloat(), (px.v / c.height).toFloat())
                            landingAt = started
                        }
                    }
                    if (started - landingAt > LANDING_SHOWN_MS) landing = null
                    if (shots!!.trail() != null) flightSeenAt = started
                    val trail = shots!!.trail()?.map { Offset((it.u / c.width).toFloat(), (it.v / c.height).toFloat()) }.orEmpty()
                    // Sent on every look while there is something to show, and once more to clear it.
                    if (trail.isNotEmpty() || landing != null || markShown) {
                        val mark = ShuttleMark(trail, landing).takeIf { trail.isNotEmpty() || landing != null }
                        shuttleListener?.invoke(mark)
                        LiveVideo.sendData(ShuttleMark.encode(mark ?: ShuttleMark(emptyList(), null)))
                        markShown = mark != null
                    }
                }
                if (watching && started - beatAt >= BEAT_MS) {
                    // Heartbeats stopping with no tracker_idle line means the loop hung, not idled.
                    beatAt = started
                    SessionLog.event("tracker_alive", "frame" to frame, "player_busy" to playerBusy.get())
                }
                val left = LOOK_PERIOD_MS - (SystemClock.uptimeMillis() - started)
                if (left > 0) Thread.sleep(left)
            }
        } finally {
            playerWorker.shutdown()
            playerWorker.awaitTermination(2, TimeUnit.SECONDS)
            playerBitmap?.recycle()
            rawBitmap?.recycle()
            altBitmap?.recycle()
            finder.close()
            copier.quitSafely()
            bitmap?.recycle()
        }
    }

    /** [src], as the camera wrote it, turned clockwise by [degrees] and stretched to fill [dst]. */
    private fun turnInto(src: Bitmap, dst: Bitmap, degrees: Int) {
        val m = android.graphics.Matrix().apply {
            setRotate(degrees.toFloat())
            val r = android.graphics.RectF(0f, 0f, src.width.toFloat(), src.height.toFloat())
            mapRect(r)
            postTranslate(-r.left, -r.top)
            postScale(dst.width / r.width(), dst.height / r.height())
        }
        android.graphics.Canvas(dst).drawBitmap(src, m, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
    }

    private fun lumaOf(p: Int): Int = (77 * ((p shr 16) and 0xFF) + 150 * ((p shr 8) and 0xFF) + 29 * (p and 0xFF)) shr 8

    private fun copy(view: android.view.SurfaceView, bmp: Bitmap, handler: Handler): Boolean {
        val done = CountDownLatch(1)
        var ok = false
        runCatching { PixelCopy.request(view, bmp, { ok = it == PixelCopy.SUCCESS; done.countDown() }, handler) }.onFailure { return false }
        return done.await(300, TimeUnit.MILLISECONDS) && ok
    }

    /**
     * Time between player looks: 4 a second cool, enough for the hitter and the feet checks (a look
     * within a fifth of a second of each sighting), 2 a second once the phone is warm. The person finder is the
     * heaviest thing live play runs; a look still under way when the next is due is not doubled up.
     */
    private fun gapFor(thermal: Int): Long = when {
        // Not slower when hot: a lunge and recovery takes about half a second, and at one look a
        // second whole movements fell between looks. The looks run on their own thread, so the
        // shuttle, which comes first, is not held up by them.
        thermal >= PowerManager.THERMAL_STATUS_MODERATE -> 500
        else -> 250
    }

    /**
     * Time between shuttle looks: every picture of the 30 a second, hot or not. Looking at fewer when
     * the phone heated lost whole flights (a flight needs steady sightings to start), so the heat is
     * saved elsewhere: fewer player looks, and pieces with no rally end are not re-checked.
     */
    const val SHUTTLE_PASS = "SHUTTLE PASS"
    private const val BEAT_MS = 30_000L
    private const val STUCK_MS = 10_000L
    // Enough for a match with a rare bad picture; a crash on every picture still gives up and says so.
    private const val MAX_RESTARTS = 50
    private const val RESTART_MS = 500L
    private const val STUCK_CHECK_MS = 5_000L
    private const val LOOK_PERIOD_MS = 1_000L / LOOKS_PER_S

    // The player finder's state; only the player thread touches these.
    private var namer = PlayerNamer()
    private var hands = RacketHands()
    private var hold = PlayerHold()
    private val smoother = PlayerSmoother()

    /**
     * One look for the players in [bmp], on the player thread: names them, shows them, sends them to
     * the display and the court map, and logs where they stand. Returns what the shot follower needs.
     */
    private fun findPlayers(
        context: Context, finder: PoseFinder, bmp: Bitmap, scale: Double, c: Court, started: Long, inPlay: Int?, fresh: AtomicBoolean, gapMs: Long,
    ): LiveShots.Seen {
        if (fresh.getAndSet(false)) {
            namer = PlayerNamer()
            hands = RacketHands()
            hold = PlayerHold()
        }
        val (bodies, rackets) = finder.find(bmp, scale, c.cam)
        val named = namer.name(bodies, c.cam, c.nearTeam, c.doubles, started / 1000.0)
        // A picture of this look now and then, to see why players were or were not found.
        if (watching && started - snapAt >= SNAP_MS) {
            snapAt = started
            LookSnap.save(context, bmp, scale, c.cam, bodies, named)
        }
        playersFound = named.size
        peopleSeen = finder.lastPeople
        val now = SystemClock.uptimeMillis()
        if (named.size >= playersBest || now - playersBestAt > RECENT_MS) { playersBest = named.size; playersBestAt = now }
        if (peopleSeen >= peopleBest || now - peopleBestAt > RECENT_MS) { peopleBest = peopleSeen; peopleBestAt = now }
        if (named.isNotEmpty()) {
            if (lostLogged) SessionLog.event("players_found", "count" to named.size)
            lostLogged = false
            playersSeenAt = started
        } else if (watching && !lostLogged && started - maxOf(playersSeenAt, trackingSince) > PLAYERS_LOST_MS) {
            SessionLog.event("players_lost", "secs" to (started - maxOf(playersSeenAt, trackingSince)) / 1000.0)
            lostLogged = true
        }
        val racket = hands.update(named, rackets)
        val shown = smoother.apply(named.map { p ->
            val r = racket[p.label]
            ShownPlayer.from(p.label, p.team == Team.A, p.body, c.width, c.height, r, r != null && RacketHands.overhead(p.body, r))
        }, started, leadMs = now - started + gapMs / 2)
        listener?.invoke(shown)
        LiveVideo.sendData(PlayersWire.encode(shown))
        // The map and the hitter check keep a player missed for a moment; the movement stats do not,
        // since a held player has not really stood still.
        val held = hold.apply(named, started / 1000.0)
        fun dots(ps: List<NamedPlayer>) = ps.mapNotNull { p -> p.floor?.let { MapDot(p.label, p.team == Team.A, it.first, it.second) } }
        // Where each player stands, from the feet the saved court puts on the floor: the court map.
        if (c.cam != null) {
            val map = CourtMapState(dots(held), landings)
            mapListener?.invoke(map)
            LiveVideo.sendData(MapWire.encode(map))
            // Kept while a match is watched, for the movement stats afterwards.
            if (watching) MovementLog.add(context, dots(named), inPlay)
        }
        return LiveShots.Seen(held, racket)
    }
}

/**
 * The colour planes the yellow detector reads, from a preview copy: brightness sampled at every
 * other pixel and the two colour differences averaged over each 2 x 2 block, in the limited range a
 * video decoder gives (luma 16..235, colour 16..240). The detector's limits, the hall's learned
 * limits and the flight score all assume that range; fed full-range values instead, live tracking
 * found a third fewer labelled flights and kept three times as many false ones.
 *
 * Whole-number arithmetic, run 30 times a second on a million pixels: the weights are the usual
 * ones times 256, which keeps every value within one grey level of the exact formula.
 */
internal class Planes(private val w: Int, private val h: Int) {
    val luma = ByteArray(w * h)
    val blue = ByteArray((w / 2) * (h / 2))
    val red = ByteArray((w / 2) * (h / 2))
    private val argb = IntArray(w * h)

    fun from(bmp: Bitmap): Planes {
        bmp.getPixels(argb, 0, w, 0, 0, w, h)
        return fromArgb(argb)
    }

    fun fromArgb(px: IntArray): Planes {
        val cw = w / 2
        for (y in 0 until h / 2) {
            val row = 2 * y * w
            for (x in 0 until cw) {
                val i = row + 2 * x
                var sb = 0
                var sr = 0
                var k = 0
                while (k < 4) {
                    val p = px[i + (k and 1) + (k shr 1) * w]
                    val r = (p shr 16) and 0xFF
                    val g = (p shr 8) and 0xFF
                    val b = p and 0xFF
                    // Times 256: 0.299, 0.587, 0.114 for brightness.
                    val y256 = 77 * r + 150 * g + 29 * b
                    // Squeezed into 16..235.
                    if (k == 0) luma[i] = ((y256 * 219 / 255 shr 8) + 16).toByte()
                    // Times 256 again: 0.496 and 0.627 for the colour differences in 16..240, in 1/65536ths.
                    sb += (b * 256 - y256) * 127
                    sr += (r * 256 - y256) * 160
                    k++
                }
                // The four pixels' mean, back to grey levels, centred on 128.
                blue[y * cw + x] = ((sb shr 18) + 128).coerceIn(0, 255).toByte()
                red[y * cw + x] = ((sr shr 18) + 128).coerceIn(0, 255).toByte()
            }
        }
        return this
    }
}

/**
 * A rally live tracking saw end, and who it gives the point to; [landing] in court metres, null when
 * where it came down was not seen. [guessed]: live tracking could not say for sure (a landing near a
 * line or on the hitter's own half, or no landing at all).
 */
internal class RallyWon(val number: Int, val team: Team, val landing: Pair<Double, Double>?, val guessed: Boolean = false, val why: String? = null)

/** A rally live tracking saw start, and whether its serve came from the near half: the winner of the rally before serves it. */
/** A rally's serve: from the near end or the far one, and at court x [x] when known (which service court). */
internal class RallyServe(val number: Int, val near: Boolean, val x: Double? = null)

/**
 * How long player looks take on this phone, logged every [EVERY] looks: a look slower than the gap
 * between looks means the rate set is not the rate reached. Used from the player thread only.
 */
internal class LookTimes {
    private var n = 0
    private var totalMs = 0L
    private var maxMs = 0L
    private var players = 0
    private var people = 0

    /** [found] players named on the court, of [seen] people the finder saw in the picture. */
    fun add(ms: Long, found: Int, gapMs: Long, seen: Int) {
        n++
        totalMs += ms
        maxMs = maxOf(maxMs, ms)
        players += found
        people += seen
        if (n < EVERY) return
        SessionLog.event(
            "player_looks", "looks" to n, "avg_ms" to totalMs / n, "max_ms" to maxMs, "per_look" to players.toDouble() / n,
            "people_per_look" to people.toDouble() / n, "gap_ms" to gapMs,
        )
        n = 0; totalMs = 0; maxMs = 0; players = 0; people = 0
    }

    private companion object {
        const val EVERY = 60
    }
}

/**
 * Whether live tracking has closed a rally recently enough, before [from], for its silence over a
 * piece to mean anything. Following flights is not enough: in a misty hall it followed flights for a
 * whole session yet never saw one rally end, and every piece was skipped unchecked.
 */
internal fun endsLately(lastEnd: Long?, from: Long): Boolean = lastEnd != null && from - lastEnd <= TRUST_ENDS_MS

// Longer without a closed rally says tracking is missing the ends. Two minutes until 9 Dec: replayed
// wide-lens play then had one rally closed and the next two minutes of pieces all skipped unchecked,
// while live tracking caught a shot only every five to seven seconds and closed nothing.
private const val TRUST_ENDS_MS = 45_000L
