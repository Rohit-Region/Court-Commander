package com.courtcommander.capture

import kotlin.math.roundToInt

/**
 * What a recording really delivered, measured from its frame log rather than
 * taken from what the camera claims: phones often accept a mode and then
 * deliver fewer frames, or drop some under load.
 */
data class FrameStats(
    val fps: Double,
    val frames: Int,
    /** Frames missing from gaps longer than 1.5 frame periods, after the warm-up. */
    val dropped: Int,
    val exposureNs: Long?,
    val iso: Int?,
    val skewNs: Long?,
) {
    /** Share of the frames that should have arrived but did not. */
    val dropShare: Double get() = if (frames + dropped == 0) 0.0 else dropped.toDouble() / (frames + dropped)

    /** Whether this is good enough to record rallies at [nominalFps]: at least 90% of the rate, under 1% dropped. */
    fun delivers(nominalFps: Int): Boolean = fps >= 0.9 * nominalFps && dropShare < 0.01

    companion object {
        /**
         * The first moments of a recording often stall while the encoder starts;
         * that costs nothing during a rally, so gaps there are not counted as drops.
         */
        const val WARMUP_NS = 200_000_000L

        /**
         * Reads the lines of a NAME.frames.csv (header first). Timestamps are sorted and
         * near-duplicates dropped, as PhoneCaller and pipeline.frame_log do, and the frame
         * rate is the median gap, so a few stalls do not hide the true rate.
         */
        fun parse(lines: List<String>): FrameStats? {
            val rows = lines.drop(1).mapNotNull { line ->
                val c = line.split(",")
                val ts = c.getOrNull(0)?.trim()?.toLongOrNull() ?: return@mapNotNull null
                Row(ts, c.getOrNull(1)?.trim()?.toLongOrNull(), c.getOrNull(2)?.trim()?.toIntOrNull(), c.getOrNull(4)?.trim()?.toLongOrNull())
            }
            val ts = rows.map { it.ts }.sorted().fold(mutableListOf<Long>()) { acc, t ->
                if (acc.isEmpty() || t - acc.last() > 1_000_000L) acc += t
                acc
            }
            if (ts.size < 3) return null
            val gaps = ts.zipWithNext { a, b -> b - a }
            val period = gaps.sorted()[gaps.size / 2].toDouble()
            val start = ts.first()
            var dropped = 0
            ts.zipWithNext { a, b ->
                val gap = b - a
                if (a - start >= WARMUP_NS && gap > 1.5 * period) dropped += (gap / period).roundToInt() - 1
            }
            return FrameStats(
                fps = 1e9 / period,
                frames = ts.size,
                dropped = dropped,
                exposureNs = median(rows.mapNotNull { it.exposure }),
                iso = median(rows.mapNotNull { it.iso }),
                skewNs = median(rows.mapNotNull { it.skew }),
            )
        }

        private class Row(val ts: Long, val exposure: Long?, val iso: Int?, val skew: Long?)

        private fun <T : Comparable<T>> median(v: List<T>): T? = if (v.isEmpty()) null else v.sorted()[v.size / 2]
    }
}

/** What this phone can be trusted to do, from what its camera really delivered. */
enum class Tier(val promise: String) {
    A("full line calls and speed"),
    B("line calls on every shot, speed approximate"),
    C("line calls on slower shots"),
    D("score, display and replays; calls on slow shots only"),
}

/**
 * Picks the tier from the mode that passed the check. Slow motion keeps
 * automatic exposure, so it needs the frame rate alone; a normal session needs
 * its fixed shutter to keep the shuttle sharp, and 60 fps to follow it at all.
 * [measuredFps] is null when no mode passed.
 */
fun tierFor(slowMotion: Boolean, measuredFps: Double?): Tier = when {
    measuredFps == null -> Tier.D
    slowMotion && measuredFps >= 0.9 * 240 -> Tier.A
    slowMotion && measuredFps >= 0.9 * 120 -> Tier.B
    !slowMotion && measuredFps >= 0.9 * 60 -> Tier.C
    else -> Tier.D
}

/** Where rallies get called, best first. */
enum class Processing(val text: String) {
    ON_PHONE("on the phone, during play"),
    AFTER_RALLY("on the phone, after the rally"),
    ANOTHER_DEVICE("on another device"),
}

/**
 * A call that takes longer than the gap between rallies holds up play, and one
 * that takes a minute is better left to a laptop.
 */
fun processingFor(secondsPerRally: Double): Processing = when {
    secondsPerRally < 15 -> Processing.ON_PHONE
    secondsPerRally < 60 -> Processing.AFTER_RALLY
    else -> Processing.ANOTHER_DEVICE
}

/**
 * Seconds to call a rally of [rallySeconds] at [fps], following how PhoneCaller
 * spends its time: one decoding pass for the background samples, the
 * background itself, then a second pass where decoding one frame overlaps
 * detecting the previous one, so the slower of the two sets the pace.
 */
fun secondsToCall(fps: Double, decodeMsPerFrame: Double, detectMsPerFrame: Double, backgroundSeconds: Double, rallySeconds: Double = 5.0): Double {
    val frames = fps * rallySeconds
    return frames * decodeMsPerFrame / 1000 + backgroundSeconds + frames * maxOf(decodeMsPerFrame, detectMsPerFrame) / 1000
}
