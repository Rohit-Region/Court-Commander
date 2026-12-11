package com.courtcommander.app

import android.content.Context
import android.content.Intent
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Starts History's "Check again at full detail" for a day of clips from a laptop, with
 * `adb shell am start -n com.courtcommander.app/.MainActivity --es analyse_day 20261119`.
 *
 * Re-checking hundreds of old clips is hours of work for the phone; started this way it needs no
 * taps on a phone that is busy on a tripod, and runs exactly the code the History button runs.
 */
internal object AdbAnalyse {
    const val EXTRA = "analyse_day"
    private val NAME = Regex("shot-(\\d{8})-(\\d{6})")
    private val FORMAT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")

    fun handle(context: Context, intent: Intent?) {
        sendSidePiece(context, intent)
        replay(context, intent)
        val day = intent?.getStringExtra(EXTRA)?.takeIf { it.matches(Regex("\\d{8}")) } ?: return
        // Read once: a relaunch of the activity must not start the same day again.
        intent.removeExtra(EXTRA)
        val dir = StoragePolicy.clipsDir(context) ?: return
        // As History lists them: filmed here (not cut from an imported video) and with a court saved.
        val videos = dir.listFiles { f -> f.extension == "mp4" && f.name.startsWith("shot-$day-") }.orEmpty()
            .filter { SavedRally(it).court.exists() }
            .mapNotNull { v -> takenMs(v)?.let { v to it } }
        SessionLog.event("adb_analyse", "day" to day, "clips" to videos.size, "busy" to VideoImport.busy)
        // Beside the clips as well, where the laptop can read it: the session log is private to the app.
        runCatching {
            File(dir.parentFile, "adb_analyse.txt").appendText("${java.util.Date()} day=$day clips=${videos.size} busy=${VideoImport.busy} stage=${VideoImport.stage} status=${VideoImport.status}\n")
        }
        if (videos.isEmpty() || VideoImport.busy) return
        val date = LocalDateTime.parse(day + "000000", FORMAT).toLocalDate()
        VideoImport.openSession(context, "Play · " + date.format(DateTimeFormatter.ofPattern("d MMM")), day, videos, again = true)
    }

    private fun takenMs(video: File): Long? = NAME.find(video.name)?.let { m ->
        runCatching { LocalDateTime.parse(m.groupValues[1] + m.groupValues[2], FORMAT).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() }.getOrNull()
    }

    /**
     * Side camera: sends a piece already on this phone to the main phone, as if just filmed, with
     * `--es side_send shot-....mp4`. For testing the link and the side's shuttle finding off court.
     */
    private fun sendSidePiece(context: Context, intent: Intent?) {
        val name = intent?.getStringExtra(SIDE_SEND)?.takeIf { it.endsWith(".mp4") && '/' !in it } ?: return
        intent.removeExtra(SIDE_SEND)
        val video = File(StoragePolicy.clipsDir(context) ?: return, name)
        SessionLog.event("adb_side_send", "file" to name, "exists" to video.exists(), "side" to TwoPhone.isSide(context))
        if (!video.exists() || !TwoPhone.isSide(context)) return
        SideLink.startSide(context)
        SideLink.sendPiece(context, SavedRally(video))
    }

    private const val SIDE_SEND = "side_send"

    /**
     * Plays a video on Play in place of the camera, for testing live play at a desk, with
     * `--es replay shot-....mp4` (a clip beside the others, or a path in the app's files); `off` goes
     * back to the camera. See [Replay].
     */
    private fun replay(context: Context, intent: Intent?) {
        replayDay(context, intent)
        val name = intent?.getStringExtra(REPLAY) ?: return
        intent.removeExtra(REPLAY)
        if (name == "off") return Replay.use(null)
        val file = (if ('/' in name) File(name) else File(StoragePolicy.clipsDir(context) ?: return, name)).takeIf { it.exists() && it.extension == "mp4" }
        SessionLog.event("adb_replay", "file" to name, "exists" to (file != null))
        file?.let { Replay.use(it) }
    }

    private const val REPLAY = "replay"

    /**
     * Plays a run of one day's clips one after another as a session, with
     * `--es replay_day 20261208 --es replay_from 082156 --es replay_to 082343` (times optional, inclusive).
     */
    private fun replayDay(context: Context, intent: Intent?) {
        val day = intent?.getStringExtra(REPLAY_DAY)?.takeIf { it.matches(Regex("\\d{8}")) } ?: return
        val from = intent.getStringExtra(REPLAY_FROM) ?: "000000"
        val to = intent.getStringExtra(REPLAY_TO) ?: "235959"
        intent.removeExtra(REPLAY_DAY)
        // `--ez replay_match true` plays the day's whole match from its match folder: pieces filmed back to
        // back. The loose clips are pieces kept with gaps of up to 45 s between them, so a replay of them cut
        // rallies at every join and counted the wrong rallies.
        val match = intent.getBooleanExtra(REPLAY_MATCH, false)
        val clipsDir = StoragePolicy.clipsDir(context) ?: return
        val dir = if (match) java.io.File(clipsDir, "match") else clipsDir
        val clips = dir.listFiles { f -> f.extension == "mp4" && f.name.startsWith("shot-$day-") && f.length() > 0 }.orEmpty()
            .filter { NAME.find(it.name)?.groupValues?.get(2)?.let { t -> t in from..to } == true }
            .sortedBy { it.name }
        SessionLog.event("adb_replay_day", "day" to day, "from" to from, "to" to to, "clips" to clips.size, "match" to match)
        if (clips.isNotEmpty()) Replay.useAll(clips)
    }

    private const val REPLAY_DAY = "replay_day"
    private const val REPLAY_FROM = "replay_from"
    private const val REPLAY_TO = "replay_to"
    private const val REPLAY_MATCH = "replay_match"
}
