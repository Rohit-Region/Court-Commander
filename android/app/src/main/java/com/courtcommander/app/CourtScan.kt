package com.courtcommander.app

import android.content.Context
import com.courtcommander.capture.Clip
import com.courtcommander.capture.FrameDecoder
import com.courtcommander.court.GrayFrame
import com.courtcommander.court.LightMeter
import com.courtcommander.court.Lighting
import com.courtcommander.court.SweepScan
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.tan

/**
 * The court from a setup scan: a clip of the phone turned slowly on its tripod
 * across the whole court, ending held still on the view it will play with.
 * [SweepScan] follows the turn and finds the court; the still end of the clip
 * gives the empty-court background and the light check, as one second of
 * empty court does for Find court.
 */
object CourtScan {
    /** Frames followed per second of sweep: a degree or two apart at a steady turn. */
    private const val SAMPLES_PER_S = 12.0

    /** The held-still end of the clip that stands for the playing view. */
    private const val HOLD_S = 1.0

    /** Frames of the held view averaged into the empty court. */
    private const val BACKGROUND_FRAMES = 12

    class Result(val snapshot: Snapshot, val aim: SweepScan.Aim)

    /**
     * Blocking; run it off the main thread. [uprightDegrees] is how far stored frames turn to stand
     * upright; [focalPx] the lens in stored pixels, or null for a typical phone lens.
     */
    fun analyse(context: Context, clip: Clip, uprightDegrees: Int, focalPx: Double?): Result {
        val video = clip.video
        val total = FrameDecoder.frameCount(video) ?: FrameDecoder.decode(video, { false }) { _, _, _, _ -> }
        val fps = framesPerSecond(clip.frameLog) ?: 30.0
        val every = max(1, (fps / SAMPLES_PER_S).roundToInt())
        val hold = (fps * HOLD_S).toInt().coerceIn(1, total)
        val tailStart = total - hold
        val tailEvery = max(1, hold / BACKGROUND_FRAMES)
        var scan: SweepScan? = null
        var width = 0
        var height = 0
        var focal = 0.0
        val tail = ArrayList<GrayFrame>()
        fun inTail(i: Int) = i >= tailStart && (i - tailStart) % tailEvery == 0
        // The last frame followed lies in the held end, so it is the playing view.
        FrameDecoder.decode(video, { it % every == 0 || inTail(it) }) { i, w, h, luma ->
            val g = GrayFrame.fromVideoLuma(w, h, luma)
            val s = scan ?: run {
                width = w
                height = h
                focal = focalPx ?: (max(w, h) / 2.0 / tan(Math.toRadians(TYPICAL_HALF_FOV_DEG)))
                SweepScan(w, h, focal).also { scan = it }
            }
            if (i % every == 0) s.add(g)
            if (inTail(i)) tail += g
        }
        val sweep = scan ?: throw SweepScan.NoCourt()
        val found = sweep.finish(uprightDegrees)
        runCatching { saveMosaic(context, found.mosaic) }
        val threads = maxOf(1, Runtime.getRuntime().availableProcessors() - 1)
        val background = Lighting.background(tail, threads)
        tail.clear()
        val meter = LightMeter(background, hold, LightMeter.SETUP_ROW_STEP, LightMeter.SETUP_COL_STEP, threads)
        FrameDecoder.decode(video, { it >= tailStart }) { _, w, h, luma -> meter.add(GrayFrame.fromVideoLuma(w, h, luma)) }
        val aim = SweepScan.aim(found.corners, width, height, focal, uprightDegrees)
        return Result(Snapshot(found.corners, meter.report(), 0.0, background), aim)
    }

    /** Half the view across of a typical phone main camera, for a lens the phone does not describe. */
    private const val TYPICAL_HALF_FOV_DEG = 35.0

    /** The last scan's wide picture, kept to look at when a scan finds the wrong court. */
    private fun saveMosaic(context: Context, g: GrayFrame) {
        val dir = context.getExternalFilesDir(null) ?: return
        File(dir, "last_scan.pgm").outputStream().buffered().use {
            it.write("P5\n${g.width} ${g.height}\n255\n".toByteArray())
            it.write(g.pixels)
        }
    }

    private fun framesPerSecond(log: File): Double? {
        if (!log.exists()) return null
        val ts = log.readLines().drop(1).mapNotNull { it.substringBefore(",").toLongOrNull() }.sorted()
        if (ts.size < 3) return null
        val dt = ts.zipWithNext { a, b -> b - a }.filter { it > 1_000_000L }.sorted()
        return if (dt.isEmpty()) null else 1e9 / dt[dt.size / 2]
    }
}
