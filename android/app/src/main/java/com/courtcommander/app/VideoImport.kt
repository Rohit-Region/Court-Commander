package com.courtcommander.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import com.courtcommander.capture.FrameDecoder
import com.courtcommander.court.CourtRefine
import com.courtcommander.court.GrayFrame
import com.courtcommander.court.Lighting
import com.courtcommander.court.Pixel
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.ln

/**
 * Line calls for a video filmed earlier, with the same on-phone pipeline as
 * Automatic rallies: the video is cut, without re-encoding, into pieces about
 * as long as an automatic segment, each piece is checked for a landing with
 * the end of the piece before it borrowed. Pieces with shots in them are kept
 * with those shots, called or not; pieces with no play are thrown away. What is
 * left is a folder of called rallies with their 3D flights, and every rally
 * followed.
 *
 * The work lives here rather than in the screen so it carries on while the
 * player looks at another tab.
 */
object VideoImport {
    enum class Stage { IDLE, CUTTING, CORNERS, CALLING, FAILED }

    /** A video cut into pieces and waiting for its court corners. */
    class Job(
        val dir: File,
        val name: String,
        val pieces: List<File>,
        val width: Int,
        val height: Int,
        /** Degrees the video is turned for viewing; the frames themselves are stored unturned. */
        val rotation: Int,
        val measuredFps: Double,
        /** The empty court, built from frames spread over the whole video: players move, the lines do not. */
        val background: GrayFrame,
        /** [background], turned upright for tapping the corners. */
        val preview: Bitmap,
        /** Largest move of the picture across the video, in pixels: a hand-held phone moves, a tripod does not. */
        val cameraMovedPx: Double = 0.0,
    )

    var stage by mutableStateOf(Stage.IDLE)
        private set
    var progress by mutableFloatStateOf(0f)
        private set
    var status by mutableStateOf("")
        private set
    var job by mutableStateOf<Job?>(null)
        private set
    var found by mutableIntStateOf(0)
        private set

    @Volatile private var cancelled = false
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /** As long as an automatic segment, so a landing and its approach usually share a piece. */
    private const val PIECE_US = 8_000_000L

    // Each piece reads this much of the one before, so a flight across the cut is followed whole,
    // from the hit, in the piece it lands in: a high clear lasts up to about two seconds.
    private const val PIECE_BORROW_S = 2.0

    /** Frames in a background; the same count a rally's own background uses. */
    private const val BACKGROUND_FRAMES = 25

    /** Snapping settles in seconds from taps near the lines; longer means the taps are far off. */
    private const val SNAP_LIMIT_NS = 20_000_000_000L

    /** About 50 MB of background samples at 1080p; a 4K video would need four times that. */
    private const val MAX_PIXELS = 1920 * 1088

    fun importsDir(context: Context) = File(context.filesDir, "imports")

    val busy get() = stage == Stage.CUTTING || stage == Stage.CALLING

    fun start(context: Context, uri: Uri) {
        if (busy) return
        val app = context.applicationContext
        cancelled = false
        found = 0
        progress = 0f
        status = "Reading the video"
        stage = Stage.CUTTING
        worker.execute {
            val dir = File(importsDir(app), "import-" + System.currentTimeMillis())
            val r = runCatching { prepare(app, uri, dir) }
            main.post {
                r.onSuccess { job = it; stage = Stage.CORNERS }
                    .onFailure {
                        dir.deleteRecursively()
                        if (cancelled) { stage = Stage.IDLE; return@post }
                        status = it.message ?: "The video could not be read"
                        stage = Stage.FAILED
                    }
            }
        }
    }

    fun cancel() {
        cancelled = true
        if (stage == Stage.CORNERS) {
            job?.dir?.deleteRecursively()
            job = null
            stage = Stage.IDLE
        }
    }

    fun dismissError() {
        if (stage == Stage.FAILED) stage = Stage.IDLE
    }

    /**
     * Follows the shuttle through the video with no court at all, for footage where no line ends can
     * be seen or the camera moved: every shot is found and can be replayed with its path, but nothing
     * is called and no speed is given, since there is nothing to measure against.
     */
    fun trackOnly(fps: Int) {
        val j = job ?: return
        if (stage != Stage.CORNERS) return
        cancelled = false
        found = 0
        progress = 0f
        status = "Following the shuttle"
        stage = Stage.CALLING
        worker.execute {
            val r = runCatching { trackAll(j, fps) }
            main.post {
                job = null
                r.onSuccess { stage = Stage.IDLE }.onFailure {
                    status = it.message ?: "The video could not be followed"
                    stage = Stage.FAILED
                }
            }
        }
    }

    /**
     * Learning from a slow-motion video with no court placed: the hall's colour from sure flights, and
     * an unsure path answered only when colour and the rally both say shuttle (no court, so no physics).
     */
    private fun learnWithoutCourt(chains: com.courtcommander.court.ShuttleChains, flights: List<com.courtcommander.court.ShuttleTrack>, rate: Double, width: Int) {
        HallLearning.learnSure(chains.sureColours())
        val band = HallLearning.colourBand() ?: return
        for (item in chains.unsure()) {
            val votes = com.courtcommander.court.SelfAnswer.Votes(
                physics = null,
                colour = com.courtcommander.court.SelfAnswer.colour(item.colour, band.first, band.second),
                rally = com.courtcommander.court.SelfAnswer.rally(
                    item.frames.first(), item.frames.last(),
                    com.courtcommander.court.Pixel(item.u.first(), item.v.first()), com.courtcommander.court.Pixel(item.u.last(), item.v.last()),
                    flights, (0.25 * rate).toInt(), 150.0 * width / 1920.0,
                ),
            )
            votes.answer()?.let { HallLearning.selfAnswer(item.features, it) }
        }
    }

    private fun trackAll(j: Job, fps: Int) {
        val lowRate = fps <= PhoneCaller.LOW_RATE_FPS
        // An uploaded video teaches its hall too, recognised from the same empty court.
        HallLearning.useHall(com.courtcommander.court.HallPrint.of(j.background))
        File(j.dir, INFO).writeText(
            JSONObject().put("name", j.name).put("fps", fps).put("created", System.currentTimeMillis()).put("mode", TRACK_ONLY)
                .put("rotation", j.rotation).put("width", j.width).put("height", j.height).toString(),
        )
        for ((i, piece) in j.pieces.withIndex()) {
            if (cancelled) {
                j.pieces.drop(i).forEach { it.delete() }
                break
            }
            post("Following the shuttle in piece ${i + 1} of ${j.pieces.size}", i.toFloat() / j.pieces.size)
            val detector = com.courtcommander.court.YellowShuttleDetector(j.width, j.height, limits = if (lowRate) com.courtcommander.court.ColourLimits.DEFAULT else HallLearning.limits())
            val chains = com.courtcommander.court.ShuttleChains(
                fps.toDouble(), maxOf(j.width, j.height), streaks = lowRate, model = HallLearning.model,
                lowRateModel = if (lowRate) HallLearning.lowRateModel else null,
            )
            com.courtcommander.capture.FrameDecoder.decodeColour(piece) { k, _, _, y, u, v -> chains.add(k, detector.detect(y, u, v)) }
            val flights = chains.flights()
            if (!lowRate) learnWithoutCourt(chains, flights, fps.toDouble(), j.width)
            if (flights.isEmpty()) {
                piece.delete()
                continue
            }
            writeShots(piece, flights)
            main.post { found += flights.size }
        }
    }

    private fun shotsFile(piece: File) = File(piece.parentFile, piece.nameWithoutExtension + ".shots.json")

    private fun storyFile(piece: File) = storyFileOf(piece)

    /** Each saved rally story beside [pieces], keyed by [storyKey] of its first shot. */
    private fun storiesIn(pieces: List<File>): Map<String, com.courtcommander.court.RallyStory> =
        pieces.flatMap { video ->
            StoryFile.read(storyFile(video)).map { storyKey(video, it.shots.first().startFrame) to it }
        }.toMap()

    internal fun writeShots(piece: File, flights: List<com.courtcommander.court.ShuttleTrack>) {
        val list = JSONArray()
        for (f in flights) {
            list.put(
                JSONObject().put("frames", JSONArray(f.frames.toList()))
                    .put("u", JSONArray(f.u.map { Math.round(it * 10) / 10.0 }))
                    .put("v", JSONArray(f.v.map { Math.round(it * 10) / 10.0 })),
            )
        }
        shotsFile(piece).writeText(JSONObject().put("flights", list).toString())
    }

    /** The shots saved beside each of [pieces], in the order they were played; [startOf] is each piece's second in the whole. */
    private fun shotsIn(pieces: List<File>, o: JSONObject, startOf: (File) -> Int, shapeOf: ((File) -> Triple<Int, Int, Int>)? = null): List<Shot> {
        return pieces.flatMap { video ->
            // A day's pieces may be filmed with the phone turned differently; each then says its own.
            val (w, h, rotation) = shapeOf?.invoke(video) ?: Triple(o.optInt("width"), o.optInt("height"), o.optInt("rotation"))
            // A long session films at 120 and an ordinary one at 240: each piece's own rate is in its name.
            val fps = (fpsFromName(video) ?: o.optInt("fps", 30)).toDouble()
            val flights = runCatching { JSONObject(shotsFile(video).readText()).getJSONArray("flights") }.getOrNull() ?: return@flatMap emptyList()
            (0 until flights.length()).map { k ->
                val f = flights.getJSONObject(k)
                fun ints(a: JSONArray) = IntArray(a.length()) { a.getInt(it) }
                fun nums(a: JSONArray) = DoubleArray(a.length()) { a.getDouble(it) }
                val track = com.courtcommander.court.ShuttleTrack(ints(f.getJSONArray("frames")), nums(f.getJSONArray("u")), nums(f.getJSONArray("v")), fps)
                Shot(video, fps, w, h, rotation, track,
                    startOf(video) + track.frames.first() / fps)
            }
        }
    }

    /** [corners] as fractions of the upright preview: near left, near right, far right, far left. */
    fun analyse(context: Context, corners: List<Offset>, singles: Boolean, fps: Int, nearLine: com.courtcommander.court.NearLine = com.courtcommander.court.NearLine.BASELINE, bend: Double = 0.0, marks: List<Pair<Double, Double>> = DEFAULT_MARKS) {
        val j = job ?: return
        if (stage != Stage.CORNERS) return
        val vt = ShuttleType.measured(context) ?: ShuttleType.load(context).terminalVelocity
        val colour = ShuttleColour.load(context)
        val sigma = ShuttleType.fallSpeedSigma(context)
        cancelled = false
        found = 0
        progress = 0f
        status = "Finding the court lines"
        stage = Stage.CALLING
        worker.execute {
            val r = runCatching { callAll(context.applicationContext, j, corners, singles, fps, vt, sigma, colour, nearLine, bend, marks) }
            main.post {
                job = null
                r.onSuccess { stage = Stage.IDLE }.onFailure {
                    status = it.message ?: "The video could not be analysed"
                    stage = Stage.FAILED
                }
            }
        }
    }

    private fun post(text: String? = null, fraction: Float? = null) = main.post {
        text?.let { status = it }
        fraction?.let { progress = it }
    }

    private fun prepare(context: Context, uri: Uri, dir: File): Job {
        dir.mkdirs()
        val name = displayName(context, uri) ?: "Video"
        val meta = MediaMetadataRetriever().use { r ->
            r.setDataSource(context, uri)
            Triple(
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0,
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toDoubleOrNull(),
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.times(1000),
            )
        }
        val (rotation, captureFps, durationUs) = meta
        val (pieces, playedFps) = cut(context, uri, dir, rotation, durationUs)
        if (pieces.isEmpty()) error("No video frames found in $name")
        // A slow-motion video plays its frames slower than they were filmed: the filmed rate is what the physics needs.
        val measured = maxOf(playedFps, captureFps ?: 0.0)

        post("Building the empty court", 0.85f)
        val samples = ArrayList<GrayFrame>()
        if (pieces.size >= BACKGROUND_FRAMES / 2) {
            // The first frame of a piece is a key frame, so each sample costs one decode.
            Lighting.backgroundSampleIndices(pieces.size, BACKGROUND_FRAMES).forEach { i ->
                FrameDecoder.decode(pieces[i], { it == 0 }, lastWanted = 0) { _, w, h, luma -> samples += GrayFrame.fromVideoLuma(w, h, luma) }
                checkSize(samples)
            }
        } else {
            val each = (BACKGROUND_FRAMES + pieces.size - 1) / pieces.size
            pieces.forEach { piece ->
                val total = FrameDecoder.frameCount(piece) ?: FrameDecoder.decode(piece, { false }) { _, _, _, _ -> }
                val picks = Lighting.backgroundSampleIndices(total, each).toSet()
                FrameDecoder.decode(piece, { it in picks }, lastWanted = picks.max()) { _, w, h, luma -> samples += GrayFrame.fromVideoLuma(w, h, luma) }
                checkSize(samples)
            }
        }
        if (samples.isEmpty()) error("The video's frames could not be decoded")
        val background = Lighting.background(samples, maxOf(1, Runtime.getRuntime().availableProcessors() - 1))
        // From the same frames spread over the video: corners placed on one picture are only right if it held still.
        val moved = runCatching { com.courtcommander.court.CameraShift.largest(samples) }.getOrDefault(0.0)
        samples.clear()
        if (cancelled) error("cancelled")
        val preview = colourPreview(context, uri, durationUs, rotation, background.width, background.height) ?: upright(background, rotation)
        return Job(dir, name, pieces, background.width, background.height, rotation, measured, background, preview, moved)
    }

    private fun checkSize(samples: List<GrayFrame>) {
        val f = samples.lastOrNull() ?: return
        if (f.width * f.height > MAX_PIXELS) error("This video is larger than 1080p. Film at 1080p or less, or shrink it first.")
        if (cancelled) error("cancelled")
    }

    /**
     * Copies the video track into pieces of about [PIECE_US], each starting on a key frame so it
     * plays and decodes by itself. Returns the pieces and the frame rate the timestamps give.
     */
    private fun cut(context: Context, uri: Uri, dir: File, rotation: Int, durationUs: Long?): Pair<List<File>, Double> {
        val extractor = MediaExtractor()
        extractor.setDataSource(context, uri, null)
        val pieces = ArrayList<File>()
        var muxer: MediaMuxer? = null
        try {
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: error("No video track in this file")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val size = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0
            val buffer = ByteBuffer.allocate(maxOf(size, 4 shl 20))
            val info = MediaCodec.BufferInfo()
            val clock = PieceClock(PIECE_US)
            var muxTrack = -1
            var pieceStart = 0L
            var frames = 0
            var first = -1L
            var last = -1L
            while (true) {
                if (cancelled) error("cancelled")
                val n = extractor.readSampleData(buffer, 0)
                if (n < 0) break
                val t = extractor.sampleTime
                val sync = extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                when (clock.next(t, sync)) {
                    PieceClock.Step.SKIP -> { extractor.advance(); continue }
                    PieceClock.Step.NEW -> {
                        muxer?.apply { stop(); release() }
                        val file = File(dir, "p%03d-t%d.mp4".format(pieces.size + 1, (t / 1_000_000).coerceAtLeast(0)))
                        pieces += file
                        muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).apply {
                            setOrientationHint(rotation)
                            muxTrack = addTrack(format)
                            start()
                        }
                        pieceStart = t
                    }
                    PieceClock.Step.SAME -> Unit
                }
                info.set(0, n, (t - pieceStart).coerceAtLeast(0), if (sync) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                muxer!!.writeSampleData(muxTrack, buffer, info)
                frames++
                if (first < 0) first = t
                last = t
                if (frames % 60 == 0) {
                    val f = durationUs?.takeIf { it > 0 }?.let { (t.toFloat() / it).coerceIn(0f, 1f) * 0.8f }
                    post("Cutting the video into pieces: ${pieces.size}", f)
                }
                extractor.advance()
            }
            muxer?.apply { stop(); release() }
            muxer = null
            val fps = if (frames > 1 && last > first) (frames - 1) * 1e6 / (last - first) else 30.0
            return pieces to fps
        } finally {
            runCatching { muxer?.release() }
            extractor.release()
        }
    }

    private fun callAll(context: Context, j: Job, corners: List<Offset>, singles: Boolean, fps: Int, vt: Double, fallSpeedSigma: Double, colour: ShuttleColour, nearLine: com.courtcommander.court.NearLine, bend: Double, marks: List<Pair<Double, Double>>) {
        // Court order from where the circles sit, whatever order they were dragged in; the outer corners
        // follow from them even when the near ones lie outside the picture.
        val uprightW = if (j.rotation % 180 != 0) j.height else j.width
        val uprightH = if (j.rotation % 180 != 0) j.width else j.height
        // All four outer corners can be named from any camera spot; circles on a near line assume the
        // phone was behind that baseline.
        val ordered = if (nearLine == com.courtcommander.court.NearLine.BASELINE) orderForAnyCamera(corners, uprightW, uprightH, bend = bend) else orderForLine(corners, nearLine)
        val taps = outerFromCircles(ordered, nearLine, bend, uprightW, uprightH, marks).map { displayToBuffer(it.x, it.y, j.width, j.height, j.rotation) }
        val bg = j.background
        // Snapped once on the empty court, so no piece has to find the lines again; the lens's bend is
        // fitted with them, from the one set on screen.
        val refined = runCatching {
            CourtRefine.refineBent(bg.width, bg.height, bg.pixels, taps, bend, giveUpAtNanos = System.nanoTime() + SNAP_LIMIT_NS)
        }.getOrNull()
        val snappedCorners = refined?.corners?.takeIf { it != taps }
        val lensBend = refined?.bend ?: bend
        val court = JSONObject()
            .put("size", JSONArray(listOf(j.width, j.height)))
            .put("corners", JSONArray((snappedCorners ?: taps).map { JSONArray(listOf(it.u, it.v)) }))
            .put("mode", if (singles) "singles" else "doubles")
            .put("lens_bend", lensBend)
            .put("vt", vt)
            .put("shuttle_colour", colour.key)
            // Taps the lines could not be found under are used as tapped, rather than failing every piece.
            .put("snapped", true)
            .toString()
        File(j.dir, INFO).writeText(
            JSONObject().put("name", j.name).put("fps", fps).put("singles", singles)
                .put("created", System.currentTimeMillis()).put("lines_found", snappedCorners != null)
                .put("rotation", j.rotation).put("width", j.width).put("height", j.height).toString(),
        )
        // The frame rate goes in each piece's name, where the caller and the slow-motion replay read it.
        val pieces = j.pieces.map { p -> File(p.parentFile, p.nameWithoutExtension + "-${fps}fps.mp4").also { p.renameTo(it) } }
        var before: SavedRally? = null
        var discard: SavedRally? = null
        // The players are found where each shot starts, to say who hit it; made once for the whole video.
        val finder = runCatching { PoseFinder(context) }.getOrNull()
        // Where the players went through the whole video, for the movement screen, as live play records it.
        val moves = MovementLog.Analysed(context, System.currentTimeMillis())
        val namer = com.courtcommander.court.PlayerNamer()
        var pieceStartS = 0.0
        try {
        for ((i, piece) in pieces.withIndex()) {
            if (cancelled) {
                pieces.drop(i).forEach { deletePiece(SavedRally(it)) }
                break
            }
            post("Checking piece ${i + 1} of ${pieces.size}", i.toFloat() / pieces.size)
            val rally = RallyStore.attachCourt(piece, court)
            var shots = 0
            val r = runCatching {
                PhoneCaller.call(
                    rally, requireLanding = true, emptyCourt = bg, before = before?.video,
                    borrowSeconds = PIECE_BORROW_S,
                    owner = if (i < pieces.lastIndex) ShotOwner.ENDS_HERE_MORE_TO_COME else ShotOwner.ENDS_HERE,
                    // In a filmed match the shuttle is nearly always lost behind a player or in floor
                    // glare just before it lands; the widened error bar turns an unsure prediction into
                    // TOO CLOSE rather than a wrong call, and the call is marked as predicted.
                    predictHidden = true, fallSpeedSigma = fallSpeedSigma,
                    onShots = { s -> shots = s.size; if (s.isNotEmpty()) writeShots(piece, s) },
                    onStories = { s -> if (s.isNotEmpty()) StoryFile.write(storyFile(piece), s) },
                ) { f -> post(fraction = ((i + f) / pieces.size).toFloat()) }
            }
            // Before the piece before can be let go: its frame count numbers this piece's shots.
            if (finder != null && !cancelled) {
                post("Finding who hit each shot in piece ${i + 1} of ${pieces.size}", (i + 0.95f) / pieces.size)
                runCatching { AnalyseHitters.name(finder, rally, before?.video, doubles = !singles) }
                post("Following the players in piece ${i + 1} of ${pieces.size}", (i + 0.97f) / pieces.size)
                runCatching { followPlayers(finder, rally, !singles, namer, pieceStartS, moves, i) }
            }
            pieceStartS += (FrameDecoder.frameCount(rally.video) ?: 0) / fps.toDouble()
            // The piece before has now lent its last moments; if it held no rally it can go.
            discard?.let(::deletePiece)
            discard = null
            // A piece with play in it is kept even without a call: the landing is often lost in a
            // shrunk or low frame-rate video, and the shots can still be replayed.
            if (r.isSuccess || shots > 0) main.post { found++ } else discard = rally
            before = rally
        }
        } finally {
            finder?.close()
        }
        discard?.let(::deletePiece)
    }

    private fun followPlayers(finder: PoseFinder, rally: SavedRally, doubles: Boolean, namer: com.courtcommander.court.PlayerNamer, startS: Double, moves: MovementLog.Analysed, piece: Int) {
        if (!rally.court.exists()) return
        val (looks, placed) = AnalyseHitters.movement(finder, rally.video, rally.court, doubles, namer, startS, moves)
        // How many players each look placed, on average: 4 in doubles when it works.
        SessionLog.event("analysed_movement", "piece" to piece, "looks" to looks, "per_look" to if (looks > 0) placed.toDouble() / looks else 0.0)
    }

    private fun deletePiece(r: SavedRally) {
        listOf(".mp4", ".frames.csv", ".court.json", ".phonecall.json", ".labels.json", ".shots.json", ".story.json", ".ending.json").forEach { suffix ->
            File(r.video.parentFile, r.video.nameWithoutExtension + suffix).delete()
        }
    }

    private fun displayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    /**
     * The empty court in colour for placing the corners, from a few frames across the video with
     * the middle value of each pixel taken, so players walk out of the picture as they do in the
     * grey background the calls use. Half size: it is only looked at. Null when frames cannot be read.
     */
    private fun colourPreview(context: Context, uri: Uri, durationUs: Long?, rotation: Int, width: Int, height: Int): Bitmap? = runCatching {
        val dur = durationUs?.takeIf { it > 0 } ?: return null
        val sideways = rotation % 180 != 0
        val w = (if (sideways) height else width) / 2
        val h = (if (sideways) width else height) / 2
        val frames = MediaMetadataRetriever().use { r ->
            r.setDataSource(context, uri)
            (0 until PREVIEW_FRAMES).mapNotNull { i ->
                r.getScaledFrameAtTime(dur * (2 * i + 1) / (2 * PREVIEW_FRAMES), MediaMetadataRetriever.OPTION_CLOSEST_SYNC, w, h)
            }
        }.map { f ->
            // The retriever turns frames upright; one that comes back sideways is turned here.
            val turned = if (sideways && (f.width > f.height) != (w > h)) {
                Bitmap.createBitmap(f, 0, 0, f.width, f.height, Matrix().apply { postRotate(rotation.toFloat()) }, true)
            } else f
            if (turned.width == w && turned.height == h) turned else Bitmap.createScaledBitmap(turned, w, h, true)
        }
        if (frames.isEmpty()) return null
        val px = frames.map { f -> IntArray(w * h).also { f.getPixels(it, 0, w, 0, 0, w, h) } }
        val out = IntArray(w * h)
        val c = IntArray(px.size)
        fun middle(shift: Int, i: Int): Int {
            for (k in px.indices) c[k] = (px[k][i] shr shift) and 0xFF
            c.sort()
            return c[c.size / 2]
        }
        for (i in out.indices) out[i] = (0xFF shl 24) or (middle(16, i) shl 16) or (middle(8, i) shl 8) or middle(0, i)
        Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }.getOrNull()

    private const val PREVIEW_FRAMES = 7

    private fun upright(g: GrayFrame, rotation: Int): Bitmap {
        val px = IntArray(g.width * g.height) { i ->
            val v = g.pixels[i].toInt() and 0xFF
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        val flat = Bitmap.createBitmap(px, g.width, g.height, Bitmap.Config.ARGB_8888)
        if (rotation % 360 == 0) return flat
        return Bitmap.createBitmap(flat, 0, 0, g.width, g.height, Matrix().apply { postRotate(rotation.toFloat()) }, true)
    }

    private const val INFO = "import.json"
    private const val TRACK_ONLY = "track"
    private const val SESSION = "session.json"

    /**
     * One analysed video and the rallies called in it, in the order they were played; for a video
     * followed without a court, its [shots] instead.
     */
    class Past(
        val dir: File,
        val name: String,
        val created: Long,
        val fps: Int,
        val rallies: List<Found>,
        val linesFound: Boolean,
        val trackOnly: Boolean = false,
        val shots: List<Shot> = emptyList(),
        /** How each followed rally went, keyed by [storyKey] of its first shot; told only for analysed videos. */
        val stories: Map<String, com.courtcommander.court.RallyStory> = emptyMap(),
        /** A day of Play's own pieces rather than an uploaded video: deleting it keeps the clips. */
        val session: Boolean = false,
    )

    /**
     * A shot followed without a court: the piece of video it is in, the shuttle's path in that piece's
     * stored pixels, and how the stored frames turn to stand upright.
     */
    class Shot(
        val video: File,
        val fps: Double,
        val width: Int,
        val height: Int,
        val rotation: Int,
        val track: com.courtcommander.court.ShuttleTrack,
        /** Seconds into the original video. */
        val atSeconds: Double,
    )

    /** A called rally and how far into the original video it starts, in seconds. */
    class Found(val rally: SavedRally, val call: RallyCall, val atSeconds: Int)

    /** Blocking: reads every call file. Leftovers from an import that was stopped or never got its corners are cleared. */
    fun list(context: Context): List<Past> {
        val activeDir = job?.dir
        return importsDir(context).listFiles().orEmpty().filter { it.isDirectory }.mapNotNull { dir ->
            val info = File(dir, INFO)
            if (!info.exists()) {
                if (dir != activeDir && !busy) dir.deleteRecursively()
                return@mapNotNull null
            }
            val o = runCatching { JSONObject(info.readText()) }.getOrNull() ?: return@mapNotNull null
            // A Play session lists the pieces where Play filmed them; its own folder holds no video.
            val session = sessionPieces(dir)
            val pieces = session?.keys?.filter { it.exists() }
                ?: dir.listFiles { f -> f.extension == "mp4" }.orEmpty().sortedBy { it.name }
            val startOf = { f: File -> session?.get(f) ?: pieceStartSeconds(f.name) ?: 0 }
            // Pieces never checked, because the app was closed mid-analysis, would otherwise sit there for good.
            if (session == null && dir != activeDir && !busy) {
                pieces.map(::SavedRally)
                    .filter { !File(it.video.parentFile, it.video.nameWithoutExtension + ".phonecall.json").exists() && !shotsFile(it.video).exists() }
                    .forEach(::deletePiece)
            }
            if (o.optString("mode") == TRACK_ONLY) {
                return@mapNotNull Past(dir, o.optString("name", "Video"), o.optLong("created"), o.optInt("fps"), emptyList(), true, trackOnly = true, shots = shotsIn(pieces, o, startOf))
            }
            val rallies = pieces.filter { it.exists() }
                .map(::SavedRally)
                .mapNotNull { r -> r.phoneCall?.let { r to it } }
                .mapIndexed { i, (r, c) -> Found(r, c.copy(rally = i + 1), startOf(r.video)) }
            Past(
                dir, o.optString("name", "Video"), o.optLong("created"), o.optInt("fps"), rallies, o.optBoolean("lines_found", true),
                shots = shotsIn(pieces.filter { it.exists() }, o, startOf, if (session != null) ::videoShape else null), stories = storiesIn(pieces.filter { it.exists() }), session = session != null,
            )
        }.sortedByDescending { it.created }
    }

    /** A Play session's pieces and the second each starts at, from its list; null for an uploaded video. */
    private fun sessionPieces(dir: File): Map<File, Int>? {
        val a = runCatching { JSONArray(File(dir, SESSION).readText()) }.getOrNull() ?: return null
        return (0 until a.length()).map { a.getJSONObject(it) }.associate { File(it.getString("path")) to it.getInt("t") }
    }

    /**
     * Turns the pieces Play filmed on one day into an analysed video, so the match is watched shot by
     * shot as an uploaded one is: speeds, hitters, the court map and 3D. The pieces stay where Play
     * keeps them (History and the full match still list them); only what they lack is worked out, so
     * pieces Play already followed live only need their hitters found. Pieces with no play are left
     * out. Opening the same day again adds the pieces filmed since.
     */
    /** Stored width, height and how far the picture turns to stand upright. */
    internal fun videoShape(video: File): Triple<Int, Int, Int> = runCatching {
        MediaMetadataRetriever().run {
            try {
                setDataSource(video.absolutePath)
                Triple(
                    extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)!!.toInt(),
                    extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)!!.toInt(),
                    extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0,
                )
            } finally { release() }
        }
    }.getOrDefault(Triple(1920, 1080, 0))

    /**
     * A day of Play's pieces as one followed match, read from the shots and stories Play saved beside
     * each piece; nothing is analysed, so it opens at once. Null when no piece kept its shots.
     * [videos]: each piece and when it was filmed (epoch ms). Blocking; run it off the main thread.
     */
    internal fun dayPast(name: String, videos: List<Pair<File, Long>>): Past? {
        val kept = videos.filter { shotsFile(it.first).exists() }.sortedBy { it.second }
        val first = kept.firstOrNull() ?: return null
        val (w, h, rotation) = videoShape(first.first)
        val o = JSONObject().put("fps", fpsFromName(first.first) ?: 240).put("width", w).put("height", h).put("rotation", rotation)
        val starts = kept.associate { (f, t) -> f to ((t - first.second) / 1000).toInt() }
        val pieces = kept.map { it.first }
        return Past(
            first.first.parentFile!!, name, first.second, o.getInt("fps"), emptyList(), true,
            shots = shotsIn(pieces, o, { starts[it] ?: 0 }, ::videoShape), stories = storiesIn(pieces), session = true,
        )
    }

    /**
     * [again]: check every piece afresh, looking at every frame and carrying unseen landings to the
     * floor, even those Play already followed live (often at a lower frame rate while the phone was
     * warm). A piece the fresh check finds nothing in keeps what it had.
     */
    fun openSession(context: Context, name: String, key: String, videos: List<Pair<File, Long>>, again: Boolean = false) {
        if (busy || videos.isEmpty()) return
        val app = context.applicationContext
        cancelled = false
        found = 0
        progress = 0f
        status = "Getting the match ready"
        stage = Stage.CALLING
        worker.execute {
            val r = runCatching { analyseSession(app, name, key, videos.sortedBy { it.second }, again) }
            main.post {
                r.onSuccess { stage = Stage.IDLE }.onFailure {
                    status = it.message ?: "The match could not be analysed"
                    stage = Stage.FAILED
                }
            }
        }
    }

    private fun analyseSession(context: Context, name: String, key: String, videos: List<Pair<File, Long>>, again: Boolean) {
        trace(context, "start $key pieces=${videos.size} again=$again")
        val dir = File(importsDir(context), "play-$key").apply { mkdirs() }
        val first = videos.first()
        val fps = fpsFromName(first.first) ?: 240
        val court = runCatching { JSONObject(SavedRally(first.first).court.readText()) }.getOrNull()
        val (w, h, rotation) = videoShape(first.first)
        val singles = court?.optString("mode") == "singles"
        File(dir, INFO).writeText(
            JSONObject().put("name", name).put("fps", fps).put("singles", singles).put("created", first.second)
                .put("lines_found", true).put("rotation", rotation).put("width", w).put("height", h).toString(),
        )
        val sigma = ShuttleType.fallSpeedSigma(context)
        val finder = runCatching { PoseFinder(context) }.getOrNull()
        // Named after when the match began, so checking it again replaces its movement rather than adding to it.
        val moves = MovementLog.Analysed(context, first.second)
        val namer = com.courtcommander.court.PlayerNamer()
        val kept = JSONArray()
        var before: Pair<File, Long>? = null
        try {
            for ((i, piece) in videos.withIndex()) {
                if (cancelled) break
                val (video, at) = piece
                post("Checking piece ${i + 1} of ${videos.size}", i.toFloat() / videos.size)
                val rally = SavedRally(video)
                // Only a piece filmed straight after the one before can lend it its last moments.
                val joined = before?.takeIf { (at - it.second) in 1..(MatchFootage.PIECE_SECONDS + 3) * 1000L }?.first
                val had = shotsFile(video).exists()
                var shots = if (had && !again) 1 else 0
                if (shots == 0) {
                    runCatching {
                        PhoneCaller.call(
                            rally, requireLanding = true, before = joined, borrowSeconds = PIECE_BORROW_S,
                            owner = if (i < videos.lastIndex) ShotOwner.ENDS_HERE_MORE_TO_COME else ShotOwner.ENDS_HERE, predictHidden = true, fallSpeedSigma = sigma,
                            onShots = { s -> shots = s.size; if (s.isNotEmpty()) writeShots(video, s) },
                            onStories = { s -> if (s.isNotEmpty()) StoryFile.write(storyFile(video), s) },
                        ) { f -> post(fraction = ((i + f) / videos.size).toFloat()) }
                    }.onFailure { trace(context, "${video.name}: ${it.javaClass.simpleName} ${it.message}") }
                }
                val story = StoryFile.read(storyFile(video))
                if (finder != null && !cancelled && story.isNotEmpty() && story.all { s -> s.shots.all { it.players.isEmpty() } }) {
                    post("Finding who hit each shot in piece ${i + 1} of ${videos.size}", (i + 0.95f) / videos.size)
                    runCatching { AnalyseHitters.name(finder, rally, joined, doubles = !singles) }
                }
                if (finder != null && !cancelled) {
                    post("Following the players in piece ${i + 1} of ${videos.size}", (i + 0.97f) / videos.size)
                    runCatching { followPlayers(finder, rally, !singles, namer, (at - first.second) / 1000.0, moves, i) }
                }
                if (shots == 0 && had) shots = 1
                if (shots > 0) {
                    kept.put(JSONObject().put("path", video.absolutePath).put("t", ((at - first.second) / 1000).toInt()))
                    main.post { found++ }
                }
                before = piece
                // Written as it goes, so a stopped analysis still shows what it got through.
                File(dir, SESSION).writeText(kept.toString())
            }
        } finally {
            finder?.close()
            trace(context, "end $key cancelled=$cancelled kept=${kept.length()}")
        }
    }

    /**
     * A line about a long analysis, beside the clips where a laptop can read it: the session log is
     * private to the app, and a check that silently does nothing cannot otherwise be told apart from one still going.
     */
    private fun trace(context: Context, line: String) {
        runCatching { File(context.getExternalFilesDir(null), "analyse_trace.txt").appendText("${java.util.Date()} $line\n") }
    }
    fun delete(past: Past) = past.dir.deleteRecursively()
}

/** Finds a rally's story from its first shot: the piece it is in, and the frame that shot starts at. */
internal fun storyKey(video: File, firstFrame: Int) = "${video.name}:$firstFrame"

/** Seconds into the original video that a piece named like p003-t16-240fps.mp4 starts at. */
internal fun pieceStartSeconds(name: String): Int? = Regex("-t(\\d+)").find(name)?.groupValues?.get(1)?.toIntOrNull()

/**
 * Decides where pieces start while a video is copied: never before the first key frame, and a
 * new piece at the first key frame once the current piece has run [pieceUs].
 */
internal class PieceClock(private val pieceUs: Long) {
    enum class Step { SKIP, NEW, SAME }

    private var start: Long? = null

    fun next(timeUs: Long, sync: Boolean): Step {
        val s = start
        if (s == null) {
            if (!sync) return Step.SKIP
            start = timeUs
            return Step.NEW
        }
        if (sync && timeUs - s >= pieceUs) {
            start = timeUs
            return Step.NEW
        }
        return Step.SAME
    }
}

/**
 * A point given as fractions of the upright picture, in the stored frame's pixels. [rotation] is
 * how far the stored frame is turned clockwise to stand upright, as a video's metadata says.
 */
internal fun displayToBuffer(x: Float, y: Float, width: Int, height: Int, rotation: Int): Pixel = when (((rotation % 360) + 360) % 360) {
    90 -> Pixel(y.toDouble() * width, (1.0 - x) * height)
    180 -> Pixel((1.0 - x) * width, (1.0 - y) * height)
    270 -> Pixel((1.0 - y) * width, x.toDouble() * height)
    else -> Pixel(x.toDouble() * width, y.toDouble() * height)
}

/** The inverse of [displayToBuffer]: a stored-frame pixel as fractions of the upright picture. */
internal fun bufferToDisplay(p: Pixel, width: Int, height: Int, rotation: Int): Offset {
    val u = (p.u / width).toFloat()
    val v = (p.v / height).toFloat()
    return when (((rotation % 360) + 360) % 360) {
        90 -> Offset(1f - v, u)
        180 -> Offset(1f - u, 1f - v)
        270 -> Offset(v, 1f - u)
        else -> Offset(u, v)
    }
}

/** The usual filming rate nearest to a measured one: phones film at 30, 60, 120 or 240. */
internal fun nearestFps(measured: Double): Int =
    listOf(30, 60, 120, 240).minBy { abs(ln(it / measured.coerceAtLeast(1.0))) }
