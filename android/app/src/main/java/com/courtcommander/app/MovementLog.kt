package com.courtcommander.app

import android.content.Context
import com.courtcommander.court.MoveSample
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Where every player stood while the phone watched, a line per placing, a file per session: what the
 * movement stats are worked out from afterwards. A few placings a second for an hour is a few
 * hundred kilobytes.
 */
internal object MovementLog {
    private const val DIR = "movement"
    // Nobody placed for this long, and the next placing starts a new session.
    private const val NEW_SESSION_MS = 10 * 60_000L

    private var file: File? = null
    private var startedAt = 0L
    private var lastAt = 0L

    /** Adds the players placed now; [rally] is the rally in play, null between rallies. Called from the tracker's thread. */
    @Synchronized
    fun add(context: Context, players: List<MapDot>, rally: Int?) {
        if (players.isEmpty()) return
        val now = System.currentTimeMillis()
        if (file == null || now - lastAt > NEW_SESSION_MS) {
            file = File(dir(context), stamp(now) + ".csv")
            startedAt = now
        }
        lastAt = now
        runCatching { file!!.appendText(lines((now - startedAt) / 1000.0, players, rally)) }
    }

    /**
     * A session worked out afterwards from filmed video, its times the video's own. Named after when
     * the video began, so analysing the same video again replaces it rather than adding another.
     */
    class Analysed(context: Context, startedAtMs: Long) {
        private val file = File(dir(context), stamp(startedAtMs) + ANALYSED + ".csv").apply { delete() }

        fun add(t: Double, players: List<MapDot>) {
            if (players.isNotEmpty()) runCatching { file.appendText(lines(t, players, null)) }
        }
    }

    /** Whether [f] was worked out from video afterwards rather than watched live. */
    fun analysed(f: File) = f.nameWithoutExtension.endsWith(ANALYSED)

    private const val ANALYSED = "-video"

    private fun dir(context: Context) = File(context.filesDir, DIR).apply { mkdirs() }

    private fun stamp(ms: Long) = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(ms))

    private fun lines(t: Double, players: List<MapDot>, rally: Int?) =
        players.joinToString("") { p -> "%.2f,%s,%d,%.2f,%.2f,%s\n".format(Locale.US, t, p.label, if (p.teamA) 1 else 0, p.x, p.y, rally?.toString().orEmpty()) }

    /** Every session saved, newest first. */
    fun sessions(context: Context): List<File> =
        File(context.filesDir, DIR).listFiles { f -> f.name.endsWith(".csv") }.orEmpty().sortedByDescending { it.name }

    /** When a session started, from its name (the parse stops at the date, so an analysed one's suffix is ignored). */
    fun startOf(f: File): Date? = runCatching { SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).parse(f.nameWithoutExtension) }.getOrNull()

    fun read(f: File): List<MoveSample> = parse(f.readLines())

    internal fun parse(lines: List<String>): List<MoveSample> = lines.mapNotNull { line ->
        val c = line.split(',')
        if (c.size < 6) return@mapNotNull null
        runCatching { MoveSample(c[0].toDouble(), c[1], c[2] == "1", c[3].toDouble(), c[4].toDouble(), c[5].toIntOrNull()) }.getOrNull()
    }

    fun delete(f: File) {
        f.delete()
    }
}
