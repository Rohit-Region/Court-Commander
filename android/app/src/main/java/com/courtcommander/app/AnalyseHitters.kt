package com.courtcommander.app

import android.graphics.Bitmap
import com.courtcommander.capture.FrameDecoder
import com.courtcommander.court.Body
import com.courtcommander.court.CameraPose
import com.courtcommander.court.NamedPlayer
import com.courtcommander.court.OnFeet
import com.courtcommander.court.Pixel
import com.courtcommander.court.PlayerNamer
import com.courtcommander.court.PlayerNames
import com.courtcommander.court.RacketHands
import com.courtcommander.court.ShotFacts
import com.courtcommander.court.Sport
import com.courtcommander.court.Team
import org.json.JSONObject
import java.io.File
import kotlin.math.hypot

/**
 * Who hit each shot of an analysed video. The players are found in the picture where each shot
 * starts, named P1 to P4 by court side as live play names them, and the hitter is the one whose
 * hand was nearest where the shot was first seen; failing a hand, the one standing nearest where the
 * shot was hit from. Written back into the piece's stories, so the rally list can say it.
 */
internal object AnalyseHitters {
    // The copy the person finder reads, as the live preview's: far players are found as well at this size.
    private const val LONG_SIDE = 1280

    // A hand this far from the first sighting, in body heights, is still the hitter's: the shuttle has
    // left the racket by then, a fast shot by most of a body height at 30 fps.
    private const val MAX_HAND_GAP = 1.2

    // Failing a hand, the hitter stood within this of where the shot was hit from, in metres.
    private const val MAX_FEET_GAP_M = 2.0

    // A shuttle hidden behind a player for up to this long, in seconds, is the same flight when seen again.
    private const val CONTINUE_S = 0.25
    private const val DEFAULT_FPS = 30

    // Looks a second for movement: enough for distance and heatmaps, as live play manages, and a
    // match's worth takes minutes rather than the hours every frame would.
    private const val MOVE_LOOKS_PER_S = 3

    /**
     * Names the hitters in [rally]'s stories. Their frames are the piece's own; a shot that began in
     * [before], the piece before, has negative frames, counted back from its end. Team A is on the
     * near half, as an analysed video has no score.
     */
    fun name(finder: PoseFinder, rally: SavedRally, before: File?, doubles: Boolean) {
        val file = storyFileOf(rally.video)
        val stories = StoryFile.read(file)
        if (stories.isEmpty()) return
        val cam = runCatching { camera(JSONObject(rally.court.readText())) }.getOrNull() ?: return
        val starts = stories.flatMap { it.shots }.map { it.startFrame }.toSet()
        val seen = HashMap<Int, List<NamedPlayer>>()
        fun look(video: File, wanted: Set<Int>, toStart: (Int) -> Int) {
            if (wanted.isEmpty()) return
            FrameDecoder.decodeColour(video, wanted = { it in wanted }) { i, w, h, y, u, v ->
                val (bmp, scale) = picture(w, h, y, u, v)
                val (bodies, _) = runCatching { finder.find(bmp, scale, cam) }.getOrDefault(emptyList<Body>() to emptyList())
                bmp.recycle()
                seen[toStart(i)] = PlayerNames.name(bodies, cam, Team.A, doubles)
            }
        }
        look(rally.video, starts.filter { it >= 0 }.toSet()) { it }
        val earlier = starts.filter { it < 0 }
        val beforeTotal = before?.takeIf { it.exists() && earlier.isNotEmpty() }?.let { FrameDecoder.frameCount(it) }
        if (before != null && beforeTotal != null) look(before, earlier.map { beforeTotal + it }.toSet()) { it - beforeTotal }
        val gap = ((fpsFromName(rally.video) ?: DEFAULT_FPS) * CONTINUE_S).toInt()
        // Each shot also keeps where everyone stood as it began, for the court map in the replay.
        val named = stories.map { st ->
            st.copy(shots = hitShots(st.shots, seen, gap).map { s -> s.copy(players = placed(seen[s.startFrame]) ?: s.players) })
        }.filter { it.shots.isNotEmpty() }
        StoryFile.write(file, named)
    }

    /**
     * Where everyone stood through [video], a few times a second, written to [out] at [offsetS] plus
     * the frame's own time. [namer] is shared across pieces so names carry on as they do live; team A
     * is the near half throughout, as an analysed video has no score to say when ends change.
     * Returns the looks made and the players placed over them, for the log.
     */
    fun movement(finder: PoseFinder, video: File, court: File, doubles: Boolean, namer: PlayerNamer, offsetS: Double, out: MovementLog.Analysed): Pair<Int, Int> {
        val cam = runCatching { camera(JSONObject(court.readText())) }.getOrNull() ?: return 0 to 0
        val fps = fpsFromName(video) ?: DEFAULT_FPS
        val step = maxOf(1, fps / MOVE_LOOKS_PER_S)
        var looks = 0
        var placed = 0
        FrameDecoder.decodeColour(video, wanted = { it % step == 0 }) { i, w, h, y, u, v ->
            val (bmp, scale) = picture(w, h, y, u, v)
            val bodies = runCatching { finder.find(bmp, scale, cam).first }.getOrDefault(emptyList())
            bmp.recycle()
            val t = offsetS + i.toDouble() / fps
            val dots = namer.name(bodies, cam, Team.A, doubles, t).mapNotNull { p -> p.floor?.let { MapDot(p.label, p.team == Team.A, it.first, it.second) } }
            out.add(t, dots)
            looks++
            placed += dots.size
        }
        return looks to placed
    }

    /**
     * [shots] with their hitters named, less those nobody hit: where the players were seen and no
     * hand or feet were near, or it began on a leg and would not fit, the flight was a yellow shoe, a knee sleeve or floor glare. A shot that
     * starts within [continueFrames] of the one before is that flight picked up again after being
     * hidden, and keeps the hitter it had.
     */
    internal fun hitShots(shots: List<ShotFacts>, seen: Map<Int, List<NamedPlayer>>, continueFrames: Int): List<ShotFacts> {
        val out = ArrayList<ShotFacts>()
        // Which side each name plays on, near (team A here) or far, as the players are seen.
        val teams = HashMap<String, Boolean>()
        for (s in shots) {
            val players = seen[s.startFrame]
            // A flight that would not fit, starting on a player's leg, was a yellow shoe or knee sleeve.
            val onLeg = s.speedKmh == null && players != null && s.startPx?.let { OnFeet.near(players, it) } == true
            if (onLeg) continue
            val anyone = players?.let { hitterOf(it, s) }
            val prev = out.lastOrNull()
            val continues = prev != null && s.startFrame - prev.endFrame in 0..continueFrames
            // The sides take turns, so the side that hit this is where it was hit from when the fit says,
            // else the side that did not hit the last shot. The hand nearest the first sighting is
            // often the wrong side's: the near player hides the shuttle as they hit it, and it is first
            // seen further on, by the far pair.
            val prevNear = prev?.hitter?.let { label -> teams[label] }
            val near: Boolean? = s.hit?.let { it.y < Sport.BADMINTON.netY } ?: prevNear?.not()
            val sided = if (near != null && players != null) hitterOf(players, s, near) else null
            val hitter = when {
                sided != null -> sided
                // Somebody's hand was there but on the wrong side: a real shot, hitter not known.
                near != null && anyone != null -> null
                else -> anyone
            }
            players?.forEach { teams[it.label] = it.team == Team.A }
            when {
                anyone != null -> out += s.copy(hitter = hitter)
                continues -> out += s.copy(hitter = s.hitter ?: prev!!.hitter)
                players.isNullOrEmpty() -> out += s
            }
        }
        return out
    }

    /** [players] on the court, those whose feet were placed; null when nobody was looked for at that moment. */
    internal fun placed(players: List<NamedPlayer>?): List<com.courtcommander.court.PlacedPlayer>? =
        players?.mapNotNull { p -> p.floor?.let { com.courtcommander.court.PlacedPlayer(p.label, p.team == Team.A, it.first, it.second) } }

    /** The hitter of [s] among [players], on the [near] side only when given: nearest hand to its first sighting, else nearest feet to its hit point. */
    internal fun hitterOf(players: List<NamedPlayer>, s: ShotFacts, near: Boolean? = null): String? {
        val side = if (near == null) players else players.filter { (it.team == Team.A) == near }
        s.startPx?.let { first ->
            var best: String? = null
            var bestD = Double.MAX_VALUE
            for (p in side) {
                val size = RacketHands.bodySize(p.body) ?: continue
                for (w in listOf(Body.LEFT_WRIST, Body.RIGHT_WRIST)) {
                    val q = p.body.points[w] ?: continue
                    val d = hypot(q.u - first.u, q.v - first.v) / size
                    if (d < bestD) { bestD = d; best = p.label }
                }
            }
            if (best != null && bestD <= MAX_HAND_GAP) return best
        }
        val hit = s.hit ?: return null
        return side.mapNotNull { p -> p.floor?.let { f -> p.label to hypot(f.first - hit.x, f.second - hit.y) } }
            .filter { it.second <= MAX_FEET_GAP_M }.minByOrNull { it.second }?.first
    }

    internal fun camera(court: JSONObject): CameraPose {
        val size = court.getJSONArray("size")
        val c = court.getJSONArray("corners")
        val corners = (0 until 4).map { c.getJSONArray(it).let { p -> Pixel(p.getDouble(0), p.getDouble(1)) } }
        val posts = court.optJSONArray("net_post_tops")?.let { a -> (0 until a.length()).map { a.getJSONArray(it).let { p -> Pixel(p.getDouble(0), p.getDouble(1)) } } }
        val focal = court.optDouble("focal_px").takeIf { !it.isNaN() && posts == null }
        return CameraPose.fromCorners(corners, size.getInt(0), size.getInt(1), focal, posts, lensBend(court))
    }

    /** The decoder's colour planes as a picture the person finder reads, shrunk to [LONG_SIDE]; and the scale back to frame pixels. */
    private fun picture(w: Int, h: Int, y: ByteArray, u: ByteArray, v: ByteArray): Pair<Bitmap, Double> {
        val k = maxOf(1, maxOf(w, h) / LONG_SIDE)
        val sw = w / k
        val sh = h / k
        val cw = w / 2
        val px = IntArray(sw * sh) { i ->
            val xx = (i % sw) * k
            val yy = (i / sw) * k
            // Limited-range video colour to screen colour.
            val c = 1.164 * ((y[yy * w + xx].toInt() and 0xFF) - 16)
            val d = (u[(yy / 2) * cw + xx / 2].toInt() and 0xFF) - 128
            val e = (v[(yy / 2) * cw + xx / 2].toInt() and 0xFF) - 128
            val r = (c + 1.596 * e).toInt().coerceIn(0, 255)
            val g = (c - 0.392 * d - 0.813 * e).toInt().coerceIn(0, 255)
            val b = (c + 2.017 * d).toInt().coerceIn(0, 255)
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return Bitmap.createBitmap(px, sw, sh, Bitmap.Config.ARGB_8888) to k.toDouble()
    }
}
