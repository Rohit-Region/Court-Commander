package com.courtcommander.app

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import com.courtcommander.capture.Clip
import com.courtcommander.capture.Recorder
import java.io.File
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * Testing live play at a desk: a video played on the Play screen as if it were the camera.
 *
 * The video is drawn where the camera's picture goes, so live tracking copies it exactly as it copies
 * the camera's; and it records as the camera does, in clips cut from the video, so every clip is checked
 * by the same code as on court. Court setup, Find court, watching, live speeds, rally counts and points
 * all run unchanged. Each Start (and each one-second court snapshot) plays the video from its start.
 */
internal object Replay {
    /**
     * The videos played one after another instead of the camera, as one session: a day's clips, say.
     * Empty for the camera.
     */
    var videos by mutableStateOf<List<File>>(emptyList())
        private set

    /** The first of [videos]: its saved court sets up the replay; null for the camera. */
    val video: File? get() = videos.firstOrNull()

    fun use(file: File?) = useAll(listOfNotNull(file))

    fun useAll(files: List<File>) {
        videos = files
        SessionLog.event("replay", "video" to files.firstOrNull()?.name, "videos" to files.size)
    }

    /** Where a video picked on the phone is copied, so it can be read again and again. */
    fun dir(context: android.content.Context) = File(context.filesDir, "replay").apply { mkdirs() }
}

/** The camera, or the video being replayed in its place. */
@Composable
internal fun FilmingPane(
    choice: Choice,
    events: CameraEvents,
    modifier: Modifier = Modifier,
    overlay: @Composable BoxScope.(Recorder) -> Unit = {},
) {
    val vs = Replay.videos
    if (vs.isNotEmpty()) androidx.compose.runtime.key(vs) { ReplayPane(vs, choice, events, modifier, overlay) }
    else CameraPane(choice, events, modifier, overlay)
}

/** [CameraPane] with a video in place of the camera. */
@Composable
internal fun ReplayPane(
    videos: List<File>,
    choice: Choice,
    events: CameraEvents,
    modifier: Modifier = Modifier,
    overlay: @Composable BoxScope.(Recorder) -> Unit = {},
) {
    val context = LocalContext.current
    val mode = choice.mode
    val outDir = remember { context.getExternalFilesDir(Environment.DIRECTORY_MOVIES)!! }
    val recorder = remember(videos) { ReplayRecorder(videos, outDir, mode.width, mode.height, events) }
    DisposableEffect(recorder) { onDispose { recorder.close() } }
    val turn = rememberViewTurn(choice.routes.firstOrNull()?.cameraId ?: "0", mode.width, mode.height)
    Box(modifier.aspectRatio(turn.uprightWidth.toFloat() / turn.uprightHeight), contentAlignment = Alignment.Center) {
        AndroidView(factory = { ctx ->
            SurfaceView(ctx).apply {
                holder.setFixedSize(mode.width, mode.height)
                // A replay is a session played back: the screen going off would stop it, as it stops the camera.
                keepScreenOn = true
                // Live tracking copies its pictures from here, as from the camera's preview.
                LiveVideo.attach(this, turn.uprightWidth, turn.uprightHeight)
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(h: SurfaceHolder) = Unit
                    override fun surfaceChanged(h: SurfaceHolder, format: Int, w: Int, hgt: Int) {
                        if (w == mode.width && hgt == mode.height) recorder.show(h.surface)
                    }
                    override fun surfaceDestroyed(h: SurfaceHolder) = recorder.hide()
                })
            }
        }, onRelease = { LiveVideo.detach(it) }, update = { LiveVideo.attach(it, turn.uprightWidth, turn.uprightHeight) }, modifier = Modifier.fillMaxSize())
        overlay(recorder)
    }
}

/**
 * Plays [videos] onto the preview one after another at their own speed, over and over while nothing
 * records. Recording starts them from the first and cuts them into clips: one per [setSegments] seconds,
 * one at the end of each video, and the rest at Stop or at the last video's end, each with a frame log
 * like the camera's.
 */
internal class ReplayRecorder(
    private val all: List<File>,
    private val outDir: File,
    private val width: Int,
    private val height: Int,
    private val events: CameraEvents,
) : Recorder {
    private val main = Handler(Looper.getMainLooper())
    private val cutter = Executors.newSingleThreadExecutor { r -> Thread(r, "ReplayCut").apply { isDaemon = true } }
    @Volatile private var surface: Surface? = null
    @Volatile private var player: Thread? = null
    @Volatile private var closed = false

    // Set from the main thread, read by the player thread.
    @Volatile private var rewind = false
    @Volatile private var recording = false
    @Volatile private var stopAsked = false
    @Volatile private var segmentUs: Long? = null

    // The videos that play: [all] less any that cannot be played, set when the picture first shows.
    @Volatile private var videos: List<File> = all
    private val video get() = videos.first()
    private val name get() = if (videos.size == 1) video.name else "${videos.size} videos from ${video.name}"

    // Each source's frame times and frame log, read once.
    private val sources = HashMap<File, Source>()
    private fun source(f: File) = synchronized(sources) { sources.getOrPut(f) { Source.read(f) } }

    fun show(s: Surface) {
        if (surface === s && player?.isAlive == true) return
        surface = s
        // A day's clips can hold one that never finished writing (2 Dec: no video track in it): that one is
        // left out and the rest play. Only the first that plays is looked for here; the rest are read as
        // they come up, since reading every frame time of a whole match (109 videos) took minutes.
        var firstProblem: String? = null
        val first = all.indexOfFirst { f -> problemOf(f)?.also { if (firstProblem == null) firstProblem = it } == null }
        if (first < 0) {
            main.post { events.onState(CamState.ERROR, "Replay: $firstProblem") }
            return
        }
        videos = all.drop(first)
        player = thread(name = "ReplayPlayer", isDaemon = true) { play(s) }
        main.post { events.onState(CamState.READY, "Replay: $name. Set the court, then Start watching: it plays from its start as the camera.") }
    }

    fun hide() {
        if (surface == null) return
        surface = null
        player?.interrupt()
        player = null
        // As the camera does when the screen goes: what was being recorded is lost, and it opens again on return.
        recording = false
        if (!closed) main.post { events.onState(CamState.OPENING, "Replay paused while the app is away") }
    }

    fun close() {
        closed = true
        hide()
        cutter.shutdown()
    }

    override fun startRecording() {
        rewind = true
        stopAsked = false
        recording = true
        segmentStart = 0L
        SessionLog.event("replay_start", "video" to video.name, "videos" to videos.size, "segments_s" to segmentUs?.let { it / 1_000_000 })
        events.onState(CamState.RECORDING, "Recording (replay of $name)")
    }

    override fun stopRecording() {
        if (recording) stopAsked = true
    }

    override fun setSegments(seconds: Int?) {
        segmentUs = seconds?.let { it * 1_000_000L }
    }

    // Where the clip being recorded began, µs from the video's start; reset at each Start.
    @Volatile private var segmentStart = 0L

    /** Why [f] cannot be played, logged once; null when it can. */
    private fun problemOf(f: File): String? {
        val why = runCatching { source(f).problem(width, height) }.getOrElse { "cannot read ${f.name}: ${it.message}" } ?: return null
        if (skipped.add(f)) SessionLog.event("replay_skipped", "video" to f.name, "why" to why)
        return why
    }

    private val skipped = java.util.Collections.synchronizedSet(HashSet<File>())

    private fun play(target: Surface) {
        var index = 0
        try {
            while (!closed && surface === target && !Thread.currentThread().isInterrupted) {
                val file = videos[index]
                // One that cannot play is passed over as though it had ended at once.
                val ended = if (problemOf(file) != null) Ended.END else playOne(target, file)
                if (ended == Ended.END && file in skipped && index != videos.lastIndex) { index++; continue }
                when (ended) {
                    Ended.REWIND -> index = 0
                    Ended.GONE -> return
                    Ended.END -> {
                        val last = index == videos.lastIndex
                        if (recording) {
                            // The end of a video is the end of a clip; the end of the last is as if Stop were tapped.
                            if (file !in skipped) cut(file, segmentStart, Long.MAX_VALUE, last = last)
                            segmentStart = 0L
                            if (last) {
                                recording = false
                                SessionLog.event("replay_end", "video" to video.name, "videos" to videos.size)
                                // Held on the last picture until the next Start.
                                while (!rewind && !closed && surface === target) Thread.sleep(50)
                                index = 0
                            } else index++
                        } else index = (index + 1) % videos.size
                    }
                }
            }
        } catch (_: InterruptedException) {
        } catch (t: Throwable) {
            // A surface taken away (screen off, a rotation) ends this player; a new one starts with the new
            // surface. Only a failure on the surface still shown is the replay's own.
            if (surface === target && !closed) main.post { events.onState(CamState.ERROR, "Replay stopped: ${t.message}") }
        }
    }

    private enum class Ended { END, REWIND, GONE }

    /** Plays [file] from its start onto [target] at its own pace, cutting clips from it while recording. */
    private fun playOne(target: Surface, file: File): Ended {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(file.path)
            val track = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
            ex.selectTrack(track)
            val format = ex.getTrackFormat(track)
            // Shown as stored, as the camera hands its frames over: the saved court, the player finder and
            // the clip checks all work on the stored picture. Some clips carry a rotation tag their pixels do
            // not need (7 Dec: tagged a quarter turn, court saved upright), and applying it laid the picture
            // on its side under an upright court.
            format.setInteger(MediaFormat.KEY_ROTATION, 0)
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).apply { configure(format, target, null, 0); start() }
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            // The wall-clock time the video's first frame is shown.
            var clock0 = SystemClock.uptimeMillis()
            var firstUs = -1L
            while (true) {
                if (closed || surface !== target || Thread.currentThread().isInterrupted) return Ended.GONE
                if (rewind) {
                    rewind = false
                    return Ended.REWIND
                }
                while (!inputDone) {
                    val i = codec.dequeueInputBuffer(0)
                    if (i < 0) break
                    val n = ex.readSampleData(codec.getInputBuffer(i)!!, 0)
                    if (n < 0) {
                        codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0)
                        ex.advance()
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                if (o < 0) continue
                val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                if (info.size > 0) {
                    if (firstUs < 0) { firstUs = info.presentationTimeUs; clock0 = SystemClock.uptimeMillis() }
                    // Shown when the camera would have shown it: at the video's own pace.
                    val due = clock0 + (info.presentationTimeUs - firstUs) / 1000
                    val wait = due - SystemClock.uptimeMillis()
                    if (wait > 0) Thread.sleep(wait)
                    codec.releaseOutputBuffer(o, true)
                    val at = info.presentationTimeUs - firstUs
                    val seg = segmentUs
                    if (recording && seg != null && at - segmentStart >= seg) {
                        val from = segmentStart
                        segmentStart = at
                        cut(file, from, at, last = false)
                    }
                    if (recording && stopAsked) {
                        cut(file, segmentStart, at, last = true)
                        recording = false
                    }
                } else codec.releaseOutputBuffer(o, false)
                if (end) return Ended.END
            }
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            ex.release()
        }
    }

    /** [file] from [fromUs] to [toUs] (from its start) as a clip of its own, handed on as the camera would. */
    private fun cut(file: File, fromUs: Long, toUs: Long, last: Boolean) {
        cutter.execute {
            val clip = runCatching { source(file).cut(fromUs, toUs, outDir) }.getOrElse { t ->
                SessionLog.event("replay_cut_failed", "error" to t.message)
                null
            }
            main.post {
                if (clip != null) {
                    SessionLog.event("replay_clip", "file" to clip.video.name, "frames" to clip.frames, "last" to last)
                    if (last) events.onSaved(clip) else events.onSegment(clip)
                }
                if (last) events.onState(CamState.READY, "Replay: $name played; Start watching plays it again from its start.")
            }
        }
    }

    /** The source video's frames and frame log. */
    private class Source(
        val file: File,
        val track: Int,
        val format: MediaFormat,
        /** Every frame's time from the video's start, µs, in order. */
        val times: LongArray,
        /** The frame log's rows, one a frame, when it has one; else null and times stand in for the sensor's. */
        val rows: List<String>?,
        val header: String,
        val w: Int,
        val h: Int,
    ) {
        private val first = times.firstOrNull() ?: 0L
        val fps: Int = if (times.size > 1) Math.round((times.size - 1) * 1e6 / (times.last() - first)).toInt() else 30

        fun problem(width: Int, height: Int): String? = when {
            times.size < 10 -> "${file.name} has too few frames"
            w != width || h != height -> "${file.name} is ${w}x$h; replay plays only videos the size the camera films (${width}x$height)"
            else -> null
        }

        fun cut(fromUs: Long, toUs: Long, dir: File): Clip? {
            val ex = MediaExtractor()
            ex.setDataSource(file.path)
            ex.selectTrack(track)
            // A clip must start on a key frame: the one at or before where it should begin.
            ex.seekTo(first + fromUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val name = uniqueName(dir)
            val out = File(dir, "$name.mp4")
            val log = File(dir, "$name.frames.csv")
            val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            // No rotation tag, for the same reason as in play: the checks read the clip as stored, as the court was saved.
            if (format.containsKey(MediaFormat.KEY_ROTATION)) format.setInteger(MediaFormat.KEY_ROTATION, 0)
            val t = muxer.addTrack(format)
            muxer.start()
            val buf = ByteBuffer.allocate(maxOf(1 shl 20, if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0))
            val info = MediaCodec.BufferInfo()
            val written = ArrayList<Long>()
            while (true) {
                val n = ex.readSampleData(buf, 0)
                if (n < 0) break
                val at = ex.sampleTime
                if (at - first >= toUs) break
                info.set(0, n, at, if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                muxer.writeSampleData(t, buf, info)
                written += at
                ex.advance()
            }
            muxer.stop()
            muxer.release()
            ex.release()
            if (written.size < 3) { out.delete(); return null }
            log.bufferedWriter().use { wr ->
                wr.write(header + "\n")
                for (at in written.sorted()) {
                    val k = java.util.Arrays.binarySearch(times, at - first).let { if (it < 0) -it - 1 else it }.coerceIn(0, times.size - 1)
                    // The source's own row where it has one: its sensor time, exposure and gain.
                    val row = rows?.getOrNull(k)
                    wr.write((row ?: "${SENSOR_BASE + (at - first) * 1000},,,${1_000_000_000L / fps},") + "\n")
                }
            }
            return Clip(out, log, written.size)
        }

        // Clips are named as the camera names them, so History and the checks treat them alike.
        private fun uniqueName(dir: File): String {
            var t = System.currentTimeMillis()
            while (true) {
                val name = "shot-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(t)) + "-${fps}fps"
                if (!File(dir, "$name.mp4").exists()) return name
                t += 1000
            }
        }

        companion object {
            // Sensor times for a video with no frame log: any steady clock does, as long as it only goes forward.
            private const val SENSOR_BASE = 1_000_000_000_000L

            fun read(file: File): Source {
                val ex = MediaExtractor()
                try {
                    ex.setDataSource(file.path)
                    val track = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                    ex.selectTrack(track)
                    val format = ex.getTrackFormat(track)
                    val times = ArrayList<Long>()
                    while (true) {
                        val at = ex.sampleTime
                        if (at < 0) break
                        times += at
                        if (!ex.advance()) break
                    }
                    times.sort()
                    val first = times.firstOrNull() ?: 0L
                    val log = File(file.parentFile, file.nameWithoutExtension + ".frames.csv")
                    val lines = if (log.exists()) log.readLines().filter { it.isNotBlank() } else emptyList()
                    // Kept only when it has a row a frame, as the camera's logs do once mended.
                    val rows = lines.drop(1).takeIf { lines.size > 1 && it.size == times.size }
                    val header = lines.firstOrNull() ?: "sensor_timestamp_ns,exposure_ns,iso,frame_duration_ns,rolling_shutter_skew_ns"
                    return Source(file, track, format, times.map { it - first }.toLongArray(), rows, header, format.getInteger(MediaFormat.KEY_WIDTH), format.getInteger(MediaFormat.KEY_HEIGHT))
                } finally {
                    ex.release()
                }
            }
        }
    }
}
