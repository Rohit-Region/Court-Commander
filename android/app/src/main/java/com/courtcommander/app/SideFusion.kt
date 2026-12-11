package com.courtcommander.app

import android.content.Context
import com.courtcommander.court.CameraPose
import com.courtcommander.court.FlightFit
import com.courtcommander.court.ShuttleTrack
import org.json.JSONObject
import java.io.File

/**
 * On the main phone of two: the side phone's flights for the shots of a piece. The side phone sent
 * each of its pieces with every flight it followed, each sighting timed on this phone's clock
 * ([SideLink]); a shot here is matched to the side flight with most sightings in its span, and the
 * two-view fit ([FlightFit.fitTwoView]) turns away a match whose sightings the flight does not pass
 * through. One phone alone, or no side piece covering a shot: nothing, and the shot is fitted as ever.
 */
internal object SideFusion {
    private class SideTrack(val ns: LongArray, val u: DoubleArray, val v: DoubleArray)

    private class SidePiece(val cam: CameraPose, val fps: Double, val tracks: List<SideTrack>, val firstNs: Long, val lastNs: Long)

    // Read once each: a side piece does not change after it arrives.
    private val cache = HashMap<String, SidePiece?>()

    // Set at start-up: the checks that use this run far from any screen.
    @Volatile private var app: Context? = null

    fun init(context: Context) { app = context.applicationContext }

    /**
     * For the main phone of two, a lookup from a shot to the side phone's sightings over it; null for
     * one phone. [frameLog] is this piece's frame log: each frame's capture time. A shot's frame k was
     * captured at the log's frame k - [frameShift] (the frames borrowed from the piece before, for a call).
     */
    fun provider(frameLog: File, frameShift: Int = 0): ((ShuttleTrack) -> FlightFit.SideView?)? {
        val context = app ?: return null
        if (TwoPhone.role(context) != TwoPhoneRole.MAIN) return null
        val stamps = frameLog.takeIf { it.exists() }?.readLines()?.drop(1)
            ?.mapNotNull { it.substringBefore(',').toLongOrNull() }?.distinct()?.sorted() ?: return null
        if (stamps.size < 2) return null
        val pieces = sidePieces(context, stamps.first() - WINDOW_NS, stamps.last() + WINDOW_NS)
        if (pieces.isEmpty()) return null
        return { track -> sideFor(track, stamps, frameShift, pieces) }
    }

    private fun sideFor(track: ShuttleTrack, stamps: List<Long>, shift: Int, pieces: List<SidePiece>): FlightFit.SideView? {
        val t0 = stamps.getOrNull(track.frames.first() - shift) ?: return null
        val t1 = stamps.getOrNull(track.frames.last() - shift) ?: t0
        val from = t0 - EARLY_NS
        val to = t1 + LATE_NS
        var best: Pair<SidePiece, SideTrack>? = null
        var bestCount = 0
        for (p in pieces) for (t in p.tracks) {
            val n = t.ns.count { it in from..to }
            if (n > bestCount) { bestCount = n; best = p to t }
        }
        val (piece, side) = best ?: return null
        val keep = side.ns.indices.filter { side.ns[it] in from..to }
        return FlightFit.SideView(
            piece.cam,
            DoubleArray(keep.size) { (side.ns[keep[it]] - t0) / 1e9 },
            DoubleArray(keep.size) { side.u[keep[it]] },
            DoubleArray(keep.size) { side.v[keep[it]] },
            // A 30 fps side picture is a blurred streak: its pixels count for less than the main phone's sharp ones.
            if (piece.fps <= LOW_RATE_FPS) BLURRED_WEIGHT else 1.0,
        )
    }

    /**
     * Main phone, during play: waits up to [timeoutMs] for the side phone's piece covering the end of this
     * piece ([frameLog]), so the piece is checked with both views. The side phone sends a piece several
     * seconds after it ends (it follows the shuttle in it first); checked at once, a piece would almost never
     * find its side piece there yet. True when it came; false (and the piece is checked alone) when not.
     */
    fun waitForSide(frameLog: File, timeoutMs: Long): Boolean {
        val stamps = frameLog.takeIf { it.exists() }?.readLines()?.drop(1)
            ?.mapNotNull { it.substringBefore(',').toLongOrNull() } ?: return false
        val end = stamps.maxOrNull() ?: return false
        val context = app ?: return false
        val until = System.currentTimeMillis() + timeoutMs
        while (true) {
            if (sidePieces(context, end - COVER_SLACK_NS, end + WINDOW_NS).any { it.lastNs >= end - COVER_SLACK_NS }) return true
            if (System.currentTimeMillis() >= until || !SideLink.connected) return false
            Thread.sleep(POLL_MS)
        }
    }

    // A side piece ending this close before the main piece's end still covers the shots in it.
    private const val COVER_SLACK_NS = 500_000_000L
    private const val POLL_MS = 250L

    /** Side pieces whose sightings fall in [from]..[to] (this phone's clock, ns). */
    private fun sidePieces(context: Context, from: Long, to: Long): List<SidePiece> =
        SideLink.sideDir(context).listFiles { f -> f.name.endsWith(".side.json") }.orEmpty()
            .mapNotNull { f -> synchronized(cache) { cache.getOrPut(f.name) { read(f) } } }
            .filter { it.lastNs >= from && it.firstNs <= to }

    private fun read(f: File): SidePiece? = runCatching {
        val o = JSONObject(f.readText())
        val tracks = o.getJSONArray("tracks").let { a ->
            (0 until a.length()).map { i ->
                val t = a.getJSONObject(i)
                val ns = t.getJSONArray("ns")
                val u = t.getJSONArray("u")
                val v = t.getJSONArray("v")
                SideTrack(LongArray(ns.length()) { ns.getLong(it) }, DoubleArray(u.length()) { u.getDouble(it) }, DoubleArray(v.length()) { v.getDouble(it) })
            }
        }
        val all = tracks.flatMap { it.ns.toList() }
        // The piece's own span, flights or none: a piece with no shuttle in it still says those seconds were seen.
        val first = o.optLong("first_ns").takeIf { it > 0 } ?: all.minOrNull() ?: 0L
        val last = o.optLong("last_ns").takeIf { it > 0 } ?: all.maxOrNull() ?: 0L
        SidePiece(AnalyseHitters.camera(o.getJSONObject("court")), o.optDouble("fps", 30.0), tracks, first, last)
    }.getOrNull()

    // Side pieces looked at for a main piece: its span and a little either side.
    private const val WINDOW_NS = 2_000_000_000L
    // A side flight's sightings this far before a shot's first sighting and after its last still belong to it.
    private const val EARLY_NS = 6_000_000L
    private const val LATE_NS = 300_000_000L
    private const val LOW_RATE_FPS = 60.0
    private const val BLURRED_WEIGHT = 0.4
}
