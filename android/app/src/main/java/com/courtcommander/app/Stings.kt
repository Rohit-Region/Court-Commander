package com.courtcommander.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

/** The short broadcast sounds: a sting per verdict, the replay's swoosh and landing, the review stamp, a point tick. */
enum class Sting { IN, OUT, TOO_CLOSE, SWOOSH, LAND, STAMP, POINT }

/**
 * Plays [Sting]s. They are synthesised once at start-up rather than shipped as
 * recordings, so there is no audio asset to license and each sound can be tuned
 * here in code. Played on the media stream, the same volume as the spoken calls.
 */
object Stings {
    private val tracks = mutableMapOf<Sting, AudioTrack>()

    /** How long the speech waits after a verdict sting, so the two do not talk over each other. */
    const val SPEECH_DELAY_MS = 450L

    fun enabled(context: Context): Boolean =
        prefs(context).getBoolean("on", true) && Announcer.mode(context) != VoiceMode.OFF

    fun setEnabled(context: Context, on: Boolean) = prefs(context).edit().putBoolean("on", on).apply()

    /** The verdict sting for a call label as the pipeline writes it. */
    fun forCall(label: String): Sting? = when (label) {
        "IN" -> Sting.IN
        "OUT" -> Sting.OUT
        "TOO CLOSE" -> Sting.TOO_CLOSE
        else -> null
    }

    fun play(context: Context, sting: Sting?) {
        if (sting == null || !enabled(context)) return
        val track = synchronized(tracks) { tracks.getOrPut(sting) { build(StingSynth.render(sting)) } }
        runCatching {
            track.stop()
            track.reloadStaticData()
            track.play()
        }
    }

    fun release() = synchronized(tracks) {
        tracks.values.forEach { it.release() }
        tracks.clear()
    }

    private fun build(pcm: ShortArray): AudioTrack {
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
            )
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(StingSynth.RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(pcm.size * 2)
            .build()
        track.write(pcm, 0, pcm.size)
        return track
    }

    private fun prefs(context: Context) = context.getSharedPreferences("sounds", Context.MODE_PRIVATE)
}

/** The sounds themselves, as plain sample arithmetic so they can be checked off the phone. */
internal object StingSynth {
    const val RATE = 44_100
    private const val PEAK = 0.85

    fun render(sting: Sting): ShortArray = toPcm(
        when (sting) {
            // Bright and rising: good news.
            Sting.IN -> mix(bell(1046.5, 0.0, 0.35), bell(1568.0, 0.09, 0.45))
            // Low, buzzy and falling, so OUT is heard as OUT even before the voice.
            Sting.OUT -> mix(buzz(392.0, 0.0, 0.18), buzz(293.7, 0.15, 0.32))
            // Three level blips: neither up nor down.
            Sting.TOO_CLOSE -> mix(bell(740.0, 0.0, 0.12), bell(740.0, 0.13, 0.12), bell(740.0, 0.26, 0.2))
            Sting.SWOOSH -> swoosh(0.7)
            Sting.LAND -> thump(110.0, 0.22)
            Sting.STAMP -> mix(thump(70.0, 0.3), noiseBurst(0.06))
            Sting.POINT -> bell(1975.0, 0.0, 0.05)
        },
    )

    private fun samples(seconds: Double) = DoubleArray((seconds * RATE).toInt())

    /** A struck tone with a couple of overtones and an exponential decay, starting at [startS]. */
    private fun bell(hz: Double, startS: Double, lengthS: Double): DoubleArray {
        val out = samples(startS + lengthS)
        val first = (startS * RATE).toInt()
        for (i in 0 until out.size - first) {
            val t = i.toDouble() / RATE
            val env = attack(t) * exp(-t * 6 / lengthS)
            out[first + i] = env * (sin(2 * PI * hz * t) + 0.35 * sin(4 * PI * hz * t) + 0.12 * sin(6 * PI * hz * t))
        }
        return out
    }

    /** Two slightly detuned square-ish waves: the classic buzzer, softened at both ends. */
    private fun buzz(hz: Double, startS: Double, lengthS: Double): DoubleArray {
        val out = samples(startS + lengthS)
        val first = (startS * RATE).toInt()
        for (i in 0 until out.size - first) {
            val t = i.toDouble() / RATE
            val env = attack(t) * min(1.0, (lengthS - t) / 0.04).coerceAtLeast(0.0)
            var v = 0.0
            for (k in listOf(1, 3, 5, 7)) v += (sin(2 * PI * hz * k * t) + sin(2 * PI * hz * 1.006 * k * t)) / k
            out[first + i] = env * v
        }
        return out
    }

    /** Noise swept through a low-pass filter that opens and closes: air rushing past as the camera flies. */
    private fun swoosh(lengthS: Double): DoubleArray {
        val out = samples(lengthS)
        val rnd = java.util.Random(7)
        var y = 0.0
        for (i in out.indices) {
            val p = i.toDouble() / out.size
            val bell = sin(PI * p)
            val cutoff = 0.02 + 0.25 * bell * bell
            y += cutoff * (rnd.nextDouble() * 2 - 1 - y)
            out[i] = y * bell * 3
        }
        return out
    }

    /** A sine that drops in pitch as it fades: a soft landing. */
    private fun thump(hz: Double, lengthS: Double): DoubleArray {
        val out = samples(lengthS)
        var phase = 0.0
        for (i in out.indices) {
            val t = i.toDouble() / RATE
            phase += 2 * PI * hz * (1 - 0.5 * t / lengthS) / RATE
            out[i] = attack(t) * exp(-t * 5 / lengthS) * sin(phase)
        }
        return out
    }

    private fun noiseBurst(lengthS: Double): DoubleArray {
        val out = samples(lengthS)
        val rnd = java.util.Random(11)
        for (i in out.indices) out[i] = attack(i.toDouble() / RATE) * 0.6 * (rnd.nextDouble() * 2 - 1) * exp(-i * 6.0 / out.size)
        return out
    }

    /** A 3 ms fade in, so no sound starts with a click. */
    private fun attack(t: Double) = min(1.0, t / 0.003)

    private fun mix(vararg parts: DoubleArray): DoubleArray {
        val out = DoubleArray(parts.maxOf { it.size })
        parts.forEach { p -> p.forEachIndexed { i, v -> out[i] += v } }
        return out
    }

    /** Scaled so every sting peaks at the same level, whatever its overtones add up to. */
    private fun toPcm(x: DoubleArray): ShortArray {
        val peak = x.maxOf { kotlin.math.abs(it) }.coerceAtLeast(1e-9)
        return ShortArray(x.size) { (x[it] / peak * PEAK * Short.MAX_VALUE).toInt().toShort() }
    }
}
