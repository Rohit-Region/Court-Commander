package com.courtcommander.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** The drop self-check from the server: does gravity confirm the frame rate, and how fast does this shuttle fall. */
data class DropResult(val ok: Boolean, val message: String, val terminalVelocity: Double, val fpsSuggested: Double?) {
    companion object {
        fun fromJson(o: JSONObject) = DropResult(
            ok = o.getBoolean("ok"),
            message = o.getString("message"),
            terminalVelocity = o.getDouble("vt"),
            fpsSuggested = if (o.isNull("fps_suggested")) null else o.getDouble("fps_suggested"),
        )
    }
}

/** One line call from the court-side server (courtcmd/server.py). */
data class RallyCall(
    val rally: Int,
    val verdict: String,
    val marginCm: Double,
    val sigmaCm: Double,
    val speedKmh: Double?,
    val secondsToCall: Double,
    /** Frame of the clip where the shuttle touched down, for the slow-motion replay. */
    val landingFrame: Int? = null,
    /** Landing point on the floor in court metres: x across from the left doubles sideline, y from the near baseline. */
    val landingX: Double? = null,
    val landingY: Double? = null,
    val singles: Boolean = false,
    /** Set when the court lines have shifted since Save court: the tripod moved. */
    val courtMovedPx: Double? = null,
    /** How much the speed can be trusted: exact, approximate, or only a lower bound when the hit was out of view. */
    val speedLabel: com.courtcommander.court.SpeedConfidence = com.courtcommander.court.SpeedConfidence.APPROXIMATE,
    /** Points along the fitted flight down to the landing, for the 3D replay; null when the call carries none. */
    val flightPath: List<com.courtcommander.court.Vec3>? = null,
    /** The landing was hidden and is predicted from the flight before it; the error bar is widened to match. */
    val landingHidden: Boolean = false,
    /** Where the phone stood, court metres: the tripod drawn in the 3D replay. Null for calls made before it was kept. */
    val phoneAt: com.courtcommander.court.Vec3? = null,
) {
    /** The speed as players should read it: in their units, with ~ or the at-least sign when it is not exact. */
    fun speedText(): String? = speedKmh?.let { SpeedFormat.format(it, speedLabel) }

    /**
     * How the landing is known, worded the same on every screen: seen on the floor, or predicted from
     * the flight before it with the range the call was judged on (two sigmas either way).
     */
    val landingSource: String
        get() = if (landingHidden) "PREDICTED ±%.0f CM".format(2 * sigmaCm) else "SEEN"

    /** The server's verdict words, shortened for the call card. */
    val label: String
        get() = when {
            verdict.startsWith("TOO CLOSE") -> "TOO CLOSE"
            verdict.startsWith("NO CALL") -> "NO CALL"
            else -> verdict
        }

    companion object {
        fun fromJson(o: JSONObject) = RallyCall(
            rally = o.getInt("rally"),
            verdict = o.getString("call"),
            marginCm = o.getDouble("margin_cm"),
            sigmaCm = o.getDouble("sigma_cm"),
            speedKmh = if (o.isNull("first_speed_kmh")) null else o.getDouble("first_speed_kmh"),
            secondsToCall = o.optDouble("seconds_to_call", 0.0),
            landingFrame = if (o.isNull("landing_frame")) null else o.optInt("landing_frame"),
            landingX = o.optJSONArray("landing_xy_m")?.optDouble(0),
            landingY = o.optJSONArray("landing_xy_m")?.optDouble(1),
            singles = o.optString("mode") == "singles",
            courtMovedPx = if (o.has("court_moved_px")) o.getDouble("court_moved_px") else null,
            speedLabel = com.courtcommander.court.SpeedConfidence.entries.firstOrNull { it.key == o.optString("speed_label") }
                ?: com.courtcommander.court.SpeedConfidence.APPROXIMATE,
            flightPath = o.optJSONArray("flight_xyz_m")?.let { a -> com.courtcommander.court.Replay3D.decode(DoubleArray(a.length()) { a.optDouble(it) }) },
            landingHidden = o.optBoolean("landing_hidden"),
            phoneAt = o.optJSONArray("phone_xyz_m")?.let { com.courtcommander.court.Vec3(it.getDouble(0), it.getDouble(1), it.getDouble(2)) },
        )
    }
}

/**
 * Talks to the laptop that makes the calls: live over the phone's hotspot, or
 * later at home over Wi-Fi for rallies saved on court. Milestone M3 moves the
 * calls onto the phone.
 * Network work runs on one background thread, results come back on the main thread.
 */
class LaptopLink(context: Context) {
    private val prefs = context.getSharedPreferences("laptop", Context.MODE_PRIVATE)
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /** host:port of the laptop, as typed by the user, e.g. 192.168.43.20:8765. */
    var address: String
        get() = prefs.getString("address", "") ?: ""
        set(value) = prefs.edit().putString("address", value.trim()).apply()

    fun health(done: (Result<Boolean>) -> Unit) = run(done) {
        JSONObject(request("GET", "/health")).getBoolean("calibrated")
    }

    /** The court as the server expects it; corners in video pixels: near-left, near-right, far-right, far-left. */
    fun courtJson(
        width: Int,
        height: Int,
        corners: List<Pair<Float, Float>>,
        focalPx: Float?,
        singles: Boolean,
        postTops: List<Pair<Float, Float>>? = null,
        terminalVelocity: Double? = null,
    ): String {
        fun points(ps: List<Pair<Float, Float>>) = JSONArray(ps.map { JSONArray(listOf(it.first.toDouble(), it.second.toDouble())) })
        val cfg = JSONObject()
            .put("size", JSONArray(listOf(width, height)))
            .put("corners", points(corners))
            .put("mode", if (singles) "singles" else "doubles")
        terminalVelocity?.let { cfg.put("vt", it) }
        // The post tops measure the lens on court; the phone's own figure is only used without them,
        // because slow-motion modes may crop the sensor and make that figure wrong.
        if (postTops != null) cfg.put("net_post_tops", points(postTops))
        else focalPx?.let { cfg.put("focal_px", it.toDouble()) }
        return cfg.toString()
    }

    fun sendCourt(courtJson: String, done: (Result<Unit>) -> Unit) = run(done) { putCourt(courtJson) }

    /** Calls one rally now and keeps the answer beside the clip. */
    fun sendRally(rally: SavedRally, done: (Result<RallyCall>) -> Unit) = run(done) { call(rally) }

    /**
     * Calls every saved rally that has no call yet, oldest first, each against
     * the court it was filmed with. [progress] gets (done, total) on the main thread.
     */
    fun sendSaved(rallies: List<SavedRally>, progress: (Int, Int) -> Unit, done: (Result<Int>) -> Unit) = run(done) {
        val todo = rallies.filter { it.call == null }.reversed()
        todo.forEachIndexed { i, r ->
            main.post { progress(i, todo.size) }
            putCourt(r.court.readText())
            call(r)
        }
        todo.size
    }

    /** The laptop's verdict on a drop-check clip; kept beside the clip as NAME.drop.json. */
    fun sendDrop(rally: SavedRally, done: (Result<DropResult>) -> Unit) = run(done) { drop(rally) }

    /** Checks every saved drop clip that has no verdict yet; returns the newest verdict. */
    fun sendSavedDrops(drops: List<SavedRally>, done: (Result<DropResult?>) -> Unit) = run(done) {
        drops.sortedBy { it.video.lastModified() }.map { drop(it) }.lastOrNull()
    }

    private fun drop(rally: SavedRally): DropResult {
        putCourt(rally.court.readText())
        val body = upload("/dropcheck", rally)
        rally.dropFile.writeText(body)
        return DropResult.fromJson(JSONObject(body))
    }

    private fun putCourt(courtJson: String) {
        request("PUT", "/calibration", courtJson.toByteArray(), "application/json")
    }

    private fun call(rally: SavedRally): RallyCall {
        val mode = if (rally.singles) "singles" else "doubles"
        val body = upload("/rally?mode=$mode", rally)
        rally.saveCall(body)
        return RallyCall.fromJson(JSONObject(body))
    }

    private fun upload(path: String, rally: SavedRally): String {
        val video = rally.video
        val frames = rally.frames
        val boundary = "courtcmd-" + System.nanoTime()
        val parts = listOfNotNull("video" to video, frames.takeIf { it.exists() }?.let { "frames" to it })
        val heads = parts.map { (name, file) ->
            "--$boundary\r\nContent-Disposition: form-data; name=\"$name\"; filename=\"${file.name}\"\r\n" +
                "Content-Type: application/octet-stream\r\n\r\n"
        }
        val tail = "--$boundary--\r\n"
        val length = parts.indices.sumOf { heads[it].length + parts[it].second.length() + 2 } + tail.length
        return request("POST", path, contentType = "multipart/form-data; boundary=$boundary", length = length) { out ->
            parts.forEachIndexed { i, (_, file) ->
                out.write(heads[i].toByteArray())
                file.inputStream().use { it.copyTo(out) }
                out.write("\r\n".toByteArray())
            }
            out.write(tail.toByteArray())
        }
    }

    private fun <T> run(done: (Result<T>) -> Unit, work: () -> T) {
        worker.execute {
            val result = runCatching(work)
            main.post { done(result) }
        }
    }

    private fun request(
        method: String,
        path: String,
        bytes: ByteArray? = null,
        contentType: String? = null,
        length: Long = bytes?.size?.toLong() ?: 0L,
        write: ((java.io.OutputStream) -> Unit)? = bytes?.let { b -> { out -> out.write(b) } },
    ): String {
        require(address.isNotEmpty()) { "Enter the laptop's address first" }
        val conn = URL("http://$address$path").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 3_000
            // Analysing a rally takes a few seconds on the laptop; uploading 60 MB over a hotspot takes longer.
            conn.readTimeout = 120_000
            if (write != null) {
                conn.doOutput = true
                contentType?.let { conn.setRequestProperty("Content-Type", it) }
                conn.setFixedLengthStreamingMode(length)
                conn.outputStream.use(write)
            }
            val ok = conn.responseCode in 200..299
            val text = (if (ok) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            if (!ok) {
                val reason = runCatching { JSONObject(text).getString("error") }.getOrDefault("HTTP ${conn.responseCode}")
                throw IllegalStateException(reason)
            }
            return text
        } finally {
            conn.disconnect()
        }
    }
}
