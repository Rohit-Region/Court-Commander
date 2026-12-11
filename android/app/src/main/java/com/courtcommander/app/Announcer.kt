package com.courtcommander.app

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/** How chatty the phone is: a line judge speaks up only when a call matters; training says every shot. */
enum class VoiceMode(val label: String) {
    OFF("Silent"), LINE_JUDGE("Line judge"), TRAINING("Every shot"),
    /** Silent until a player challenges; then the last call is shown, replayed and spoken. */
    CHALLENGE("Challenge only"),
}

/**
 * Says each call out loud, the way a line judge would, so players hear it
 * without walking to the phone. Uses the phone's own speech engine; nothing
 * is downloaded or sent anywhere.
 */
object Announcer {
    private var tts: TextToSpeech? = null
    private var ready = false
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    /** A landing this close to a line is worth announcing even when it is IN. */
    private const val NEAR_LINE_CM = 10.0

    fun mode(context: Context): VoiceMode =
        runCatching { VoiceMode.valueOf(prefs(context).getString("mode", null) ?: "") }.getOrDefault(VoiceMode.LINE_JUDGE)

    fun setMode(context: Context, mode: VoiceMode) = prefs(context).edit().putString("mode", mode.name).apply()

    fun init(context: Context) {
        if (tts != null) return
        tts = TextToSpeech(context.applicationContext) { status ->
            ready = status == TextToSpeech.SUCCESS
            if (ready) tts?.language = Locale.getDefault()
        }
    }

    /** [challenged]: a player asked for this call, so it is spoken whatever the voice mode. */
    fun announce(context: Context, call: RallyCall, challenged: Boolean = false) {
        if (!ready) return
        val mode = mode(context)
        val worthSaying = challenged || when (mode) {
            VoiceMode.OFF, VoiceMode.CHALLENGE -> false
            VoiceMode.LINE_JUDGE -> call.label != "IN" || kotlin.math.abs(call.marginCm) < NEAR_LINE_CM
            VoiceMode.TRAINING -> true
        }
        if (!worthSaying) return
        var words = when (call.label) {
            "IN" -> "In"
            "OUT" -> "Out!"
            "TOO CLOSE" -> "Too close to call"
            else -> "No call"
        }
        // A predicted call must never sound like a seen one.
        if (call.landingHidden && call.label != "NO CALL") words += ", predicted"
        if (mode == VoiceMode.TRAINING) call.speedKmh?.let { kmh ->
            val miles = Units.speedUnit(context) == SpeedUnit.MPH
            val n = if (miles) kmh / 1.609344 else kmh
            // Only an exact speed is said plainly; the others are said the way the screen shows them.
            val prefix = when (call.speedLabel) {
                com.courtcommander.court.SpeedConfidence.EXACT -> ""
                com.courtcommander.court.SpeedConfidence.APPROXIMATE -> "about "
                com.courtcommander.court.SpeedConfidence.AT_LEAST -> "at least "
            }
            words += ", $prefix${n.toInt()} ${if (miles) "miles" else "kilometres"} an hour"
        }
        // The verdict sting goes first; speaking over it would muddy both.
        val wait = if (Stings.enabled(context) && Stings.forCall(call.label) != null) Stings.SPEECH_DELAY_MS else 0L
        handler.postDelayed({ tts?.speak(words, TextToSpeech.QUEUE_FLUSH, null, "call-${call.rally}") }, wait)
    }

    fun shutdown() {
        tts?.shutdown()
        tts = null
        ready = false
    }

    private fun prefs(context: Context) = context.getSharedPreferences("voice", Context.MODE_PRIVATE)
}
