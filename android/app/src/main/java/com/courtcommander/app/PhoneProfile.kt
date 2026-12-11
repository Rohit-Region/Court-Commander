package com.courtcommander.app

import android.content.Context
import com.courtcommander.capture.CameraRoute
import com.courtcommander.capture.Processing
import com.courtcommander.capture.RecordMode
import com.courtcommander.capture.Tier
import org.json.JSONObject

/**
 * What the phone check measured on this phone, and what the app should do
 * with it: the tier decides which features are offered, the route and mode
 * say how to record, and [processing] says where rallies get called.
 *
 * Saved once per phone; run the check again after an Android update or a
 * new case, since either can change what the camera delivers.
 */
data class PhoneProfile(
    val tier: Tier,
    /** The camera route that delivered frames for [mode]; null when no mode passed. */
    val route: CameraRoute?,
    /** The recording mode that passed; null when none did. */
    val mode: RecordMode?,
    val measuredFps: Double?,
    val droppedFrames: Int?,
    val dropShare: Double?,
    val exposureNs: Long?,
    val iso: Int?,
    val skewNs: Long?,
    val detectMsPerFrame: Double,
    /** Null when there was no clip to decode and processing was timed on a synthetic frame. */
    val decodeMsPerFrame: Double?,
    val secondsPerCall: Double,
    val processing: Processing,
    val batteryTempC: Double?,
    val heat: String,
    /** ISO 8601 local date and time of the check. */
    val date: String,
    val model: String,
    val android: String,
) {
    /** The one line the app shows wherever it says what this phone can do. */
    val summary: String get() = "This phone: ${tier.promise}, tier ${tier.name}"

    val lineCalls: Boolean get() = tier != Tier.D

    fun toJson(): JSONObject = JSONObject()
        .put("tier", tier.name)
        .put("route", route?.key())
        .put("mode", mode?.let(::modeJson))
        .put("measured_fps", measuredFps)
        .put("dropped_frames", droppedFrames)
        .put("drop_share", dropShare)
        .put("exposure_ns", exposureNs)
        .put("iso", iso)
        .put("skew_ns", skewNs)
        .put("detect_ms_per_frame", detectMsPerFrame)
        .put("decode_ms_per_frame", decodeMsPerFrame)
        .put("seconds_per_call", secondsPerCall)
        .put("processing", processing.name)
        .put("battery_temp_c", batteryTempC)
        .put("heat", heat)
        .put("date", date)
        .put("model", model)
        .put("android", android)

    fun save(context: Context) {
        prefs(context).edit().putString(KEY, toJson().toString()).apply()
    }

    companion object {
        private const val KEY = "profile"

        private fun prefs(context: Context) = context.getSharedPreferences("phone_check", Context.MODE_PRIVATE)

        /** The saved profile, or null when the check has never run (or the saved one cannot be read). */
        fun load(context: Context): PhoneProfile? =
            prefs(context).getString(KEY, null)?.let { runCatching { fromJson(JSONObject(it)) }.getOrNull() }

        fun fromJson(j: JSONObject) = PhoneProfile(
            tier = Tier.valueOf(j.getString("tier")),
            route = j.optStringOrNull("route")?.let(CameraRoute::fromKey),
            mode = j.optJSONObject("mode")?.let(::modeFrom),
            measuredFps = j.optDoubleOrNull("measured_fps"),
            droppedFrames = j.optLongOrNull("dropped_frames")?.toInt(),
            dropShare = j.optDoubleOrNull("drop_share"),
            exposureNs = j.optLongOrNull("exposure_ns"),
            iso = j.optLongOrNull("iso")?.toInt(),
            skewNs = j.optLongOrNull("skew_ns"),
            detectMsPerFrame = j.getDouble("detect_ms_per_frame"),
            decodeMsPerFrame = j.optDoubleOrNull("decode_ms_per_frame"),
            secondsPerCall = j.getDouble("seconds_per_call"),
            processing = Processing.valueOf(j.getString("processing")),
            batteryTempC = j.optDoubleOrNull("battery_temp_c"),
            heat = j.optString("heat"),
            date = j.optString("date"),
            model = j.optString("model"),
            android = j.optString("android"),
        )

        private fun modeJson(m: RecordMode): JSONObject {
            val j = JSONObject().put("width", m.width).put("height", m.height).put("fps", m.fps)
            return when (m) {
                is RecordMode.HighSpeed -> j.put("kind", "slow_motion").put("exposure_compensation", m.exposureCompensation)
                is RecordMode.FixedShutter -> j.put("kind", "fixed_shutter").put("exposure_ns", m.exposureNs).put("iso", m.iso)
                is RecordMode.Ordinary -> j.put("kind", "ordinary")
            }
        }

        private fun modeFrom(j: JSONObject): RecordMode? {
            val w = j.getInt("width")
            val h = j.getInt("height")
            val fps = j.getInt("fps")
            return when (j.optString("kind")) {
                "slow_motion" -> RecordMode.HighSpeed(w, h, fps, j.optInt("exposure_compensation", -2))
                "fixed_shutter" -> RecordMode.FixedShutter(w, h, fps, j.optLong("exposure_ns", 1_000_000L), j.optInt("iso", 1600))
                "ordinary" -> RecordMode.Ordinary(w, h, fps)
                else -> null
            }
        }

        // org.json turns a put(null) into a missing key, and opt* would read that as 0.
        private fun JSONObject.optDoubleOrNull(k: String) = if (has(k) && !isNull(k)) getDouble(k) else null
        private fun JSONObject.optLongOrNull(k: String) = if (has(k) && !isNull(k)) getLong(k) else null
        private fun JSONObject.optStringOrNull(k: String) = if (has(k) && !isNull(k)) getString(k) else null
    }
}
