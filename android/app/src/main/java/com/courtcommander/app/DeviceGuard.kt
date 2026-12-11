package com.courtcommander.app

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

enum class HeatLevel(val text: String) {
    NONE("cool"), LIGHT("light"), MODERATE("warm"), SEVERE("hot"), CRITICAL("critical"),
    EMERGENCY("emergency"), SHUTDOWN("shutting down"), UNKNOWN("unknown");

    val stop get() = this == SEVERE || this == CRITICAL || this == EMERGENCY || this == SHUTDOWN

    companion object {
        fun of(status: Int) = when (status) {
            PowerManager.THERMAL_STATUS_NONE -> NONE
            PowerManager.THERMAL_STATUS_LIGHT -> LIGHT
            PowerManager.THERMAL_STATUS_MODERATE -> MODERATE
            PowerManager.THERMAL_STATUS_SEVERE -> SEVERE
            PowerManager.THERMAL_STATUS_CRITICAL -> CRITICAL
            PowerManager.THERMAL_STATUS_EMERGENCY -> EMERGENCY
            PowerManager.THERMAL_STATUS_SHUTDOWN -> SHUTDOWN
            else -> UNKNOWN
        }
    }
}

data class GuardStatus(
    val batteryPercent: Int? = null,
    val charging: Boolean = false,
    val batteryTempC: Double? = null,
    val heat: HeatLevel = HeatLevel.UNKNOWN,
    /** Android's forecast of thermal headroom in about 10 s: 1.0 means it will start throttling. Null before Android 11. */
    val headroom: Float? = null,
    /** How many readings in a row the hot condition has held; one blip is not a hot phone. */
    val hotReadings: Int = 0,
    val warmReadings: Int = 0,
) {
    /**
     * Android's thermal status alone is not enough: some phones report SEVERE for a moment while
     * the camera starts or the phone charges, with the battery at 31 °C. So "too hot" needs the
     * status, a second sign (battery at 41 °C or more, or headroom near throttling), and two
     * readings in a row.
     */
    val hotNow: Boolean
        get() = heat.stop && ((batteryTempC ?: 0.0) >= HOT_BATTERY_C || (headroom ?: 0f) >= 0.95f)

    val warmNow: Boolean
        get() = (heat.stop || heat == HeatLevel.MODERATE) &&
            ((batteryTempC ?: 0.0) >= WARM_BATTERY_C || (headroom ?: 0f) >= 0.8f)

    /** True when the advice means recording should stop, not just a heads-up. */
    val severe get() = hotReadings >= CONFIRM

    /** What to do about the phone right now, or null when all is fine. Heat wins over battery: it is what corrupts frame timing. */
    val advice: String?
        get() = when {
            severe -> "Phone is too hot: recording will slow down; stop and let it cool"
            warmReadings >= CONFIRM -> "Phone is warm: keep it out of the sun, take the case off"
            batteryPercent != null && batteryPercent < 20 && !charging -> "Battery $batteryPercent%: plug in a power bank"
            else -> null
        }

    val summary: String
        get() = listOfNotNull(
            batteryPercent?.let { "Battery $it%" + if (charging) " (charging)" else "" },
            batteryTempC?.let { "${it.roundToInt()} °C" },
            heat.takeIf { it != HeatLevel.UNKNOWN }?.let { "heat ${it.text}" },
        ).joinToString(" · ")

    companion object {
        const val HOT_BATTERY_C = 41.0
        const val WARM_BATTERY_C = 38.0
        const val CONFIRM = 2
    }
}

/**
 * Watches battery and heat while recording. 240 fps capture heats a phone
 * within minutes, and when Android throttles it the camera silently drops
 * frames, which corrupts the frame timing the calls depend on. Better to warn
 * before that happens than to find out from a bad call.
 */
object DeviceGuard {
    var status by mutableStateOf(GuardStatus())
        private set

    private const val REFRESH_MS = 10_000L
    private val main = Handler(Looper.getMainLooper())
    private var appContext: Context? = null
    private var power: PowerManager? = null

    // A status change triggers a fresh reading, which applies the same confirmation rules.
    private val thermalListener = PowerManager.OnThermalStatusChangedListener { refresh() }

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            main.postDelayed(this, REFRESH_MS)
        }
    }

    fun start(context: Context) {
        if (appContext != null) return
        val ctx = context.applicationContext
        appContext = ctx
        power = ctx.getSystemService(PowerManager::class.java)?.also {
            it.addThermalStatusListener(ctx.mainExecutor, thermalListener)
        }
        tick.run()
    }

    fun stop() {
        main.removeCallbacks(tick)
        power?.removeThermalStatusListener(thermalListener)
        power = null
        appContext = null
    }

    private fun refresh() {
        val ctx = appContext ?: return
        // A null receiver just reads the sticky broadcast; nothing to unregister.
        val battery: Intent? = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val state = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val tenths = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        val headroom = if (android.os.Build.VERSION.SDK_INT >= 30) {
            power?.getThermalHeadroom(10)?.takeIf { !it.isNaN() }
        } else null
        val now = GuardStatus(
            batteryPercent = if (level >= 0 && scale > 0) level * 100 / scale else null,
            charging = state == BatteryManager.BATTERY_STATUS_CHARGING || state == BatteryManager.BATTERY_STATUS_FULL,
            batteryTempC = if (tenths != Int.MIN_VALUE) tenths / 10.0 else null,
            heat = power?.let { HeatLevel.of(it.currentThermalStatus) } ?: HeatLevel.UNKNOWN,
            headroom = headroom,
        )
        val previous = status
        // Heat and charging as they change, not every reading: enough to see what led up to a shutdown.
        if (now.heat != previous.heat || now.charging != previous.charging || now.hotNow != previous.hotNow) {
            SessionLog.event("heat", "level" to now.heat, "battery_c" to now.batteryTempC, "headroom" to now.headroom, "charging" to now.charging, "percent" to now.batteryPercent)
        }
        status = now.copy(
            hotReadings = if (now.hotNow) previous.hotReadings + 1 else 0,
            warmReadings = if (now.warmNow) previous.warmReadings + 1 else 0,
        )
    }
}

/**
 * A slim strip with the advice, only when there is any. A tinted strip rather
 * than a solid one: it has to be noticed between rallies, not alarm anyone.
 */
@Composable
fun DeviceGuardBanner(modifier: Modifier = Modifier, hidden: Boolean = false) {
    if (hidden) return
    val s = DeviceGuard.status
    val advice = s.advice ?: return
    val tone = if (s.severe) Palette.Out else Palette.TooClose
    Row(
        modifier
            .fillMaxWidth()
            .background(tone.copy(alpha = 0.14f))
            .padding(horizontal = 14.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(8.dp).background(tone, CircleShape))
        Text(advice, color = Palette.Chalk, fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodySmall, maxLines = 2)
    }
}

/** Battery and heat in two short lines, sized to sit at the end of the tab bar. */
@Composable
fun DeviceStatus(modifier: Modifier = Modifier) {
    val s = DeviceGuard.status
    if (s.summary.isEmpty()) return
    val battery = s.batteryPercent?.let { (if (s.charging) "Charging " else "Battery ") + "$it%" }
    val heat = listOfNotNull(
        s.batteryTempC?.let { "${it.roundToInt()} °C" },
        s.heat.takeIf { it != HeatLevel.UNKNOWN }?.text,
    ).joinToString(" · ")
    val tone = when {
        s.severe -> Palette.Out
        s.advice != null -> Palette.TooClose
        else -> Palette.Muted
    }
    Column(modifier, horizontalAlignment = Alignment.End) {
        battery?.let { Text(it, style = MaterialTheme.typography.labelSmall.merge(CourtType.number), color = tone, maxLines = 1) }
        if (heat.isNotEmpty()) Text(heat, style = MaterialTheme.typography.labelSmall.merge(CourtType.number), color = tone, maxLines = 1)
    }
}
