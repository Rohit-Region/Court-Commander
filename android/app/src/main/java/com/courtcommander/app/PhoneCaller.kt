package com.courtcommander.app

import com.courtcommander.capture.FrameDecoder
import com.courtcommander.court.CameraPose
import com.courtcommander.court.CourtRefine
import com.courtcommander.court.FlightFit
import com.courtcommander.court.GrayFrame
import com.courtcommander.court.Lighting
import com.courtcommander.court.Mode
import com.courtcommander.court.Physics
import com.courtcommander.court.Pixel
import com.courtcommander.court.FollowPipeline
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Calls a saved rally on the phone itself, with the same pipeline the laptop
 * runs: background from 25 sampled frames, then every frame through the
 * shuttle detector and tracker, then the flight fit and the call. The work
 * is spread over the phone's cores, and while the shuttle is being followed
 * only the area around it is searched; neither changes the answer. The answer
 * is written beside the clip as NAME.phonecall.json, in the server's format,
 * so the phone's and the laptop's calls can be compared rally by rally.
 *
 * The tapped corners are snapped onto the painted lines first, exactly as
 * the laptop does.
 */
object PhoneCaller {
    /** Lines shifting more than this since Save court means the phone moved; snapping itself is good to well under a pixel. */
    private const val MOVED_PX = 3.0

    /** How much of the previous segment to read: an approach is about 30 frames at 240 fps, so plenty to spare. */
    private const val BORROW_S = 0.75

    // A flight last seen this close to a cut may still be in the air there: the tracker loses the
    // shuttle for a frame or two often enough.
    private const val CUT_TOUCH_S = 0.15

    /** Frames of the clip the moved check builds its picture of the lines from, when the call itself used the empty court. */
    private const val MOVED_SAMPLES = 7

    // A shuttle that matters is over the court or just outside a line; clears in a high hall top out
    // around 8 m, and the roof above that is never searched.
    private const val FOOTAGE_MARGIN_M = 1.5
    private const val FOOTAGE_HEIGHT_M = 9.0

    // Unsure paths answered by the phone itself per piece: each costs a flight fit.
    private const val MAX_SELF_PER_PIECE = 4

    /**
     * Answers unsure paths itself where independent checks agree ([com.courtcommander.court.SelfAnswer])
     * and teaches the hall from them; returns the ones it could not answer, for a person.
     */
    private fun answerItself(
        chains: com.courtcommander.court.ShuttleChains,
        unsure: List<com.courtcommander.court.ShuttleChains.Unsure>,
        cam: CameraPose,
        vt: Double,
        rate: Double,
        width: Int,
        lowRate: Boolean,
    ): List<com.courtcommander.court.ShuttleChains.Unsure> {
        val sure = chains.flights()
        val band = if (lowRate) null else HallLearning.colourBand()
        val left = ArrayList<com.courtcommander.court.ShuttleChains.Unsure>()
        for ((n, item) in unsure.withIndex()) {
            if (n >= MAX_SELF_PER_PIECE) { left += item; continue }
            val track = com.courtcommander.court.ShuttleTrack(item.frames, item.u, item.v, rate)
            val votes = com.courtcommander.court.SelfAnswer.Votes(
                physics = com.courtcommander.court.SelfAnswer.physics(track, cam, vt),
                colour = com.courtcommander.court.SelfAnswer.colour(item.colour, band?.first, band?.second),
                // The next shot leaves the racket a fraction of a second after the last one arrives, nearby.
                rally = com.courtcommander.court.SelfAnswer.rally(
                    item.frames.first(), item.frames.last(),
                    com.courtcommander.court.Pixel(item.u.first(), item.v.first()), com.courtcommander.court.Pixel(item.u.last(), item.v.last()),
                    sure, (RALLY_JOIN_S * rate).toInt(), RALLY_JOIN_PX * width / 1920.0,
                ),
            )
            val answer = votes.answer()
            if (answer != null) HallLearning.selfAnswer(item.features, answer, lowRate, item.rule) else left += item
        }
        return left
    }

    private const val RALLY_JOIN_S = 0.25
    private const val RALLY_JOIN_PX = 150.0

    // At most this many unsure paths a piece, and a picture pass no more often than this.
    private const val MAX_REVIEW_PER_PIECE = 2
    private const val REVIEW_GAP_MS = 60_000L
    @Volatile private var reviewedAt = 0L

    /**
     * Saves unsure paths for a person to answer: the picture at the middle of each path, cut round it,
     * with the path drawn on. [borrowed] frames of the piece before come first in the path's numbering.
     */
    private fun saveForReview(video: File, unsure: List<com.courtcommander.court.ShuttleChains.Unsure>, borrowed: Int, lowRate: Boolean) {
        val now = android.os.SystemClock.uptimeMillis()
        if (unsure.isEmpty() || now - reviewedAt < REVIEW_GAP_MS) return
        reviewedAt = now
        val picks = unsure.take(MAX_REVIEW_PER_PIECE).mapNotNull { item ->
            val frame = item.frames[item.frames.size / 2] - borrowed
            if (frame >= 0) frame to item else null
        }
        if (picks.isEmpty()) return
        val wanted = picks.map { it.first }.toSet()
        runCatching {
            FrameDecoder.decodeColour(video, wanted = { it in wanted }) { i, w, h, y, u, v ->
                for ((f, item) in picks) if (f == i) HallLearning.addUnsure(item.features, item.score, reviewPicture(w, h, y, u, v, item), lowRate, item.rule)
            }
        }
    }

    /** A square round the path's middle, in colour, the path's sightings marked, enlarged to be judged by eye. */
    private fun reviewPicture(w: Int, h: Int, y: ByteArray, u: ByteArray, v: ByteArray, item: com.courtcommander.court.ShuttleChains.Unsure): android.graphics.Bitmap {
        val m = item.frames.size / 2
        val side = REVIEW_SIDE_PX
        val x0 = (item.u[m].toInt() - side / 2).coerceIn(0, maxOf(0, w - side))
        val y0 = (item.v[m].toInt() - side / 2).coerceIn(0, maxOf(0, h - side))
        val cw = w / 2
        val px = IntArray(side * side)
        for (j in 0 until side) for (k in 0 until side) {
            val xx = (x0 + k).coerceAtMost(w - 1)
            val yy = (y0 + j).coerceAtMost(h - 1)
            // Limited-range video colour to screen colour.
            val c = 1.164 * ((y[yy * w + xx].toInt() and 0xFF) - 16)
            val d = (u[(yy / 2) * cw + xx / 2].toInt() and 0xFF) - 128
            val e = (v[(yy / 2) * cw + xx / 2].toInt() and 0xFF) - 128
            val r = (c + 1.596 * e).toInt().coerceIn(0, 255)
            val g = (c - 0.392 * d - 0.813 * e).toInt().coerceIn(0, 255)
            val b = (c + 2.017 * d).toInt().coerceIn(0, 255)
            px[j * side + k] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        // The path's sightings as small magenta dots, so it is clear which spot is asked about.
        for (i in item.frames.indices) {
            val k = item.u[i].toInt() - x0
            val j = item.v[i].toInt() - y0
            if (k in 1 until side - 1 && j in 1 until side - 1) for (dj in -1..1) for (dk in -1..1) px[(j + dj) * side + k + dk] = 0xFFFF2DD2.toInt()
        }
        val small = android.graphics.Bitmap.createBitmap(px, side, side, android.graphics.Bitmap.Config.ARGB_8888)
        return android.graphics.Bitmap.createScaledBitmap(small, REVIEW_SHOWN_PX, REVIEW_SHOWN_PX, false)
    }

    private const val REVIEW_SIDE_PX = 200
    private const val REVIEW_SHOWN_PX = 400

    // Filmed at this rate or less, the shuttle is a streak: see ShuttleChains.streaks.
    const val LOW_RATE_FPS = 60.0

    /** How many frames of the piece before come first in a call's frame numbering. */
    internal fun borrowedFrames(beforeTotal: Int, fps: Double, borrowSeconds: Double = BORROW_S): Int = minOf(beforeTotal, (fps * borrowSeconds).toInt())

    fun phoneCallFile(rally: SavedRally) = File(rally.video.parentFile, rally.video.nameWithoutExtension + ".phonecall.json")

    /** Blocking; run it off the main thread. [progress] gets a fraction 0..1. */
    /** A segment of continuous recording in which the shuttle never came to rest: no rally ended there. */
    class NoLanding(val framesTracked: Int) : Exception("no landing in this clip")

    /**
     * [requireLanding] is for automatic rally detection: a clip in which the shuttle never comes to
     * rest on the floor holds play still going on, or no play, and must not produce a call.
     *
     * [emptyCourt], the background of the empty court at the clip's size, saves the pass over the
     * clip that the background is otherwise built from, the slowest part after detection itself.
     * The row gain takes up a change of exposure since then; anything moved on the court since then
     * is not taken up, so the call can differ slightly from the laptop's.
     */
    fun call(
        rally: SavedRally,
        onMoved: (Double) -> Unit = {},
        requireLanding: Boolean = false,
        emptyCourt: GrayFrame? = null,
        /**
         * The segment filmed just before this one, in automatic rallies. Its last moments are read
         * first, so a landing right at the start of this segment still has its approach.
         */
        before: File? = null,
        /** Seconds of [before] read first; the whole of it when a missed rally is being looked for. */
        borrowSeconds: Double = BORROW_S,
        /** A landing in the borrowed frames counts too, as when checking a rally the automatic pass missed. */
        landingInBorrowed: Boolean = false,
        /** Which of the shots seen across the join this clip reports as its own. */
        owner: ShotOwner = ShotOwner.STARTS_HERE,
        /**
         * When the landing itself was not seen, carry the last flight on to the floor instead of giving
         * up, with the error bar widened for the unseen part. [fallSpeedSigma] is how far the fall speed
         * in use may be off. Only for a rally a player asked about: mid-rally, a low return looks the same.
         */
        predictHidden: Boolean = false,
        fallSpeedSigma: Double = 0.4,
        /**
         * Every shot followed in this clip's own frames, given before any landing is looked for, so a
         * clip that gets no call still shows its play.
         */
        onShots: (List<com.courtcommander.court.ShuttleTrack>) -> Unit = {},
        /**
         * The story of every rally in this clip's own shots: each shot's speed, angle and height over
         * the net, and how the rally ended. Told only when asked for: each shot is fitted in 3D.
         */
        onStories: ((List<com.courtcommander.court.RallyStory>) -> Unit)? = null,
        /**
         * The same stories, to be told later: given a function that fits them, for a live call that
         * must not wait for every shot to be fitted. Run it after the call is shown.
         */
        storyLater: ((() -> List<com.courtcommander.court.RallyStory>) -> Unit)? = null,
        /**
         * Look at every [stride]th frame only: a phone that falls behind live play catches up at a
         * lower frame rate rather than calling every rally minutes late.
         */
        stride: Int = 1,
        progress: (Double) -> Unit = {},
    ): RallyCall {
        val started = System.nanoTime()
        // Seconds per stage, saved with the call: the only way to see where a phone spends its time.
        val stages = JSONObject()
        var mark = started
        fun lap(name: String) {
            val now = System.nanoTime()
            stages.put(name, Math.round((now - mark) / 1e7) / 100.0)
            mark = now
        }
        val court = JSONObject(rally.court.readText())
        val size = court.getJSONArray("size")
        val width = size.getInt(0)
        val height = size.getInt(1)
        val taps = pixels(court.getJSONArray("corners"))
        val mode = if (court.optString("mode") == "singles") Mode.SINGLES else Mode.DOUBLES
        val vt = court.optDouble("vt", Physics.DEFAULT_VT)
        // Find the shuttle by its yellow, not its brightness: in a hall with players the brightest
        // moving things are shirts and glare, and a yellow nylon shuttle is the only thing that colour.
        val yellowShuttle = court.optString("shuttle_colour", ShuttleColour.YELLOW.key) == ShuttleColour.YELLOW.key
        val (fps, exposure) = frameTiming(rally.frames) ?: ((fpsFromName(rally.video) ?: 240).toDouble() to 0.0)

        val total = FrameDecoder.frameCount(rally.video) ?: FrameDecoder.decode(rally.video, { false }) { _, _, _, _ -> }
        // The phone's cores share the background and the detection, a frame each; one is left
        // for the decoder's thread, which copies frames out and puts each frame's blobs to the
        // tracker in order.
        val threads = maxOf(1, Runtime.getRuntime().availableProcessors() - 1)
        val fromEmptyCourt = emptyCourt != null && emptyCourt.width == width && emptyCourt.height == height
        val background = if (fromEmptyCourt) {
            emptyCourt!!
        } else {
            val picks = Lighting.backgroundSampleIndices(total).toSet()
            val samples = ArrayList<GrayFrame>(picks.size)
            FrameDecoder.decode(rally.video, { it in picks }) { _, w, h, luma -> samples += GrayFrame.fromVideoLuma(w, h, luma) }
            lap("decode_samples")
            progress(0.1)
            // About 50 MB of samples at 1080p, dropped as soon as the background is built.
            Lighting.background(samples, threads).also { lap("background") }
        }
        // Snap the taps onto the painted lines on the empty-court background, as the laptop does:
        // a tap a few pixels off is several centimetres at the far baseline.
        // Corners saved after the court snapshot already sit on the lines, so the call uses them as
        // they are; snapping again would add seconds to every call. Taps that were never snapped
        // are snapped here, as the laptop does.
        val snapped = court.optBoolean("snapped")
        val corners = if (snapped) taps else CourtRefine.refineCorners(background.width, background.height, background.pixels, taps)
        lap("snap_corners")
        val cam = CameraPose.fromCorners(
            corners, width, height,
            if (court.has("net_post_tops")) null else court.optDouble("focal_px").takeIf { !it.isNaN() },
            court.optJSONArray("net_post_tops")?.let(::pixels),
            lensBend(court),
        )
        // Frames go to the detector as the decoder's luma, unconverted: it reads them through the
        // same table GrayFrame.fromVideoLuma uses, only where it looks.
        val pipeline = if (yellowShuttle) null else FollowPipeline(background, fps / stride, threads, videoLuma = true)
        // A few frame arrays passed round and reused: a fresh 2 MB array per frame keeps the
        // garbage collector busy for a whole rally.
        val spare = ArrayDeque<ByteArray>()
        // The empty court cannot show the phone moving since it was taken, so a few of this clip's
        // frames are kept for the check that does.
        val movedPicks = if (fromEmptyCourt) Lighting.backgroundSampleIndices(total, MOVED_SAMPLES).toSet() else emptySet()
        val movedSamples = ArrayList<GrayFrame>()
        var decoderWait = 0L
        var detectWait = 0L
        fun <T> timed(block: () -> T): T {
            val t0 = System.nanoTime()
            return block().also { detectWait += System.nanoTime() - t0 }
        }
        // Frames borrowed from the end of the previous segment come first, numbered from 0; this
        // clip's frames follow them, so the tracker sees one continuous flight across the join.
        val beforeTotal = before?.takeIf { it.exists() }?.let { FrameDecoder.frameCount(it) } ?: 0
        val borrowed = borrowedFrames(beforeTotal, fps, borrowSeconds)
        // Frames are numbered across the join; with a stride, the trackers see every stride-th of
        // them as consecutive frames at the lower rate, and their tracks are put back on the real
        // frame numbers and rate for the fit.
        fun looked(combined: Int) = combined % stride == 0
        fun real(t: com.courtcommander.court.ShuttleTrack) =
            if (stride == 1) t else com.courtcommander.court.ShuttleTrack(IntArray(t.size) { t.frames[it] * stride }, t.u, t.v, fps)
        /** Hands this clip's own shots to the caller, with their stories now or for later. */
        fun report(shots: List<com.courtcommander.court.ShuttleTrack>) {
            val own = ownShots(shots, borrowed, owner, combinedFrames = borrowed + total, touch = (fps * CUT_TOUCH_S).toInt())
            onShots(own)
            // Play seen in the borrowed frames just before the first shot of this clip: that shot is
            // mid-rally, not a serve.
            val firstStart = own.minOfOrNull { it.frames.first() + borrowed }
            val continues = firstStart != null && shots.any { s ->
                s.frames.first() < firstStart && firstStart - s.frames.last() <= com.courtcommander.court.RallyStory.RALLY_GAP_S * fps
            }
            // With a side phone: its sightings of each shot, for fitting the shot with both views.
            val side = SideFusion.provider(rally.frames)
            val tell = {
                com.courtcommander.court.RallyStory.group(own).mapIndexed { i, g ->
                    com.courtcommander.court.RallyStory.tell(g, cam, mode, vt, fallSpeedSigma, exposure, side = side)
                        .let { if (i == 0 && continues) it.copy(startsRally = false) else it }
                }
            }
            onStories?.invoke(tell())
            storyLater?.invoke(tell)
        }
        val track = if (pipeline == null) {
            val lowRate = fps <= LOW_RATE_FPS
            // Which hall this is, from its empty court: what is learned belongs to that hall alone.
            HallLearning.useHall(com.courtcommander.court.HallPrint.of(background))
            // The shuttle's colour as this hall's lights show it, once enough sure flights have taught it.
            val detector = com.courtcommander.court.YellowShuttleDetector(width, height, limits = if (lowRate) com.courtcommander.court.ColourLimits.DEFAULT else HallLearning.limits())
            // Only where play happens: the court, a step round it, and as high as a clear goes.
            detector.searchOnly(com.courtcommander.court.CourtArea.box(cam, FOOTAGE_MARGIN_M, FOOTAGE_HEIGHT_M))
            val still = com.courtcommander.court.StillSpots(width, height, fps / stride)
            // Distances scale with the long side, as for Track only: a portrait video is as sharp as a landscape one.
            // A video filmed at 60 fps or less (an imported phone video) shows the shuttle as a blurred
            // streak, judged by the plain low-rate rules; the Razr's own 240 fps pieces never are.
            val chains = com.courtcommander.court.ShuttleChains(
                fps / stride, maxOf(width, height), streaks = lowRate, model = HallLearning.model,
                lowRateModel = if (lowRate) HallLearning.lowRateModel else null,
            )
            if (borrowed > 0) {
                val skip = beforeTotal - borrowed
                FrameDecoder.decodeColour(before!!, wanted = { it >= skip && looked(it - skip) }) { i, _, _, y, u, v ->
                    timed { chains.add((i - skip) / stride, still.keep(detector.detect(y, u, v))) }
                }
            }
            FrameDecoder.decodeColour(rally.video, wanted = { looked(it + borrowed) || it in movedPicks }) { i, w, h, y, u, v ->
                if (i in movedPicks) movedSamples += GrayFrame.fromVideoLuma(w, h, y)
                if (looked(i + borrowed)) timed { chains.add((i + borrowed) / stride, still.keep(detector.detect(y, u, v))) }
                if (i % 50 == 0) progress(0.1 + 0.85 * i / total)
            }
            if (!lowRate) {
                HallLearning.learnSure(chains.sureColours())
                val left = answerItself(chains, chains.unsure(), cam, vt, fps / stride, width, lowRate = false)
                // Pictures for a person need a second pass over the piece: only with time to spare.
                if (stride == 1) saveForReview(rally.video, left, borrowed, lowRate = false)
            } else {
                // A normal-speed video teaches the low-rate model: no colour check (a streak's colour
                // is not a sharp shuttle's), so the phone answers only where physics and the rally agree.
                val left = answerItself(chains, chains.lowRateCandidates(), cam, vt, fps / stride, width, lowRate = true)
                if (stride == 1) saveForReview(rally.video, left, borrowed, lowRate = true)
            }
            report(chains.flights().map(::real))
            real(chains.track())
        } else {
            try {
                if (borrowed > 0) {
                    val skip = beforeTotal - borrowed
                    FrameDecoder.decode(
                        before!!,
                        wanted = { it >= skip && looked(it - skip) },
                        buffer = { size -> spare.removeFirstOrNull()?.takeIf { it.size == size } ?: ByteArray(size) },
                    ) { i, w, h, luma ->
                        timed { pipeline.add((i - skip) / stride, GrayFrame(w, h, luma)) { spare.addLast(it.pixels) } }
                    }
                }
                FrameDecoder.decode(
                    rally.video,
                    wanted = { looked(it + borrowed) || it in movedPicks },
                    buffer = { size -> spare.removeFirstOrNull()?.takeIf { it.size == size } ?: ByteArray(size) },
                    waited = { decoderWait += it },
                ) { i, w, h, luma ->
                    if (i in movedPicks) movedSamples += GrayFrame.fromVideoLuma(w, h, luma)
                    if (looked(i + borrowed)) timed { pipeline.add((i + borrowed) / stride, GrayFrame(w, h, luma)) { spare.addLast(it.pixels) } }
                    else spare.addLast(luma)
                    if (i % 50 == 0) progress(0.1 + 0.85 * i / total)
                }
            } catch (t: Throwable) {
                pipeline.cancel()
                throw t
            }
            real(timed { pipeline.finish() }).also { report(com.courtcommander.court.FollowedShots.of(pipeline.tracks().map(::real), width, height)) }
        }
        lap("decode_and_detect")
        val (seenTrack, combinedLanding) = FlightFit.splitAtLanding(track)
        var hidden: com.courtcommander.court.HiddenLanding? = null
        if (requireLanding && (combinedLanding == null || seenTrack.size < FlightFit.MIN_FRAMES)) {
            if (predictHidden) hidden = com.courtcommander.court.HiddenLanding.predict(track, cam, mode, vt, fallSpeedSigma, exposure)
            if (hidden == null) throw NoLanding(track.size)
        }
        val flightTrack = hidden?.track ?: seenTrack
        // A landing inside the borrowed frames belongs to the previous segment, which has its own call.
        if (requireLanding && !landingInBorrowed && combinedLanding != null && combinedLanding < borrowed) throw NoLanding(track.size)
        // Reported against this clip's own frames, so the replay finds it in this video; a landing in
        // the borrowed frames has no frame of its own here, and the slow-motion replay is skipped.
        val landingFrame = combinedLanding?.let { it - borrowed }?.takeIf { it >= 0 }
        // With a side phone, the call's flight is fitted with both views too; its frames count the borrowed ones first.
        val callSide = SideFusion.provider(rally.frames, frameShift = borrowed)?.invoke(flightTrack)
        val flight = hidden?.flight ?: FlightFit.fitTwoView(flightTrack, cam, callSide, vt, exposure, shotStarts = false)
        val call = hidden?.call ?: FlightFit.call(flight, flightTrack, mode)
        val speedLabel = com.courtcommander.court.SpeedLabel.confidence(flight, flightTrack, width, height, vt)
        val trusted = call.verdict != com.courtcommander.court.Verdict.NO_CALL
        lap("fit_and_call")
        progress(1.0)

        val json = JSONObject()
            .put("rally", 0)
            .put("mode", if (mode == Mode.SINGLES) "singles" else "doubles")
            .put("frames_tracked", track.size)
            .put("landing_frame", landingFrame ?: JSONObject.NULL)
            .put("landing_xy_m", JSONArray(listOf(flight.landingX, flight.landingY)))
            .put("flight_xyz_m", com.courtcommander.court.Replay3D.flightPath(flight.p0, flight.v0, vt)?.let { JSONArray(com.courtcommander.court.Replay3D.encode(it).toList()) } ?: JSONObject.NULL)
            .put("phone_xyz_m", cam.position.let { JSONArray(listOf(it.x, it.y, it.z)) })
            .put("call", call.verdict.label)
            .put("margin_cm", Math.round(call.marginM * 1000) / 10.0)
            .put("sigma_cm", Math.round(call.sigmaM * 1000) / 10.0)
            .put("first_speed_kmh", if (trusted) flight.firstSpeedKmh else JSONObject.NULL)
            .put("landing_speed_kmh", if (trusted) flight.landingSpeed * 3.6 else JSONObject.NULL)
            .put("reprojection_rms_px", flight.rmsPx)
            .put("speed_label", if (trusted) speedLabel.key else JSONObject.NULL)
            .put("seconds_to_call", (System.nanoTime() - started) / 1e9)
            .put("on_phone", true)
            .put("stage_seconds", stages)
            .put("background_from", if (fromEmptyCourt) "empty court" else "clip")
            .put("frames_borrowed", borrowed)
            .put("stride", stride)
            // Where decode_and_detect went, on the decoding thread: decoder_wait waiting on the
            // hardware decoder, detect_wait in the detector (labelling in order, and waiting for frames
            // still being measured); the rest is copying frames out. The larger wait sets the pace.
            .put(
                "decode_and_detect_split",
                JSONObject()
                    .put("decoder_wait", seconds(decoderWait))
                    .put("detect_wait", seconds(detectWait))
                    .put("threads", threads)
                    .put("frames_searched_near", pipeline?.nearFrames ?: JSONObject.NULL)
                    .put("frames_searched_whole", pipeline?.fullFrames ?: JSONObject.NULL)
                    .put("detector", if (yellowShuttle) "yellow" else "brightness"),
            )
            .put("frames", total)
            .put("landing_hidden", hidden != null)
            .put("hidden_seconds", hidden?.hiddenSeconds ?: JSONObject.NULL)
            .toString()
        phoneCallFile(rally).writeText(json)
        runCatching { writeLabels(rally, track, flightTrack, combinedLanding, flight, cam, vt, width, height, trusted, borrowed) }
        if (snapped) {
            checkMovedLater(rally, taps, lensBend(court), onMoved) {
                if (fromEmptyCourt) movedSamples.takeIf { it.isNotEmpty() }?.let { Lighting.background(it) } else background
            }
        }
        return RallyCall.fromJson(JSONObject(json))
    }

    private fun seconds(ns: Long) = Math.round(ns / 1e7) / 100.0

    /**
     * Re-finds the court lines in this rally after its call is out, so a bumped tripod is reported
     * without slowing the call down. If the lines moved, the note is added to the saved call too.
     */
    private fun checkMovedLater(rally: SavedRally, saved: List<Pixel>, bend: Double, onMoved: (Double) -> Unit, clipBackground: () -> GrayFrame?) {
        kotlin.concurrent.thread(name = "court-moved-check", isDaemon = true) {
            val now = runCatching {
                val background = clipBackground() ?: return@thread
                // A bent court is found again bent: a straight refit of bowed lines would look like a moved tripod.
                if (bend == 0.0) CourtRefine.refineCorners(background.width, background.height, background.pixels, saved)
                else CourtRefine.refineBent(background.width, background.height, background.pixels, saved, bend).corners
            }.getOrNull() ?: return@thread
            val shift = CourtSnapshot.maxShift(saved, now)
            if (shift <= MOVED_PX) return@thread
            runCatching {
                val file = phoneCallFile(rally)
                file.writeText(JSONObject(file.readText()).put("court_moved_px", shift).toString())
            }
            onMoved(shift)
        }
    }

    /**
     * Training labels for a future shuttle detector, kept beside the clip as NAME.labels.json:
     * where the detector saw the shuttle, and where the fitted flight puts it in every frame of the
     * flight, which also covers frames the detector missed (blur, a player in front). Only trusted
     * fits give flight labels, so a bad fit never teaches the detector wrong positions.
     */
    private fun writeLabels(
        rally: SavedRally,
        track: com.courtcommander.court.ShuttleTrack,
        flightTrack: com.courtcommander.court.ShuttleTrack,
        landingFrame: Int?,
        flight: com.courtcommander.court.Flight,
        cam: CameraPose,
        vt: Double,
        width: Int,
        height: Int,
        trusted: Boolean,
        /** Frames borrowed from the previous segment; labels keep only this clip's frames, renumbered. */
        offset: Int = 0,
    ) {
        val detected = JSONArray()
        for (i in 0 until track.size) {
            if (track.frames[i] >= offset) detected.put(JSONArray(listOf(track.frames[i] - offset, track.u[i], track.v[i])))
        }
        val fitted = JSONArray()
        if (trusted && flightTrack.size > 0) {
            val first = flightTrack.frames.first()
            val last = landingFrame ?: flightTrack.frames.last()
            val frames = (first..last).toList()
            val times = DoubleArray(frames.size) { (frames[it] - first) / flightTrack.fps }
            Physics.simulate(flight.p0, flight.v0, times, vt).forEachIndexed { i, state ->
                val p = cam.project(state.position)
                if (frames[i] >= offset && p.u in 0.0..width.toDouble() && p.v in 0.0..height.toDouble()) {
                    fitted.put(JSONArray(listOf(frames[i] - offset, p.u, p.v, state.position.z)))
                }
            }
        }
        val labels = JSONObject()
            .put("fps", track.fps)
            .put("size", JSONArray(listOf(width, height)))
            .put("detected", detected) // [frame, u, v]
            .put("fitted", fitted) // [frame, u, v, height above the floor in metres]
            .put("landing_frame", landingFrame?.let { it - offset } ?: JSONObject.NULL)
            .put("rms_px", flight.rmsPx)
        File(rally.video.parentFile, rally.video.nameWithoutExtension + ".labels.json").writeText(labels.toString())
    }

    private fun pixels(a: JSONArray) = (0 until a.length()).map { a.getJSONArray(it).let { p -> Pixel(p.getDouble(0), p.getDouble(1)) } }

    /**
     * True capture rate and shutter from the frame log, as pipeline.frame_log does:
     * timestamps sorted, near-duplicates (some drivers report a frame twice) dropped.
     */
    private fun frameTiming(log: File): Pair<Double, Double>? {
        if (!log.exists()) return null
        val rows = log.readLines().drop(1).mapNotNull { line ->
            val c = line.split(",")
            val ts = c.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
            ts to c.getOrNull(1)?.toLongOrNull()
        }
        val ts = rows.map { it.first }.sorted().fold(mutableListOf<Long>()) { acc, t ->
            if (acc.isEmpty() || t - acc.last() > 1_000_000L) acc += t
            acc
        }
        if (ts.size < 3) return null
        val dt = ts.zipWithNext { a, b -> b - a }.sorted()
        val exposures = rows.mapNotNull { it.second }.sorted()
        val exposure = if (exposures.isEmpty()) 0.0 else exposures[exposures.size / 2] / 1e9
        return 1e9 / dt[dt.size / 2] to exposure
    }
}

/** Which clip of a run reports a shot seen across the join between two of them. */
enum class ShotOwner {
    /** The clip it started in: live segments, each called as soon as it is filmed. */
    STARTS_HERE,

    /**
     * The clip it ends in, so a flight across a cut is told once, whole, with its landing; for the
     * last piece of an analysed video.
     */
    ENDS_HERE,

    /** As [ENDS_HERE], with a piece after this one: a flight still in the air at the cut is left to it. */
    ENDS_HERE_MORE_TO_COME,
}

/**
 * This clip's own shots, renumbered from its first own frame; [borrowed] frames of the clip before
 * come first and [combinedFrames] is the count with them. A shot owned by its end that began before
 * this clip has negative frames: they are in the clip before. [touch] frames from a cut count as
 * reaching it, the same on both sides, so the clip before and this one agree on every shot.
 */
internal fun ownShots(
    flights: List<com.courtcommander.court.ShuttleTrack>,
    borrowed: Int,
    owner: ShotOwner = ShotOwner.STARTS_HERE,
    combinedFrames: Int = Int.MAX_VALUE,
    touch: Int = 0,
) = flights.filter {
    when (owner) {
        ShotOwner.STARTS_HERE -> it.frames.first() >= borrowed
        ShotOwner.ENDS_HERE -> it.frames.last() >= borrowed - touch
        ShotOwner.ENDS_HERE_MORE_TO_COME -> it.frames.last() >= borrowed - touch && it.frames.last() < combinedFrames - touch
    }
}.map { com.courtcommander.court.ShuttleTrack(IntArray(it.size) { k -> it.frames[k] - borrowed }, it.u, it.v, it.fps) }

/** The lens's bend saved with a court ([com.courtcommander.court.LensBend]); courts saved before it was measured have none. */
internal fun lensBend(court: JSONObject): Double = court.optDouble("lens_bend", 0.0).takeIf { it.isFinite() } ?: 0.0
