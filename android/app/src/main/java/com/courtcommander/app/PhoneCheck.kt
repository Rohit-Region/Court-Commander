package com.courtcommander.app

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import com.courtcommander.capture.CameraReport
import com.courtcommander.capture.CameraRoute
import com.courtcommander.capture.Clip
import com.courtcommander.capture.FrameDecoder
import com.courtcommander.capture.FrameStats
import com.courtcommander.capture.RecordMode
import com.courtcommander.capture.processingFor
import com.courtcommander.capture.secondsToCall
import com.courtcommander.capture.tierFor
import com.courtcommander.court.GrayFrame
import com.courtcommander.court.Lighting
import com.courtcommander.court.ShuttleDetector
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.random.Random

/** One candidate mode, recorded for a few seconds and measured. */
internal data class Trial(val choice: Choice, val route: CameraRoute?, val stats: FrameStats?, val error: String?) {
    val passed: Boolean get() = stats?.delivers(choice.mode.fps) == true
    val slowMotion: Boolean get() = choice.mode is RecordMode.HighSpeed

    fun line(): String {
        val s = stats ?: return "${choice.label}: failed (${error ?: "no frames logged"})"
        val verdict = if (passed) "passed" else "not good enough"
        return "${choice.label}: ${fmt(s.fps, 1)} fps delivered, ${s.dropped} dropped (${fmt(s.dropShare * 100, 1)}%), $verdict" +
            (route?.let { " via $it" } ?: "")
    }
}

/** How fast this phone runs the detector, the step that dominates a call. */
internal data class ProcessingSpeed(
    val detectMsPerFrame: Double,
    /** Null when timed on a synthetic frame, with no clip to decode. */
    val decodeMsPerFrame: Double?,
    val backgroundSeconds: Double,
    val width: Int,
    val height: Int,
    val threads: Int,
)

internal object PhoneCheck {
    const val RECORD_MS = 3_000L
    /** Lets auto exposure and focus settle, so the clip is like a real one. */
    const val SETTLE_MS = 800L
    /** Route fallback can try several cameras with a 2.5 s stall check each before giving up. */
    const val TRIAL_TIMEOUT_MS = 25_000L
    private const val TIMED_FRAMES = 60

    /**
     * Modes to try, fastest first. The fixed-shutter choices differ only in ISO,
     * which does not change what the sensor delivers, so one of them is enough.
     */
    fun candidates(context: Context): List<Choice> =
        recordChoices(context)
            .groupBy { Triple(it.mode::class, it.mode.width * 100_000 + it.mode.height, it.mode.fps) }
            .values
            .map { same -> same.firstOrNull { (it.mode as? RecordMode.FixedShutter)?.iso == 1600 } ?: same.first() }

    fun analyse(clip: Clip): FrameStats? = runCatching { FrameStats.parse(clip.frameLog.readLines()) }.getOrNull()

    fun delete(clip: Clip) {
        clip.video.delete()
        clip.frameLog.delete()
    }

    /**
     * Times the call pipeline the way PhoneCaller runs it: a decoding pass for
     * background samples, the background, then detection on [TIMED_FRAMES]
     * frames. Without a clip a synthetic 1080p court stands in, and decoding
     * goes unmeasured. Blocking; run it off the main thread.
     */
    fun timeProcessing(video: File?): ProcessingSpeed {
        val threads = maxOf(1, Runtime.getRuntime().availableProcessors() - 1)
        if (video == null) return timeSynthetic(threads)

        val total = FrameDecoder.frameCount(video) ?: FrameDecoder.decode(video, { false }) { _, _, _, _ -> }
        val picks = Lighting.backgroundSampleIndices(total).toSet()
        val samples = ArrayList<GrayFrame>(picks.size)
        var start = System.nanoTime()
        val decoded = FrameDecoder.decode(video, { it in picks }) { _, w, h, luma -> samples += GrayFrame.fromVideoLuma(w, h, luma) }
        val decodeMs = (System.nanoTime() - start) / 1e6 / maxOf(1, decoded)
        require(samples.isNotEmpty()) { "No frames decoded" }

        start = System.nanoTime()
        val background = Lighting.background(samples, threads)
        val backgroundSeconds = (System.nanoTime() - start) / 1e9
        samples.clear()

        val detector = ShuttleDetector(background, threads = threads)
        var detectNs = 0L
        var detected = 0
        try {
            FrameDecoder.decode(video, { it < TIMED_FRAMES }) { _, w, h, luma ->
                val frame = GrayFrame.fromVideoLuma(w, h, luma)
                val t = System.nanoTime()
                detector.detect(frame)
                detectNs += System.nanoTime() - t
                if (++detected >= TIMED_FRAMES) throw Enough
            }
        } catch (_: EnoughSignal) {
            // Stopping the decoder early; the rest of the clip is not needed.
        }
        require(detected > 0) { "No frames detected" }
        return ProcessingSpeed(detectNs / 1e6 / detected, decodeMs, backgroundSeconds, background.width, background.height, threads)
    }

    private class EnoughSignal : RuntimeException() {
        override fun fillInStackTrace() = this
    }

    private val Enough = EnoughSignal()

    /** A plain court-like gradient with sensor noise and a small bright blob crossing it. */
    private fun timeSynthetic(threads: Int): ProcessingSpeed {
        val w = 1920
        val h = 1080
        val rnd = Random(7)
        val base = ByteArray(w * h) { i -> (60 + (i / w) * 80 / h + (i % w) * 20 / w).toByte() }
        fun noisy() = ByteArray(w * h) { i -> ((base[i].toInt() and 0xFF) + rnd.nextInt(-3, 4)).coerceIn(0, 255).toByte() }

        val samples = List(Lighting.BACKGROUND_SAMPLES) { GrayFrame(w, h, noisy()) }
        var start = System.nanoTime()
        val background = Lighting.background(samples, threads)
        val backgroundSeconds = (System.nanoTime() - start) / 1e9

        val detector = ShuttleDetector(background, threads = threads)
        val frame = noisy()
        var detectNs = 0L
        repeat(TIMED_FRAMES) { n ->
            val cx = 200 + n * 25
            val cy = 300 + n * 5
            for (y in cy until cy + 6) for (x in cx until cx + 6) frame[y * w + x] = 240.toByte()
            start = System.nanoTime()
            detector.detect(GrayFrame(w, h, frame))
            detectNs += System.nanoTime() - start
            for (y in cy until cy + 6) for (x in cx until cx + 6) frame[y * w + x] = base[y * w + x]
        }
        return ProcessingSpeed(detectNs / 1e6 / TIMED_FRAMES, null, backgroundSeconds, w, h, threads)
    }

    /** Battery temperature and Android's thermal status; heat makes cameras drop frames, so it goes in the report. */
    fun readHeat(context: Context): Pair<Double?, HeatLevel> {
        // A null receiver just reads the sticky broadcast; nothing to unregister.
        val battery: Intent? = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val tenths = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        val heat = context.getSystemService(PowerManager::class.java)?.let { HeatLevel.of(it.currentThermalStatus) } ?: HeatLevel.UNKNOWN
        return (if (tenths != Int.MIN_VALUE) tenths / 10.0 else null) to heat
    }

    fun profile(trials: List<Trial>, speed: ProcessingSpeed, heat: Pair<Double?, HeatLevel>): PhoneProfile {
        val kept = trials.firstOrNull { it.passed }
        val stats = kept?.stats
        // A phone with no passing mode still records at 30 fps for score and replays.
        val fps = stats?.fps ?: 30.0
        val seconds = secondsToCall(fps, speed.decodeMsPerFrame ?: 0.0, speed.detectMsPerFrame, speed.backgroundSeconds)
        return PhoneProfile(
            tier = tierFor(kept?.slowMotion == true, stats?.fps),
            route = kept?.route,
            mode = kept?.choice?.mode,
            measuredFps = stats?.fps,
            droppedFrames = stats?.dropped,
            dropShare = stats?.dropShare,
            exposureNs = stats?.exposureNs,
            iso = stats?.iso,
            skewNs = stats?.skewNs,
            detectMsPerFrame = speed.detectMsPerFrame,
            decodeMsPerFrame = speed.decodeMsPerFrame,
            secondsPerCall = seconds,
            processing = processingFor(seconds),
            batteryTempC = heat.first,
            heat = heat.second.text,
            date = LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME.withLocale(Locale.ROOT)).substringBefore('.'),
            model = "${Build.MANUFACTURER} ${Build.MODEL}",
            android = Build.VERSION.RELEASE,
        )
    }

    /** Plain text for the phone table in the repo: the measurements first, then what the cameras claim. */
    fun report(profile: PhoneProfile?, trials: List<Trial>, speed: ProcessingSpeed?, reports: List<CameraReport>): String = buildString {
        appendLine("Court Commander phone check")
        appendLine("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}")
        if (profile != null) {
            appendLine(profile.summary)
            appendLine("Checked ${profile.date}")
            appendLine()
            profile.mode?.let { appendLine("Recording mode: ${modeText(it)}${profile.route?.let { r -> " via $r" } ?: ""}") }
            profile.measuredFps?.let { appendLine("Measured: ${fmt(it, 1)} fps, ${profile.droppedFrames} dropped (${fmt((profile.dropShare ?: 0.0) * 100, 2)}%)") }
            shutterText(profile.exposureNs, profile.iso, profile.skewNs)?.let { appendLine("Shutter: $it") }
            appendLine("Processing: ${processingText(profile)}")
            speed?.let {
                appendLine(
                    "Timed at ${it.width}x${it.height} on ${it.threads} threads" +
                        if (it.decodeMsPerFrame == null) " (synthetic frame, decoding not timed)" else "; decode ${fmt(it.decodeMsPerFrame, 2)} ms/frame"
                )
            }
            appendLine("Temperature: ${tempText(profile.batteryTempC, profile.heat)}")
        }
        if (trials.isNotEmpty()) {
            appendLine()
            appendLine("Modes tried:")
            trials.forEach { appendLine("  ${it.line()}") }
        }
        appendLine()
        appendLine("What the cameras claim:")
        reports.forEach { r ->
            r.summary().forEach { appendLine(it) }
            r.bestHighSpeed?.let { hs -> r.focalPx(hs.width)?.let { appendLine("Focal length at ${hs.width} px wide: ${fmt(it.toDouble(), 0)} px") } }
            appendLine()
        }
    }
}

internal fun fmt(v: Double, digits: Int) = String.format(Locale.ROOT, "%.${digits}f", v)

internal fun modeText(m: RecordMode) = when (m) {
    is RecordMode.HighSpeed -> "slow motion ${m.width}x${m.height} at ${m.fps} fps"
    is RecordMode.FixedShutter -> "fixed shutter ${m.width}x${m.height} at ${m.fps} fps, ISO ${m.iso}"
    is RecordMode.Ordinary -> "ordinary video ${m.width}x${m.height} at ${m.fps} fps"
}

internal fun shutterText(exposureNs: Long?, iso: Int?, skewNs: Long?): String? {
    if (exposureNs == null && iso == null && skewNs == null) return null
    return listOfNotNull(
        exposureNs?.takeIf { it > 0 }?.let { "1/${Math.round(1e9 / it)} s" },
        iso?.let { "ISO $it" },
        skewNs?.let { "readout ${fmt(it / 1e6, 1)} ms" },
    ).joinToString(", ")
}

internal fun processingText(p: PhoneProfile) =
    "${fmt(p.detectMsPerFrame, 1)} ms per frame, about ${fmt(p.secondsPerCall, 0)} s to call a 5 s rally: ${p.processing.text}"

internal fun tempText(c: Double?, heat: String) = listOfNotNull(c?.let { "${fmt(it, 0)} °C" }, heat.ifEmpty { null }).joinToString(", ")
