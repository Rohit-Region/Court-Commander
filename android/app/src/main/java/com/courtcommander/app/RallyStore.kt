package com.courtcommander.app

import org.json.JSONObject
import java.io.File

/**
 * A recorded rally and its sidecar files, all named after the video:
 * NAME.frames.csv (frame timing), NAME.court.json (the court it was filmed
 * against) and, once called, NAME.call.json (the laptop's answer).
 *
 * Keeping the court beside each clip makes every rally self-contained: it can
 * be called on court, at home hours later, or on the laptop after an adb pull.
 */
class SavedRally(val video: File) {
    private fun sidecar(suffix: String) = File(video.parentFile, video.nameWithoutExtension + suffix)
    val frames get() = sidecar(".frames.csv")
    val court get() = sidecar(".court.json")
    val callFile get() = sidecar(".call.json")

    /** Where the chalk mark showed the shuttle landed, typed in on court: cm from the nearest line, + is in. */
    val truthFile get() = sidecar(".truth.json")

    val truthCm: Double?
        get() = truthFile.takeIf { it.exists() }?.let { runCatching { JSONObject(it.readText()).getDouble("margin_cm") }.getOrNull() }

    fun saveTruth(marginCm: Double) = truthFile.writeText(JSONObject().put("margin_cm", marginCm).toString())

    val call: RallyCall?
        get() = callFile.takeIf { it.exists() }?.let { runCatching { RallyCall.fromJson(JSONObject(it.readText())) }.getOrNull() }

    /** The call the phone made by itself (NAME.phonecall.json), kept apart so the laptop can still cross-check it. */
    val phoneCall: RallyCall?
        get() = sidecar(".phonecall.json").takeIf { it.exists() }
            ?.let { runCatching { RallyCall.fromJson(JSONObject(it.readText())) }.getOrNull() }

    val singles: Boolean
        get() = runCatching { JSONObject(court.readText()).optString("mode") == "singles" }.getOrDefault(false)

    fun saveCall(json: String) = callFile.writeText(json)

    /** A drop-check clip rather than a rally: one shuttle dropped to check the frame rate and its fall speed. */
    val dropFile get() = sidecar(".drop.json")
    val isDrop get() = sidecar(".drop").exists() || dropFile.exists()

    fun markDrop() = sidecar(".drop").writeText("")
}

object RallyStore {
    /** Rallies that have a court, newest first. */
    fun list(dir: File): List<SavedRally> =
        dir.listFiles { f -> f.extension == "mp4" }.orEmpty()
            .map(::SavedRally)
            .filter { it.court.exists() && it.video.length() > 0 && !it.isDrop }
            .sortedByDescending { it.video.lastModified() }

    /** Drop-check clips that have not been checked yet. */
    fun uncheckedDrops(dir: File): List<SavedRally> =
        dir.listFiles { f -> f.extension == "mp4" }.orEmpty().map(::SavedRally)
            .filter { it.isDrop && !it.dropFile.exists() && it.court.exists() }

    fun attachCourt(video: File, courtJson: String): SavedRally =
        SavedRally(video).also { it.court.writeText(courtJson) }
}

/**
 * Where the phone stood for [video], court metres, from the court saved beside it; null when it has
 * none or the court cannot be solved. For the tripod in the 3D replays of calls made before the call
 * kept it itself.
 */
internal fun phoneOf(video: File?): com.courtcommander.court.Vec3? {
    val court = video?.let { SavedRally(it).court }?.takeIf { it.exists() } ?: return null
    return runCatching { AnalyseHitters.camera(org.json.JSONObject(court.readText())).position }.getOrNull()
}

/** Marks a piece live tracking saw play in, left unchecked in a long session: kept whole, checked when opened shot by shot. */
internal fun playMarkOf(video: File) = File(video.parentFile, video.nameWithoutExtension + ".play")

/** What the Play screen shows about the saved rallies, read once per change rather than on every redraw. */
class RallyInfo(val rallies: List<SavedRally>, val waiting: Int, val latest: List<Triple<SavedRally, RallyCall, Boolean>>) {
    companion object {
        val EMPTY = RallyInfo(emptyList(), 0, emptyList())

        fun of(rallies: List<SavedRally>): RallyInfo {
            val latest = rallies.asSequence()
                .mapNotNull { r -> r.call?.let { Triple(r, it, false) } ?: r.phoneCall?.let { Triple(r, it, true) } }
                .take(5).toList()
            return RallyInfo(rallies, rallies.count { it.call == null }, latest)
        }
    }
}
