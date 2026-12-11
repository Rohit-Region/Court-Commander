package com.courtcommander.app

import com.courtcommander.court.Call
import com.courtcommander.court.EndSeen
import com.courtcommander.court.RallyEnd
import com.courtcommander.court.RallyStory
import com.courtcommander.court.ShotFacts
import com.courtcommander.court.ShotKind
import com.courtcommander.court.Vec3
import com.courtcommander.court.Verdict
import com.courtcommander.court.Pixel
import com.courtcommander.court.trusted
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Where a clip's rally stories are saved, beside it. */
internal fun storyFileOf(video: File) = File(video.parentFile, video.nameWithoutExtension + ".story.json")

/** Rally stories saved beside a clip, so Analyse lists them without fitting every shot again. */
internal object StoryFile {
    fun write(file: File, stories: List<RallyStory>) {
        val list = JSONArray()
        for (s in stories) {
            val o = JSONObject().put("end", s.end.name).put("seen", s.seen.name)
            s.call?.let { o.put("verdict", it.verdict.name).put("margin_m", it.marginM).put("sigma_m", it.sigmaM) }
            s.landing?.let { o.put("land_m", JSONArray(listOf(it.first, it.second))) }
            s.lastTouchY?.let { o.put("touch_y_m", it) }
            o.put("shots", JSONArray(s.shots.map { shotJson(it) }))
            list.put(o)
        }
        file.writeText(JSONObject().put("rallies", list).toString())
    }

    fun read(file: File): List<RallyStory> {
        if (!file.exists()) return emptyList()
        val list = runCatching { JSONObject(file.readText()).getJSONArray("rallies") }.getOrNull() ?: return emptyList()
        return (0 until list.length()).mapNotNull { i ->
            runCatching {
                val o = list.getJSONObject(i)
                val shots = o.getJSONArray("shots").let { a -> (0 until a.length()).map { shot(a.getJSONObject(it)) } }
                val call = if (o.has("verdict")) Call(Verdict.valueOf(o.getString("verdict")), o.getDouble("margin_m"), o.getDouble("sigma_m")) else null
                val land = o.optJSONArray("land_m")?.let { it.getDouble(0) to it.getDouble(1) }
                val touch = if (o.has("touch_y_m")) o.getDouble("touch_y_m") else null
                RallyStory(shots, RallyEnd.valueOf(o.getString("end")), EndSeen.valueOf(o.getString("seen")), call, land, touch)
            }.getOrNull()?.takeIf { it.shots.isNotEmpty() }
        }
    }

    internal fun shotJson(s: ShotFacts) = JSONObject()
        .put("start", s.startFrame).put("end", s.endFrame)
        .apply {
            s.speedKmh?.let { put("kmh", it) }
            s.launchDeg?.let { put("launch_deg", it) }
            s.apexM?.let { put("apex_m", it) }
            s.netClearanceM?.let { put("net_m", it) }
            s.hit?.let { put("hit_m", JSONArray(listOf(it.x, it.y, it.z))) }
            s.landing?.let { put("land_m", JSONArray(listOf(it.first, it.second))) }
            s.kind?.let { put("kind", it.name) }
            s.noSpeed?.let { put("why", it) }
            s.hitter?.let { put("hitter", it) }
            s.startPx?.let { put("start_px", JSONArray(listOf(it.u, it.v))) }
            s.velocity?.let { put("v0_mps", JSONArray(listOf(it.x, it.y, it.z))) }
            if (s.speedEstimated) put("speed_est", true)
            if (s.bothPhones) put("two_phones", true)
            if (s.players.isNotEmpty()) put("players", JSONArray(s.players.map { JSONArray().put(it.label).put(it.teamA).put(it.x).put(it.y) }))
        }

    internal fun shot(o: JSONObject): ShotFacts {
        fun opt(k: String) = if (o.has(k)) o.getDouble(k) else null
        val hit = o.optJSONArray("hit_m")?.let { Vec3(it.getDouble(0), it.getDouble(1), it.getDouble(2)) }
        val land = o.optJSONArray("land_m")?.let { it.getDouble(0) to it.getDouble(1) }
        val kind = o.optString("kind").takeIf { it.isNotEmpty() }?.let { k -> ShotKind.entries.firstOrNull { it.name == k } }
        val px = o.optJSONArray("start_px")?.let { Pixel(it.getDouble(0), it.getDouble(1)) }
        return ShotFacts(
            o.getInt("start"), o.getInt("end"), opt("kmh"), opt("launch_deg"), opt("apex_m"), opt("net_m"), hit, land, kind,
            o.optString("why").ifEmpty { null }, o.optString("hitter").ifEmpty { null }, px,
            o.optJSONArray("v0_mps")?.let { Vec3(it.getDouble(0), it.getDouble(1), it.getDouble(2)) },
            o.optJSONArray("players")?.let { a -> (0 until a.length()).map { a.getJSONArray(it).let { p -> com.courtcommander.court.PlacedPlayer(p.getString(0), p.getBoolean(1), p.getDouble(2), p.getDouble(3)) } } }.orEmpty(),
            o.optBoolean("speed_est", false),
            o.optBoolean("two_phones", false),
        // Stories saved before the check existed carry the impossible speeds too.
        ).trusted()
    }
}
