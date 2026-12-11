package com.courtcommander.app

import android.content.Context
import com.courtcommander.court.SpeedConfidence
import com.courtcommander.court.formatSpeed

enum class SpeedUnit(val label: String) { KMH("km/h"), MPH("mph") }

/** Display units the player picked. Calls and files keep km/h; only the text shown changes. */
object Units {
    private const val KM_PER_MILE = 1.609344

    fun speedUnit(context: Context): SpeedUnit =
        runCatching { SpeedUnit.valueOf(prefs(context).getString("speed", null) ?: "") }.getOrDefault(SpeedUnit.KMH)

    fun setSpeedUnit(context: Context, unit: SpeedUnit) = prefs(context).edit().putString("speed", unit.name).apply()

    /** "212 km/h", "~132 mph", "≥212 km/h": the speed in the chosen unit with its confidence mark. */
    fun speedText(kmh: Double, context: Context, confidence: SpeedConfidence = SpeedConfidence.EXACT): String =
        when (speedUnit(context)) {
            SpeedUnit.KMH -> formatSpeed(kmh, confidence)
            SpeedUnit.MPH -> formatSpeed(kmh / KM_PER_MILE, confidence, SpeedUnit.MPH.label)
        }

    private fun prefs(context: Context) = context.getSharedPreferences("units", Context.MODE_PRIVATE)
}
