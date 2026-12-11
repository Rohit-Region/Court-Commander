package com.courtcommander.capture

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraConstrainedHighSpeedCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.MediaRecorder
import android.os.Handler
import android.os.HandlerThread
import android.util.Range
import android.view.Surface
import java.io.BufferedWriter
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executor

/**
 * How to record. Android's slow-motion (constrained high-speed) sessions
 * only accept a few auto-exposure controls, so a fixed 1/1000 s shutter is
 * only possible in a normal session, at a lower frame rate.
 */
sealed interface RecordMode {
    val width: Int
    val height: Int
    val fps: Int

    /** Slow motion. Exposure stays automatic; a negative compensation pushes the shutter shorter. */
    data class HighSpeed(
        override val width: Int,
        override val height: Int,
        override val fps: Int,
        val exposureCompensation: Int = -2,
    ) : RecordMode

    /** Normal session with a fixed shutter and ISO, flicker correction and stabilisation off. */
    data class FixedShutter(
        override val width: Int,
        override val height: Int,
        override val fps: Int,
        val exposureNs: Long = 1_000_000L,
        val iso: Int = 1600,
    ) : RecordMode

    /**
     * The last resort every phone has: ordinary video with automatic exposure at the fastest rate
     * it offers. Too slow for smashes, but the app still records, scores and replays, and makes the
     * calls a slow clip allows; the rest come out TOO CLOSE or NO CALL rather than guessed.
     */
    data class Ordinary(
        override val width: Int,
        override val height: Int,
        override val fps: Int,
    ) : RecordMode
}

/** A finished clip: the video and its per-frame log (timestamp, exposure, ISO, rolling-shutter skew). */
data class Clip(val video: File, val frameLog: File, val frames: Int)

/**
 * What the Play screen asks of whatever films: the camera ([ShotRecorder]), or a video played as if it
 * were the camera, for testing live play at a desk.
 */
interface Recorder {
    fun startRecording()
    fun stopRecording()
    /** Back-to-back clips of about [seconds] each while recording; null for one clip per recording. */
    fun setSegments(seconds: Int?)
}

/**
 * Records shuttle clips with the metadata the pipeline needs.
 *
 * The frame log matters as much as the video: phones often save slow motion
 * with a wrong frame rate, and the log's sensor timestamps give the true one.
 * All camera work runs on one background thread; the listener is called on it.
 */
class ShotRecorder(
    private val context: Context,
    /** Tried in order until one delivers frames; see [CameraRoute]. */
    private val routes: List<CameraRoute>,
    private val mode: RecordMode,
    private val outDir: File,
    private val listener: Listener,
) : Recorder {
    interface Listener {
        /** Frames are flowing through [route]; the app can remember it for this phone. */
        fun onReady(route: CameraRoute)
        fun onRecording()
        fun onSaved(clip: Clip)
        fun onError(error: String)

        /** A finished segment while recording goes on into the next one; see [setSegments]. */
        fun onSegment(clip: Clip) = Unit
    }

    private val thread = HandlerThread("ShotRecorder").apply { start() }
    private val handler = Handler(thread.looper)
    // After close() the looper is gone; run late camera callbacks inline so they can release the camera.
    private val executor = Executor { if (!handler.post(it)) it.run() }
    @Volatile private var closed = false

    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var recorder: MediaRecorder? = null
    private var preview: Surface? = null
    private var current: Pending? = null
    private var nextSegment: Pending? = null
    /** Bytes per segment when recording in back-to-back segments, null for one clip per recording. */
    private var segmentBytes: Long? = null
    private var log: BufferedWriter? = null
    private var logged = 0
    private val seen = java.util.TreeSet<Long>()

    private var attempt = 0
    /** Bumped on every route change so callbacks from an abandoned camera are ignored. */
    private var generation = 0
    /**
     * Bumped on every session start. A setting change can rebuild the session while the
     * previous one is still being configured; that one must close itself quietly, not
     * report its own closing as a broken camera route.
     */
    private var sessionSeq = 0
    /** The current route has delivered at least one frame. */
    private var confirmed = false
    private var lastFailure = ""

    private class Pending(val video: File, val frameLog: File)

    private val route get() = routes[attempt]

    /** Opens the first working route and starts the preview on [previewSurface], sized to the mode. */
    fun open(previewSurface: Surface) = handler.post {
        sweepEmptyClips(outDir)
        preview = previewSurface
        attempt = 0
        openRoute()
    }

    @SuppressLint("MissingPermission") // the app requests CAMERA before creating a recorder
    private fun openRoute() {
        if (closed) return
        if (attempt >= routes.size) {
            return listener.onError(if (routes.isEmpty()) "No camera offers this mode" else "No camera route works for this mode: $lastFailure")
        }
        val gen = ++generation
        confirmed = false
        val manager = context.getSystemService(CameraManager::class.java)
        try {
            manager.openCamera(route.cameraId, executor, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    // A camera left open here would block the next route or mode.
                    if (closed || gen != generation) return camera.close()
                    device = camera
                    startSession()
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    if (gen == generation) {
                        device = null
                        listener.onError("Camera disconnected")
                        // Taken by the system for a moment (an overheating warning, another app): ask for it
                        // back while the preview is still on screen. Gone from the screen, [pause] has
                        // cleared the preview and the camera is opened again when it returns.
                        handler.postDelayed({ if (!closed && gen == generation && preview != null && device == null) openRoute() }, REOPEN_MS)
                    }
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    if (gen == generation) {
                        device = null
                        routeFailed("camera error $error")
                    }
                }
            })
        } catch (e: Exception) {
            routeFailed("cannot open: ${e.message}")
        }
    }

    /**
     * A route that never delivered a frame is a route problem: move on to the
     * next one. Once a route has worked, failures are reported as they are.
     */
    private fun routeFailed(reason: String) {
        if (closed) return
        if (confirmed) return listener.onError(reason)
        lastFailure = "$route: $reason"
        generation++
        teardown()
        attempt++
        // Give a driver that just failed a moment to reset before the next open.
        handler.postDelayed({ openRoute() }, 300)
    }

    private fun teardown() {
        log?.close()
        log = null
        session?.close()
        device?.close()
        recorder?.release()
        discardUnsaved()
        session = null
        device = null
        recorder = null
    }

    override fun startRecording() { handler.post { startNow() } }

    private fun startNow() {
        val s = session ?: return listener.onError("Camera not ready")
        val r = recorder ?: return
        val p = current ?: return
        try {
            log = openLog(p.frameLog)
            logged = 0
            seen.clear()
            repeat(s, recordingTargets = true)
            r.start()
            listener.onRecording()
        } catch (e: Exception) {
            listener.onError("Cannot start recording: ${e.message}")
        }
    }

    override fun stopRecording() { handler.post { stopNow() } }

    private fun stopNow() {
        val p = current ?: return
        val ok = try {
            recorder?.stop()
            true
        } catch (e: RuntimeException) {
            false // MediaRecorder throws when no frame reached the file
        }
        log?.close()
        log = null
        current = null
        if (ok) {
            listener.onSaved(Clip(p.video, p.frameLog, FrameLogRepair.repair(p.video, p.frameLog) ?: logged))
        } else {
            p.video.delete()
            p.frameLog.delete()
            listener.onError("Recording too short or failed; nothing saved")
        }
        // A MediaRecorder records once; the next clip needs a new one and a new session.
        session?.close()
        session = null
        startSession()
    }

    /**
     * Lets the camera go while the preview is off the screen: Android takes the camera from an app in
     * the background anyway, and an open one left behind cannot be opened again on return. [open]
     * starts it again. A clip or segment being filmed is lost, as it would be to the system.
     */
    fun pause() = handler.post {
        generation++
        preview = null
        teardown()
    }

    fun close() {
        handler.post {
            closed = true
            teardown()
            thread.quitSafely()
        }
    }

    /** MediaRecorder.prepare creates its file; one that never recorded, or was cut off, is not a clip. */
    private fun discardUnsaved() {
        current?.let {
            it.video.delete()
            it.frameLog.delete()
        }
        current = null
    }

    private fun startSession() {
        val camera = device ?: return
        val surface = preview ?: return
        recorder?.release()
        discardUnsaved()
        val pending = newPending()
        val r = try {
            newRecorder(pending.video)
        } catch (e: Exception) {
            return listener.onError("Encoder cannot record ${mode.width}x${mode.height} at ${mode.fps} fps: ${e.message}")
        }
        recorder = r
        current = pending

        val type = if (mode is RecordMode.HighSpeed) SessionConfiguration.SESSION_HIGH_SPEED else SessionConfiguration.SESSION_REGULAR
        val gen = generation
        val seq = ++sessionSeq
        val config = try {
            val outputs = listOf(OutputConfiguration(surface), OutputConfiguration(r.surface))
            route.physicalId?.let { id -> outputs.forEach { it.setPhysicalCameraId(id) } }
            SessionConfiguration(type, outputs, executor, sessionCallback(gen, seq))
        } catch (e: IllegalArgumentException) {
            // The preview surface goes away when the user switches mode mid-setup.
            return listener.onError("Preview closed before the camera was ready")
        }
        try {
            camera.createCaptureSession(config)
        } catch (e: Exception) {
            routeFailed("cannot create session: ${e.message}")
        }
    }

    private fun sessionCallback(gen: Int, seq: Int) = object : CameraCaptureSession.StateCallback() {
        override fun onConfigured(s: CameraCaptureSession) {
            if (closed || gen != generation || seq != sessionSeq) return s.close()
            session = s
            try {
                repeat(s, recordingTargets = false)
            } catch (e: Exception) {
                return routeFailed("cannot start preview: ${e.message}")
            }
            if (confirmed) {
                listener.onReady(route)
            } else {
                // Some drivers accept the session and then stall without an error.
                handler.postDelayed({ if (gen == generation && !confirmed) routeFailed("no frames arrived") }, STALL_MS)
            }
        }

        override fun onConfigureFailed(s: CameraCaptureSession) {
            if (gen == generation && seq == sessionSeq) routeFailed("cannot stream ${mode.width}x${mode.height} at ${mode.fps} fps")
        }
    }

    private fun newPending(): Pending {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        var name = "shot-$stamp-${mode.fps}fps"
        // Back-to-back segments can start within the same second.
        var n = 1
        while (File(outDir, "$name.mp4").exists()) name = "shot-$stamp-${mode.fps}fps-${n++}"
        return Pending(File(outDir, "$name.mp4"), File(outDir, "$name.frames.csv"))
    }

    /**
     * Records in back-to-back segments of about [seconds] each, with no gap between them, so a
     * whole session can be filmed without anyone tapping Record. Each finished segment arrives in
     * [Listener.onSegment]; null goes back to one clip per recording. Takes effect for the next
     * recording (the encoder is set up before it starts).
     */
    override fun setSegments(seconds: Int?) { handler.post { segmentsNow(seconds) } }

    private fun segmentsNow(seconds: Int?) {
        val bytes = seconds?.let { it.toLong() * bitRate() / 8 }
        if (bytes == segmentBytes) return
        segmentBytes = bytes
        if (log == null && device != null) {
            // Not recording: rebuild the encoder now so the next recording uses the new setting.
            session?.close()
            session = null
            startSession()
        }
    }

    /**
     * Marks recordings to be shown turned by [degrees] (clockwise), so a clip filmed with the phone
     * upright plays upright. Only the playback hint changes: the frames stay in the sensor's own
     * layout, which is what calibration and every analysis use.
     */
    fun setOrientationHint(degrees: Int) = handler.post {
        if (degrees == orientationHint) return@post
        orientationHint = degrees
        if (log == null && device != null) {
            session?.close()
            session = null
            startSession()
        }
    }

    private var orientationHint = 0

    /**
     * Bits a second to record at. At slow-motion rates neighbouring frames are nearly the same, so
     * each needs fewer bits: 1080p at 240 fps gets about 62 Mbps, not 100, which halves what is
     * written and later decoded for every check, for a shuttle still a few clean pixels across.
     */
    private fun bitRate() = (mode.width.toLong() * mode.height * mode.fps / (if (mode.fps >= 120) 8 else 5)).coerceAtMost(200_000_000L).toInt()

    /**
     * Rolls to the next file just before the size limit, which is the only seamless hand-over
     * MediaRecorder offers (there is no "approaching max duration" event). The frame log is
     * switched when the encoder reports the new file has started, so each log matches its video.
     */
    private val segmentInfo = MediaRecorder.OnInfoListener { mr, what, _ ->
        when (what) {
            MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_APPROACHING -> {
                val next = newPending()
                runCatching { mr.setNextOutputFile(next.video) }
                    .onSuccess { nextSegment = next }
                    .onFailure { listener.onError("This phone cannot record in segments: ${it.message}") }
            }
            MediaRecorder.MEDIA_RECORDER_INFO_NEXT_OUTPUT_FILE_STARTED -> {
                val done = current
                val next = nextSegment ?: return@OnInfoListener
                nextSegment = null
                current = next
                log?.close()
                log = openLog(next.frameLog)
                val frames = logged
                logged = 0
                seen.clear()
                if (done != null) listener.onSegment(Clip(done.video, done.frameLog, FrameLogRepair.repair(done.video, done.frameLog) ?: frames))
            }
            MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED ->
                listener.onError("Recording stopped at the segment size limit: the next segment did not start")
        }
    }

    private fun openLog(file: File) = file.bufferedWriter().apply {
        write("sensor_timestamp_ns,exposure_ns,iso,frame_duration_ns,rolling_shutter_skew_ns\n")
    }

    private fun newRecorder(file: File) = MediaRecorder(context).apply {
        setVideoSource(MediaRecorder.VideoSource.SURFACE)
        setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        setOutputFile(file)
        setVideoEncoder(MediaRecorder.VideoEncoder.H264)
        setVideoSize(mode.width, mode.height)
        setVideoFrameRate(mode.fps) // the file then plays at the true rate, not 30 fps
        // High bitrate keeps the small shuttle from dissolving into compression blocks.
        setVideoEncodingBitRate(bitRate())
        setOrientationHint(orientationHint)
        segmentBytes?.let {
            setMaxFileSize(it)
            setOnInfoListener(segmentInfo)
        }
        prepare()
    }

    private fun repeat(s: CameraCaptureSession, recordingTargets: Boolean) {
        val camera = device ?: return
        val builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
            preview?.let { addTarget(it) }
            if (recordingTargets) recorder?.let {
                addTarget(it.surface)
                setTag(RECORDING)
            }
        }
        when (mode) {
            is RecordMode.HighSpeed -> {
                builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, mode.exposureCompensation)
                builder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
                val hs = s as CameraConstrainedHighSpeedCaptureSession
                // Qualcomm drivers stall after a few frames when preview alone runs at a fixed
                // high rate; a 30-to-max range is the preview setting Android documents.
                val requests = if (recordingTargets) null else runCatching {
                    builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(30, mode.fps))
                    hs.createHighSpeedRequestList(builder.build())
                }.getOrNull()
                hs.setRepeatingBurst(
                    requests ?: run {
                        builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(mode.fps, mode.fps))
                        hs.createHighSpeedRequestList(builder.build())
                    },
                    frameLogger(generation),
                    handler,
                )
            }
            is RecordMode.FixedShutter -> {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
                builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, mode.exposureNs)
                builder.set(CaptureRequest.SENSOR_SENSITIVITY, mode.iso)
                builder.set(CaptureRequest.SENSOR_FRAME_DURATION, 1_000_000_000L / mode.fps)
                // The flicker setting works by lengthening the shutter; the app corrects flicker itself.
                builder.set(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, CameraMetadata.CONTROL_AE_ANTIBANDING_MODE_OFF)
                // Stabilisation moves the image against the court lines that calibration relies on.
                builder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
                builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF)
                builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                s.setRepeatingRequest(builder.build(), frameLogger(generation), handler)
            }
            is RecordMode.Ordinary -> {
                builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(mode.fps, mode.fps))
                // A darker picture means a shorter automatic shutter, so less smear on a moving shuttle.
                builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, -1)
                builder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
                builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                s.setRepeatingRequest(builder.build(), frameLogger(generation), handler)
            }
        }
    }

    /**
     * Logs frames of the route current at [gen]. Results are matched by generation, not by
     * session object: slow-motion sessions hand callbacks an inner session, not the one
     * onConfigured gave us.
     */
    private fun frameLogger(gen: Int) = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            if (gen != generation) return
            if (!confirmed) {
                confirmed = true
                listener.onReady(route)
            }
            val w = log ?: return
            // Preview-only frames still in flight when recording starts are not in the video.
            if (request.tag != RECORDING) return
            // Some drivers report each slow-motion frame twice, a few microseconds apart.
            val ts = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: return
            val near = seen.ceiling(ts - 1_000_000L)
            if (near != null && near <= ts + 1_000_000L) return
            seen.add(ts)
            w.write(
                listOf(
                    ts,
                    result.get(CaptureResult.SENSOR_EXPOSURE_TIME),
                    result.get(CaptureResult.SENSOR_SENSITIVITY),
                    result.get(CaptureResult.SENSOR_FRAME_DURATION),
                    result.get(CaptureResult.SENSOR_ROLLING_SHUTTER_SKEW),
                ).joinToString(",") { it?.toString() ?: "" } + "\n"
            )
            logged++
        }
    }

    companion object {
        private const val RECORDING = "recording"
        private const val STALL_MS = 2500L
        // Long enough for whatever took the camera to have finished with it.
        private const val REOPEN_MS = 1500L

        /** The fastest fixed-shutter frame rate this camera can stream at the given size. */
        fun maxFixedShutterFps(context: Context, cameraId: String, width: Int, height: Int): Int {
            val c = context.getSystemService(CameraManager::class.java).getCameraCharacteristics(cameraId)
            return CameraProbe.manualFps(c, width, height)
        }
    }
}

/**
 * Deletes clip files that never received a frame. The encoder creates its file
 * before recording starts and close() removes it if unused, but a process that
 * is killed (swiped away, force-stopped, crashed) never gets that far. Safe only
 * while no recorder is running, since a clip being started is empty for a moment.
 */
internal fun sweepEmptyClips(dir: File) {
    dir.listFiles { f -> f.name.startsWith("shot-") && f.extension == "mp4" && f.length() == 0L }.orEmpty().forEach { video ->
        File(dir, video.nameWithoutExtension + ".frames.csv").delete()
        video.delete()
    }
}
