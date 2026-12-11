package com.courtcommander.app

import android.content.Context
import android.net.ConnectivityManager
import android.os.Environment
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.courtcommander.capture.FrameDecoder
import com.courtcommander.court.ClockSync
import com.courtcommander.court.CourtArea
import com.courtcommander.court.ShuttleChains
import com.courtcommander.court.StillSpots
import com.courtcommander.court.YellowShuttleDetector
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.PrintWriter
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The link between the two phones of a two-phone court, over the main phone's hotspot. The main phone
 * listens; the side phone finds it (on the main phone's hotspot it is the network's gateway), keeps
 * the two clocks matched with pings, and after each piece it films sends every shuttle flight it
 * followed, each sighting timed on the main phone's clock. The main phone keeps them beside its own
 * clips, for the two views to be combined. Newline-separated JSON: a few kilobytes a piece.
 *
 * Sightings come from the recorded pieces, not the live preview: a piece's frames carry the sensor's
 * own capture times, where a preview picture arrives an unknown tens of milliseconds late, and a
 * smash moves half a metre in ten.
 */
internal object SideLink {
    const val PORT = 8766
    // Full-size rows copied past the court's box: the detector's look round a spot reaches 8.
    private const val ROW_MARGIN = 16
    // Frames in flight between the decoder and the search: enough to ride out a slow frame on either side.
    private const val PIPELINE_FRAMES = 4
    private const val PING_EVERY_MS = 2_000L
    private const val PINGS_AT_START = 10
    private const val RETRY_MS = 3_000L
    private const val CONNECT_MS = 3_000
    private const val CLOCK_LOG_MS = 30_000L
    private const val SYNC_WAIT_MS = 15_000L

    // ---- What either phone shows of the link ----

    /** True while the other phone is connected. */
    var connected by mutableStateOf(false)
        private set

    /** Side phone: how far off the two clocks may be, in ms; null before the first ping. */
    var clockErrorMs by mutableStateOf<Double?>(null)
        private set

    /** Pieces sent (side) or received (main) since the app started. */
    var pieces by mutableIntStateOf(0)
        private set

    /** The last thing that went wrong, for the screen; null while all is well. */
    var problem by mutableStateOf<String?>(null)
        private set

    /** Where side pieces are kept on the main phone, beside its own clips. */
    fun sideDir(context: Context) = File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "side").apply { mkdirs() }

    // ---- Main phone: listens ----

    @Volatile private var mainStarted = false

    /** Starts listening for a side phone, once per app run; does nothing unless this phone is the main one. */
    fun startMain(context: Context) {
        if (mainStarted || TwoPhone.role(context) != TwoPhoneRole.MAIN) return
        mainStarted = true
        val app = context.applicationContext
        thread(name = "SideLinkServer", isDaemon = true) {
            val server = runCatching { ServerSocket(PORT) }.getOrElse {
                problem = "Cannot listen for the side phone: ${it.message}"
                mainStarted = false
                return@thread
            }
            SessionLog.event("side_link_listening", "port" to PORT)
            while (true) {
                val socket = runCatching { server.accept() }.getOrNull() ?: continue
                runCatching { serveSide(app, socket) }.onFailure { SessionLog.event("side_link_dropped", "error" to it.message) }
                toSide = null
                connected = false
            }
        }
    }

    @Volatile private var toSide: PrintWriter? = null

    // Sends to the side phone happen here, never on the screen's thread: Android stops an app that touches
    // the network there (NetworkOnMainThreadException), and the main phone did, at every point scored.
    private val sender = Executors.newSingleThreadExecutor { r -> Thread(r, "SideLinkSender").apply { isDaemon = true } }

    /** Main phone: sends [line] to the side phone, if one is connected; from any thread, never blocking it. */
    private fun push(line: String) {
        val out = toSide ?: return
        sender.execute { runCatching { synchronized(out) { out.println(line) } } }
    }

    /**
     * Main phone: the rally being played, shot by shot, for the side phone to show as this phone does.
     * The main phone decides shots, rallies and points; the side phone shows them, so the two never differ.
     */
    fun pushRally(rally: List<TimedShot>) {
        if (toSide == null) return
        val shots = JSONArray()
        rally.forEach { t -> shots.put(JSONObject().put("at", t.atS).put("end", t.endS).put("shot", StoryFile.shotJson(t.facts))) }
        push(JSONObject().put("t", "rally").put("shots", shots).toString())
    }

    /** Main phone: the score, for the side phone's screen. */
    fun pushScore() {
        if (toSide == null) return
        push(JSONObject().put("t", "score").put("score", JSONObject(Scoreboard.json())).toString())
    }

    // ---- Side phone: what the main phone sent to show ----

    /** The rally the main phone is following, as it sent it; empty before the first. */
    var remoteRally by mutableStateOf<List<TimedShot>>(emptyList())
        private set

    /** The score the main phone keeps, as it sent it; null before the first. */
    var remoteScore by mutableStateOf<JSONObject?>(null)
        private set

    private fun serveSide(context: Context, socket: Socket) {
        socket.use { s ->
            s.tcpNoDelay = true
            val input = BufferedReader(InputStreamReader(s.getInputStream()))
            val out = PrintWriter(s.getOutputStream(), true)
            toSide = out
            connected = true
            problem = null
            SessionLog.event("side_link_connected", "from" to s.inetAddress.hostAddress)
            // What the side phone shows from the start: the score as it stands.
            pushScore()
            while (true) {
                val line = input.readLine() ?: break
                val msg = runCatching { JSONObject(line) }.getOrNull() ?: continue
                when (msg.optString("t")) {
                    // Answered at once, with this phone's clock: the side phone times the round trip.
                    "ping" -> {
                        val pong = JSONObject().put("t", "pong").put("id", msg.optLong("id")).put("t2", SystemClock.elapsedRealtimeNanos()).toString()
                        // The same stream as the rally and score sends: one writer at a time.
                        synchronized(out) { out.println(pong) }
                    }
                    "hello" -> SessionLog.event("side_hello", "placement" to msg.optString("placement"), "on_right" to msg.optBoolean("on_right"))
                    "piece" -> {
                        val name = msg.optString("name").replace(Regex("[^A-Za-z0-9._-]"), "_")
                        if (name.isNotEmpty()) {
                            File(sideDir(context), "$name.side.json").writeText(line)
                            pieces++
                            SessionLog.event("side_piece", "name" to name, "tracks" to msg.optJSONArray("tracks")?.length(), "clock_err_ms" to msg.optDouble("clock_err_ms"))
                        }
                    }
                }
            }
        }
    }

    // ---- Side phone: connects, pings, sends pieces ----

    @Volatile private var sideStarted = false
    private val outbox = LinkedBlockingQueue<String>()
    private val sync = ClockSync()
    private val pieceWorker = Executors.newSingleThreadExecutor { r -> Thread(r, "SidePieces").apply { isDaemon = true } }

    /** Starts the side phone's link, once per app run; does nothing unless this phone is the side camera. */
    fun startSide(context: Context) {
        if (sideStarted || !TwoPhone.isSide(context)) return
        sideStarted = true
        val app = context.applicationContext
        thread(name = "SideLinkClient", isDaemon = true) {
            while (true) {
                // Turned into another role since: nothing to connect to until it is the side camera again.
                if (!TwoPhone.isSide(app)) {
                    connected = false
                    problem = null
                    Thread.sleep(RETRY_MS)
                    continue
                }
                val host = mainAddress(app)
                if (host == null) {
                    problem = "Join the main phone's hotspot"
                    Thread.sleep(RETRY_MS)
                    continue
                }
                runCatching { talkToMain(app, host) }.onFailure {
                    problem = "Main phone not reachable at $host: ${it.message}"
                    SessionLog.event("side_link_dropped", "error" to it.message)
                }
                connected = false
                Thread.sleep(RETRY_MS)
            }
        }
    }

    private fun talkToMain(context: Context, host: String) {
        Socket().use { s ->
            s.connect(InetSocketAddress(host, PORT), CONNECT_MS)
            s.tcpNoDelay = true
            val input = BufferedReader(InputStreamReader(s.getInputStream()))
            val out = PrintWriter(s.getOutputStream(), true)
            connected = true
            problem = null
            SessionLog.event("side_link_connected", "to" to host)
            out.println(
                JSONObject().put("t", "hello").put("placement", TwoPhone.placement(context).name)
                    .put("on_right", TwoPhone.onMainsRight(context)).toString(),
            )
            val sent = HashMap<Long, Long>()
            var nextId = 0L
            var nextPingAt = 0L
            var startPings = PINGS_AT_START
            var clockLoggedAt = 0L
            // Answers are read on their own thread, timed the moment they arrive.
            val reader = thread(name = "SideLinkReader", isDaemon = true) {
                runCatching {
                    while (true) {
                        val line = input.readLine() ?: break
                        val got = SystemClock.elapsedRealtimeNanos()
                        val msg = runCatching { JSONObject(line) }.getOrNull() ?: continue
                        when (msg.optString("t")) {
                            "pong" -> {
                                val t1 = synchronized(sent) { sent.remove(msg.optLong("id")) } ?: continue
                                sync.add(t1, msg.optLong("t2"), got)
                                clockErrorMs = sync.errorNs?.let { it / 1e6 }
                            }
                            "rally" -> msg.optJSONArray("shots")?.let { a ->
                                remoteRally = (0 until a.length()).mapNotNull { i ->
                                    runCatching { a.getJSONObject(i).let { o -> TimedShot(o.getDouble("at"), o.getDouble("end"), StoryFile.shot(o.getJSONObject("shot"))) } }.getOrNull()
                                }
                            }
                            "score" -> remoteScore = msg.optJSONObject("score")
                        }
                    }
                }
                runCatching { s.close() }
            }
            while (reader.isAlive) {
                val now = SystemClock.uptimeMillis()
                if (now >= nextPingAt) {
                    val id = nextId++
                    val t1 = SystemClock.elapsedRealtimeNanos()
                    synchronized(sent) { sent[id] = t1 }
                    out.println(JSONObject().put("t", "ping").put("id", id).toString())
                    // A burst when the link comes up, so the clocks are matched before the first piece.
                    nextPingAt = now + if (startPings-- > 0) 100 else PING_EVERY_MS
                }
                // How well the clocks agree, now and then, for checking a session afterwards.
                if (now - clockLoggedAt >= CLOCK_LOG_MS && sync.count > 0) {
                    clockLoggedAt = now
                    val local = SystemClock.elapsedRealtimeNanos()
                    SessionLog.event("side_clock", "error_ms" to clockErrorMs, "trips" to sync.count, "offset_ms" to sync.peerTime(local)?.let { (it - local) / 1e6 })
                }
                outbox.poll(100, TimeUnit.MILLISECONDS)?.let { out.println(it); if (out.checkError()) error("send failed") }
            }
        }
    }

    /**
     * Side phone: follows the shuttle through a filmed [rally] piece, as the phone does for a call, and
     * queues every flight it followed for the main phone, each sighting timed on the main phone's clock.
     */
    fun sendPiece(context: Context, rally: SavedRally) {
        val app = context.applicationContext
        pieceWorker.execute {
            runCatching { outbox.put(pieceMessage(app, rally) ?: return@execute) }
                .onFailure { SessionLog.event("side_piece_failed", "file" to rally.video.name, "error" to it.message) }
        }
    }

    private fun pieceMessage(context: Context, rally: SavedRally): String? {
        // A piece finished just as the link came up waits a moment for the clocks to be matched.
        val until = SystemClock.uptimeMillis() + SYNC_WAIT_MS
        while (sync.count == 0 && SystemClock.uptimeMillis() < until) Thread.sleep(200)
        if (sync.count == 0) {
            SessionLog.event("side_piece_unsynced", "file" to rally.video.name)
            return null
        }
        val court = JSONObject(rally.court.readText())
        val cam = AnalyseHitters.camera(court)
        // Each frame's capture time, in order: the frame log can repeat a row, so repeats are dropped.
        val stamps = rally.frames.takeIf { it.exists() }?.readLines()?.drop(1)
            ?.mapNotNull { it.substringBefore(',').toLongOrNull() }?.distinct()?.sorted() ?: return null
        if (stamps.size < 3) return null
        val fps = 1e9 / stamps.zipWithNext { a, b -> b - a }.sorted()[stamps.size / 2]
        val size = court.getJSONArray("size")
        val w = size.getInt(0)
        val h = size.getInt(1)
        val detector = YellowShuttleDetector(w, h)
        val box = CourtArea.box(cam, SEARCH_MARGIN_M, SEARCH_HEIGHT_M)
        detector.searchOnly(box)
        val still = StillSpots(w, h, fps)
        // The flight score was fitted on clips from behind a baseline; from the side it scores every
        // flight near zero (8 Dec: 13 paths in a piece, none above 0.04), while the plain rules take the
        // five real flights in it. So the side phone lets the rules through as well.
        val chains = ShuttleChains(fps, maxOf(w, h), streaks = fps <= LOW_RATE_FPS, flightRules = true)
        val started = SystemClock.uptimeMillis()
        var detectNs = 0L
        // Only the rows of the court's box, and a little round it for each spot's look, are copied.
        val rows = box?.let { (it.y0 - ROW_MARGIN).coerceAtLeast(0)..(it.y1 + ROW_MARGIN) }
        // Decoding and the search each take most of a piece's length; one after the other they fell
        // behind live play. So the search runs on its own thread while the decoder fetches the next
        // frames: each frame is copied into one of a few spare buffers and handed over in order.
        class Frame(var i: Int, val y: ByteArray, val u: ByteArray, val v: ByteArray)
        val spare = java.util.concurrent.ArrayBlockingQueue<Frame>(PIPELINE_FRAMES)
        val ready = java.util.concurrent.ArrayBlockingQueue<Frame>(PIPELINE_FRAMES)
        val done = Frame(-1, ByteArray(0), ByteArray(0), ByteArray(0))
        val failed = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
        var made = 0
        val searcher = thread(name = "SidePieceSearch", isDaemon = true) {
            try {
                while (true) {
                    val f = ready.take()
                    if (f === done) break
                    val t = System.nanoTime()
                    chains.add(f.i, still.keep(detector.detect(f.y, f.u, f.v)))
                    detectNs += System.nanoTime() - t
                    spare.put(f)
                }
            } catch (t: Throwable) {
                failed.set(t)
            }
        }
        val frames = try {
            FrameDecoder.decodeColour(rally.video, rows = rows) { i, _, _, y, u, v ->
                if (failed.get() != null) return@decodeColour
                val f = spare.poll() ?: if (made < PIPELINE_FRAMES) Frame(i, ByteArray(y.size), ByteArray(u.size), ByteArray(v.size)).also { made++ } else spare.take()
                f.i = i
                System.arraycopy(y, 0, f.y, 0, y.size)
                System.arraycopy(u, 0, f.u, 0, u.size)
                System.arraycopy(v, 0, f.v, 0, v.size)
                ready.put(f)
            }
        } finally {
            ready.put(done)
            searcher.join()
        }
        failed.get()?.let { throw it }
        SessionLog.event(
            "side_piece_timing", "file" to rally.video.name, "frames" to frames, "fps" to "%.1f".format(fps),
            "total_ms" to SystemClock.uptimeMillis() - started, "detect_ms" to detectNs / 1_000_000, "rows" to rows?.let { "${it.first}-${it.last}" },
        )
        val tracks = JSONArray()
        for (t in chains.flights()) {
            val ns = JSONArray()
            val us = JSONArray()
            val vs = JSONArray()
            for (k in t.frames.indices) {
                val at = stamps.getOrNull(t.frames[k]) ?: continue
                ns.put(sync.peerTime(at) ?: continue)
                us.put(t.u[k])
                vs.put(t.v[k])
            }
            if (ns.length() > 0) tracks.put(JSONObject().put("ns", ns).put("u", us).put("v", vs))
        }
        pieces++
        return JSONObject().put("t", "piece").put("name", rally.video.nameWithoutExtension).put("fps", fps)
            .put("court", court).put("tracks", tracks).put("clock_err_ms", sync.errorNs?.let { it / 1e6 })
            .put("first_ns", sync.peerTime(stamps.first())).put("last_ns", sync.peerTime(stamps.last())).toString()
    }

    /** The main phone's address: set by hand in Settings, else the gateway of the network this phone is on. */
    private fun mainAddress(context: Context): String? {
        TwoPhone.mainAddress(context)?.let { return it }
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val net = cm.activeNetwork ?: return null
        // The hotspot's own address: a phone sharing mobile data also has a data network's IPv6 gateway,
        // which no phone on the hotspot answers at.
        return cm.getLinkProperties(net)?.routes?.firstOrNull { it.isDefaultRoute && it.gateway is java.net.Inet4Address }?.gateway?.hostAddress
    }

    // Where the side phone looks for the shuttle: the court, a step round it, and as high as a clear goes.
    private const val SEARCH_MARGIN_M = 1.5
    private const val SEARCH_HEIGHT_M = 9.0
    // At this rate or below the shuttle is a streak, judged by the plain low-rate rules.
    private const val LOW_RATE_FPS = 60.0
}

/** The link as a few words for the screen: who is connected, how well the clocks agree, pieces so far. */
internal fun linkText(): String = when {
    SideLink.connected -> listOfNotNull(
        "linked",
        SideLink.clockErrorMs?.let { "clocks within %.1f ms".format(it) },
        "${SideLink.pieces} pieces",
    ).joinToString(", ")
    else -> SideLink.problem ?: "waiting for the other phone"
}
