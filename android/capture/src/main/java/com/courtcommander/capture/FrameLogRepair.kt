package com.courtcommander.capture

import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import kotlin.math.abs

/**
 * Makes a clip's frame log one row per frame of its video, in order.
 *
 * Everything after recording reads frame k's capture time from row k of the log. Some camera drivers
 * report only part of a slow-motion burst: on 8 Dec the Nothing Phone (1) logged every other frame of
 * its 120 fps video, so each piece read as 60 fps, was judged by the blurred-streak rules, and every
 * sighting was timed twice too late. The video itself holds every frame's time, taken from the same
 * sensor clock; lined up against the rows that were logged, it gives each frame its capture time.
 */
object FrameLogRepair {
    /**
     * Rewrites [log] for [video] when the two disagree on the number of frames; returns the frames the
     * log now has, or null when it was left as it was (already one row a frame, or not lined up surely).
     */
    fun repair(video: File, log: File): Int? {
        val rows = runCatching { log.readLines() }.getOrNull() ?: return null
        if (rows.size < 3) return null
        val body = rows.drop(1).filter { it.isNotBlank() }
        val logged = body.mapNotNull { it.substringBefore(',').toLongOrNull() }.toLongArray()
        if (logged.size != body.size) return null
        val pts = runCatching { videoTimesUs(video) }.getOrNull() ?: return null
        val times = align(logged, pts) ?: return null
        // Exposure, gain and the rest are taken from the nearest logged row: they change slowly.
        val out = StringBuilder(rows[0]).append('\n')
        var j = 0
        for (t in times) {
            while (j + 1 < logged.size && abs(logged[j + 1] - t) <= abs(logged[j] - t)) j++
            out.append(t).append(body[j].substring(body[j].indexOf(','))).append('\n')
        }
        log.writeText(out.toString())
        return times.size
    }

    /**
     * Each video frame's sensor time, ns, from [videoUs] (the video's own frame times, µs, any zero)
     * lined up with the [logged] sensor times; null when the log already has a row per frame, or when
     * no lining up matches most logged rows to a frame.
     */
    fun align(logged: LongArray, videoUs: LongArray): LongArray? {
        val n = videoUs.size
        if (n < 3 || logged.size < 3) return null
        // A row per frame, give or take the odd frame at either end: nothing to mend.
        if (abs(logged.size - n) <= maxOf(2, n / 50)) return null
        val v = videoUs.sorted().map { (it - videoUs.minOrNull()!!) * 1000 }.toLongArray()
        var bestOff = 0L
        var bestHits = 0
        var bestInSpan = 0
        var bestScore = Int.MIN_VALUE
        // The log may start before the video (frames in flight as the encoder starts) and may miss its
        // first frames: every pairing of an early row with an early frame is tried. Frames come on a
        // steady beat, so a lining up some frames out matches most rows too; only the true one matches
        // the rows across the video's dropped frames as well, so a row in its span that matches no frame
        // counts against a lining up.
        for (j in 0 until minOf(logged.size, 120)) for (i in 0 until minOf(n, 8)) {
            val off = logged[j] - v[i]
            val hits = matches(logged, v, off)
            val inSpan = logged.count { it >= v.first() + off - TOL_NS && it <= v.last() + off + TOL_NS }
            val score = hits - 3 * (inSpan - hits)
            if (score > bestScore) { bestScore = score; bestOff = off; bestHits = hits; bestInSpan = inSpan }
        }
        if (bestInSpan < 3 || bestHits < MIN_MATCHED * bestInSpan) return null
        return LongArray(n) { v[it] + bestOff }
    }

    /** Logged rows within [TOL_NS] of a frame once the frames are moved by [off]. */
    private fun matches(logged: LongArray, v: LongArray, off: Long): Int {
        var i = 0
        var hits = 0
        for (t in logged) {
            while (i < v.size && v[i] + off < t - TOL_NS) i++
            if (i < v.size && abs(v[i] + off - t) <= TOL_NS) hits++
        }
        return hits
    }

    private fun videoTimesUs(video: File): LongArray {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(video.path)
            val track = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
            ex.selectTrack(track)
            val out = ArrayList<Long>()
            while (true) {
                val t = ex.sampleTime
                if (t < 0) break
                out += t
                if (!ex.advance()) break
            }
            return out.toLongArray()
        } finally {
            ex.release()
        }
    }

    // A frame and its logged row: the same sensor time, give or take the muxer's rounding to whole µs.
    private const val TOL_NS = 1_000_000L
    private const val MIN_MATCHED = 0.8
}
