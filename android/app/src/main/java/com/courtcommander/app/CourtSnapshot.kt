package com.courtcommander.app

import com.courtcommander.capture.FrameDecoder
import com.courtcommander.court.SureCourt
import com.courtcommander.court.CourtRefine
import com.courtcommander.court.GrayFrame
import com.courtcommander.court.LightMeter
import com.courtcommander.court.LightReport
import com.courtcommander.court.Lighting
import com.courtcommander.court.Pixel
import java.io.File

/**
 * What one second of the empty court tells us at setup: the corners snapped
 * onto the painted lines, and how the lights behave (flicker, dimness, noise).
 * The snapped corners become the reference every rally is checked against,
 * so a bumped tripod is noticed instead of silently giving wrong calls.
 */
/** [bend] is the lens's bend the court was fitted with ([com.courtcommander.court.LensBend]); 0 for a straight lens. */
data class Snapshot(val corners: List<Pixel>, val light: LightReport, val shiftPx: Double, val background: GrayFrame, val bend: Double = 0.0)

object CourtSnapshot {
    /** Thrown when Find court sees no court in the picture. */
    class NoCourt : Exception("No court found in the picture")

    /**
     * Blocking; run it off the main thread. [taps] in video pixels, near-left, near-right, far-right,
     * far-left; null finds the court with no taps at all, and throws [NoCourt] when there is none.
     * [uprightDegrees] is how far the stored frames turn to stand upright, which Find court needs.
     */
    fun analyse(video: File, taps: List<Pixel>?, uprightDegrees: Int = 0): Snapshot {
        val started = System.nanoTime()
        fun ms() = (System.nanoTime() - started) / 1_000_000
        val threads = maxOf(1, Runtime.getRuntime().availableProcessors() - 1)
        val total = FrameDecoder.frameCount(video) ?: FrameDecoder.decode(video, { false }) { _, _, _, _ -> }
        val picks = Lighting.backgroundSampleIndices(total).toSet()
        val samples = ArrayList<GrayFrame>(picks.size)
        FrameDecoder.decode(video, { it in picks }, lastWanted = picks.max()) { _, w, h, luma -> samples += GrayFrame.fromVideoLuma(w, h, luma) }
        val background = Lighting.background(samples, threads)
        samples.clear()
        val backgroundMs = ms()
        // The court is looked for while the lights are measured: neither needs the other, and both take seconds.
        val court = java.util.concurrent.Executors.newSingleThreadExecutor()
        // A wide lens bows the painted lines, and a straight court can sit on them only at its corners:
        // feet, landings and the net then land in the wrong place. So the lens's bend is fitted too, and
        // kept only when the bent court sits on the paint better than the straight one.
        val corners = court.submit<com.courtcommander.court.LineSnap.Bent> {
            if (taps == null) {
                // No taps: found only when the finder is sure, with its own lens bend; settling it again
                // would pull the far half onto the net, as hand-set circles were on most days before 8 Dec.
                val found = SureCourt.find(background.width, background.height, background.pixels, uprightDegrees)
                SessionLog.event("court_find", "found" to (found != null), "sure" to found?.sure?.let { "%.2f".format(it) }, "main_lens" to found?.mainLens)
                found ?: throw NoCourt()
                return@submit com.courtcommander.court.LineSnap.Bent(found.corners, found.bend)
            }
            // Taps near the lines settle in seconds; taps far off, or no court in view, would take minutes.
            CourtRefine.refineBent(background.width, background.height, background.pixels, taps, giveUpAtNanos = System.nanoTime() + SNAP_LIMIT_NS)
        }
        court.shutdown()
        val meter = LightMeter(background, total, LightMeter.SETUP_ROW_STEP, LightMeter.SETUP_COL_STEP, threads)
        FrameDecoder.decode(video) { _, w, h, luma -> meter.add(GrayFrame.fromVideoLuma(w, h, luma)) }
        val light = meter.report()
        val lightMs = ms()
        val found = try {
            corners.get()
        } catch (e: java.util.concurrent.ExecutionException) {
            throw e.cause ?: e
        }
        SessionLog.event("court_setup", "frames" to total, "background_ms" to backgroundMs, "light_ms" to lightMs, "total_ms" to ms(), "find" to (taps == null), "bend" to found.bend)
        return Snapshot(found.corners, light, taps?.let { maxShift(it, found.corners) } ?: 0.0, background, found.bend)
    }

    /** Blocking: the empty court in [video] as one still picture, people and shuttles passing through left out. */
    fun background(video: File): GrayFrame {
        val threads = maxOf(1, Runtime.getRuntime().availableProcessors() - 1)
        val total = FrameDecoder.frameCount(video) ?: FrameDecoder.decode(video, { false }) { _, _, _, _ -> }
        val picks = Lighting.backgroundSampleIndices(total).toSet()
        val samples = ArrayList<GrayFrame>(picks.size)
        FrameDecoder.decode(video, { it in picks }, lastWanted = picks.max()) { _, w, h, luma -> samples += GrayFrame.fromVideoLuma(w, h, luma) }
        return Lighting.background(samples, threads)
    }

    /**
     * The empty court is kept as a picture: the line check compares against it, because a shuttle
     * lying still on the floor would vanish into a background built from the same clip.
     */
    fun saveBackground(context: android.content.Context, bg: GrayFrame) {
        java.io.DataOutputStream(backgroundFile(context).outputStream().buffered()).use {
            it.writeInt(bg.width)
            it.writeInt(bg.height)
            it.write(bg.pixels)
        }
        // The empty court says which hall this is, so live play uses what was learned there from the start.
        HallLearning.useHall(com.courtcommander.court.HallPrint.of(bg))
    }

    fun loadBackground(context: android.content.Context): GrayFrame? = loadBackground(backgroundFile(context))

    fun loadBackground(file: File): GrayFrame? = runCatching {
        java.io.DataInputStream(file.inputStream().buffered()).use {
            val w = it.readInt()
            val h = it.readInt()
            GrayFrame(w, h, ByteArray(w * h).also { px -> it.readFully(px) })
        }
    }.getOrNull()

    fun backgroundFile(context: android.content.Context) = File(context.filesDir, BACKGROUND_FILE)

    private const val BACKGROUND_FILE = "court_background.gray"
    // Taps near the paint settle in a few seconds; past this the taps are too far off to be worth the wait.
    private const val SNAP_LIMIT_NS = 8_000_000_000L

    /** Largest distance any corner moved, in pixels. */
    fun maxShift(a: List<Pixel>, b: List<Pixel>): Double =
        a.zip(b).maxOf { (p, q) -> kotlin.math.hypot(p.u - q.u, p.v - q.v) }
}
