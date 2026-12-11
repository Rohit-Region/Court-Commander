package com.courtcommander.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Process
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** How the whole match is kept for watching back; rally clips are kept in full in every case. */
enum class MatchVideo(val label: String, val key: String) {
    OFF("Off", "off"),
    SMALL("Small", "small"),
    FULL("Full quality", "full"),
}

/**
 * The whole of the current match, kept so it can be watched back once it is
 * over: every automatic segment in the order it was filmed. Starting a new
 * match deletes it; the rally clips stay in History either way.
 *
 * [MatchVideo.FULL] keeps the 240 fps segments as filmed: about 750 MB a
 * minute, 15 GB for a 20 minute match, with slow motion anywhere. Rally
 * segments stay where History keeps them and are only listed here; the rest
 * move into a folder of their own. [MatchVideo.SMALL] keeps a 30 fps copy of
 * every segment instead, about 0.5 to 1 GB a match, made in the background
 * once recording stops. Past [CAP_BYTES], or with little storage left, the play
 * between rallies stops being kept.
 */
object MatchFootage {
    /** Length of an automatic segment, so a part's number gives its time into the match. */
    const val PIECE_SECONDS = 8

    private const val CAP_BYTES = 20_000_000_000L
    private const val MIN_FREE_BYTES = 3_000_000_000L
    private const val KEEP_PLAY_FREE_BYTES = 8_000_000_000L
    private const val MANIFEST = "match.json"
    private val SIDECARS = listOf(".frames.csv", ".court.json", ".phonecall.json", ".labels.json", ".ending.json", ".story.json")

    /** One segment of the match; [rally] is its rally number when a call was made in it. */
    class Piece(val video: File, val rally: Int?)

    class Match(val started: Long, val pieces: List<Piece>, val capped: Boolean) {
        val rallies get() = pieces.count { it.rally != null }
        val bytes get() = pieces.sumOf { it.video.length() }
    }

    /** Segments still being shrunk; the match is complete when this reaches 0. */
    var pending by mutableIntStateOf(0)
        private set

    // One thread, so segments join the match in the order they were filmed, at low priority so
    // line calls always come first.
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "match-footage").apply { isDaemon = true }
    }
    // Lazy: unit tests load this object without an Android main thread.
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /**
     * True while the camera records: shrinking waits, because it competes with the line calls for the
     * phone's video decoders and its processor, and a 240 fps part takes a minute or more to shrink.
     */
    @Volatile var recording = false

    /** Bumped by every new match, so work queued for the old one is thrown away. */
    @Volatile private var generation = 0

    private fun prefs(context: Context) = context.getSharedPreferences("match", Context.MODE_PRIVATE)

    fun mode(context: Context): MatchVideo =
        prefs(context).getString("video", null)?.let { k -> MatchVideo.entries.firstOrNull { it.key == k } } ?: MatchVideo.SMALL

    fun setMode(context: Context, mode: MatchVideo) = prefs(context).edit().putString("video", mode.key).apply()

    private fun dir(context: Context) = File(StoragePolicy.clipsDir(context) ?: context.filesDir, "match")

    /** Adds the next segment of the match, in filming order; the heavy part runs in the background. */
    fun keep(context: Context, segment: SavedRally, called: Boolean) {
        // A piece with play in it (its story saved) stays as filmed beside the called ones, so the
        // match opens shot by shot from History; only when storage is getting short does it shrink.
        val whole = called || ((storyFileOf(segment.video).exists() || playMarkOf(segment.video).exists()) && segment.video.parentFile.usableSpace > KEEP_PLAY_FREE_BYTES)
        val mode = mode(context)
        val dir = dir(context)
        val gen = generation
        if (!whole) dropSidecars(segment)
        main.post { pending++ }
        worker.execute {
            try {
                when (mode) {
                    MatchVideo.OFF -> if (!whole) segment.video.delete()
                    MatchVideo.FULL -> keepIn(dir, segment, whole, gen = gen, numbered = called)
                    MatchVideo.SMALL -> keepSmall(dir, segment, whole, gen, numbered = called)
                }
            } finally {
                main.post { pending-- }
            }
        }
    }

    private fun keepSmall(dir: File, segment: SavedRally, called: Boolean, gen: Int, numbered: Boolean = called) {
        if (gen != generation) {
            if (!called) segment.video.delete()
            return
        }
        dir.mkdirs()
        if (dir.usableSpace <= MIN_FREE_BYTES) {
            if (called) append(dir, segment.video, numbered, gen) else segment.video.delete()
            markCapped(dir)
            return
        }
        while (recording && gen == generation) Thread.sleep(1_000)
        if (gen != generation) {
            if (!called) segment.video.delete()
            return
        }
        val small = File(dir, segment.video.nameWithoutExtension + "-small.mp4")
        val shrunk = runCatching { PartShrinker.shrink(segment.video, small) }.isSuccess
        if (!shrunk) {
            // A phone that cannot shrink a part still gets it, at full size.
            keepIn(dir, segment, called, gen = gen, numbered = numbered)
            return
        }
        if (!called) segment.video.delete()
        append(dir, small, numbered, gen) || small.delete()
    }

    @Synchronized
    internal fun keepIn(
        dir: File,
        segment: SavedRally,
        called: Boolean,
        capBytes: Long = CAP_BYTES,
        minFreeBytes: Long = MIN_FREE_BYTES,
        gen: Int = generation,
        numbered: Boolean = called,
    ) {
        if (gen != generation) {
            if (!called) segment.video.delete()
            return
        }
        dir.mkdirs()
        if (called) {
            append(dir, segment.video, numbered, gen)
        } else {
            val used = dir.listFiles().orEmpty().sumOf { it.length() }
            val room = used + segment.video.length() <= capBytes && dir.usableSpace > minFreeBytes
            val moved = File(dir, segment.video.name)
            if (room && segment.video.renameTo(moved)) {
                append(dir, moved, false, gen)
            } else {
                segment.video.delete()
                markCapped(dir)
            }
            // Its court and call files only mattered for finding a rally in it.
            dropSidecars(segment)
        }
    }

    private fun dropSidecars(segment: SavedRally) = SIDECARS.forEach { suffix ->
        File(segment.video.parentFile, segment.video.nameWithoutExtension + suffix).delete()
    }

    private fun readManifest(dir: File): JSONObject =
        runCatching { JSONObject(File(dir, MANIFEST).readText()) }.getOrNull()
            ?: JSONObject().put("started", System.currentTimeMillis()).put("pieces", JSONArray()).put("capped", false)

    /** False when a new match started meanwhile, so the part belongs to nothing. */
    @Synchronized
    private fun append(dir: File, video: File, called: Boolean, gen: Int): Boolean {
        if (gen != generation) return false
        dir.mkdirs()
        val o = readManifest(dir)
        val pieces = o.getJSONArray("pieces")
        val number = if (called) (0 until pieces.length()).count { !pieces.getJSONObject(it).isNull("rally") } + 1 else null
        pieces.put(JSONObject().put("path", video.absolutePath).put("rally", number ?: JSONObject.NULL))
        File(dir, MANIFEST).writeText(o.toString())
        return true
    }

    @Synchronized
    private fun markCapped(dir: File) {
        File(dir, MANIFEST).writeText(readManifest(dir).put("capped", true).toString())
    }

    /** Deletes the last match's footage. Its rally clips stay in History. */
    @Synchronized
    fun clear(context: Context) {
        generation++
        dir(context).deleteRecursively()
    }

    /** Null when no match has been filmed since the last new match. */
    fun load(context: Context): Match? = loadFrom(dir(context))

    internal fun loadFrom(dir: File): Match? {
        val o = runCatching { JSONObject(File(dir, MANIFEST).readText()) }.getOrNull() ?: return null
        val a = o.getJSONArray("pieces")
        val pieces = (0 until a.length()).map { a.getJSONObject(it) }
            .map { Piece(File(it.getString("path")), if (it.isNull("rally")) null else it.getInt("rally")) }
            // A rally clip deleted from History leaves a gap rather than a broken piece.
            .filter { it.video.exists() }
        if (pieces.isEmpty()) return null
        return Match(o.optLong("started"), pieces, o.optBoolean("capped"))
    }
}
