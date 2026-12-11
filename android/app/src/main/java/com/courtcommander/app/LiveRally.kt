package com.courtcommander.app

import com.courtcommander.court.RallyCounter
import com.courtcommander.court.RallyStory
import com.courtcommander.court.ShotFacts
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** A shot placed in time: [atS] and [endS] in seconds since the epoch, so shots from different pieces order. */
internal class TimedShot(val atS: Double, val endS: Double, val facts: ShotFacts)

/**
 * The rally being played, shot by shot, for the live screen. Shots reach Play piece by piece, seconds
 * after they were hit and not always in order (pieces are checked as the phone keeps up), so each is
 * placed by when it was filmed and the rally is read off the timeline as History reads it: a quiet gap
 * longer than [RallyCounter.RALLY_GAP_S] starts a new one.
 */
internal object LiveRally {
    private val NAME = Regex("shot-(\\d{8})-(\\d{6})-(\\d+)fps")
    private val FORMAT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")

    /** Every shot of [stories] from piece [video], placed in time; empty when the piece's name gives no time. */
    fun timed(stories: List<RallyStory>, video: File): List<TimedShot> {
        val m = NAME.find(video.name) ?: return emptyList()
        val start = runCatching {
            LocalDateTime.parse(m.groupValues[1] + m.groupValues[2], FORMAT).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() / 1000.0
        }.getOrNull() ?: return emptyList()
        val fps = m.groupValues[3].toDouble()
        return stories.flatMap { it.shots }.map { TimedShot(start + it.startFrame / fps, start + it.endFrame / fps, it) }
    }

    /**
     * [current] with [added] merged in, in playing order, cut to the latest rally. A shot already held
     * (the same piece read again) is not added twice.
     */
    fun merge(current: List<TimedShot>, added: List<TimedShot>): List<TimedShot> {
        val all = (current + added).distinctBy { Math.round(it.atS * 100) }.sortedBy { it.atS }
        if (all.isEmpty()) return all
        var from = 0
        var lastEnd = all[0].endS
        for (i in 1 until all.size) {
            if (all[i].atS - lastEnd > RallyCounter.RALLY_GAP_S) from = i
            lastEnd = if (i == from) all[i].endS else maxOf(lastEnd, all[i].endS)
        }
        return all.subList(from, all.size).toList()
    }

    /** Shots hit in [rally] that were never seen, estimated from its quiet gaps as History does. */
    fun unseen(rally: List<TimedShot>): Int = missedShotsIn(rally.map { it.atS to it.endS })
}
