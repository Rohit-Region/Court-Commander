package com.courtcommander.app

import android.content.Context
import androidx.compose.ui.geometry.Offset
import com.courtcommander.capture.CameraProbe
import com.courtcommander.capture.CameraRoute
import com.courtcommander.capture.RecordMode
import com.courtcommander.court.Pixel
import com.courtcommander.court.SidePlacement
import com.courtcommander.court.SideCorners

/** What this phone does when two phones film one court. Off is one phone alone, as always. */
internal enum class TwoPhoneRole(val label: String) {
    OFF("Off"),
    MAIN("Main, behind the baseline"),
    SIDE("Side camera"),
}

/**
 * Two phones on one court: the main phone behind the baseline as ever, and a second at the side that
 * sees across the shots the main phone sees end-on. Off by default; nothing here changes a phone that
 * is not given a role. Settings are read when Play opens.
 */
internal object TwoPhone {
    private fun prefs(context: Context) = context.getSharedPreferences("two_phone", Context.MODE_PRIVATE)

    fun role(context: Context): TwoPhoneRole =
        prefs(context).getString("role", null)?.let { r -> TwoPhoneRole.entries.firstOrNull { it.name == r } } ?: TwoPhoneRole.OFF

    fun setRole(context: Context, role: TwoPhoneRole) = prefs(context).edit().putString("role", role.name).apply()

    fun placement(context: Context): SidePlacement =
        prefs(context).getString("placement", null)?.let { p -> SidePlacement.entries.firstOrNull { it.name == p } } ?: SidePlacement.SIDE_WIDE

    fun setPlacement(context: Context, placement: SidePlacement) = prefs(context).edit().putString("placement", placement.name).apply()

    /** True when the side phone stands to the main phone's right, looking from the main phone down the court. */
    fun onMainsRight(context: Context): Boolean = prefs(context).getBoolean("on_right", true)

    fun setOnMainsRight(context: Context, right: Boolean) = prefs(context).edit().putBoolean("on_right", right).apply()

    fun isSide(context: Context) = role(context) == TwoPhoneRole.SIDE

    /** The main phone's address typed in Settings, for a side phone not on its hotspot; null to find it. */
    fun mainAddress(context: Context): String? = prefs(context).getString("main_address", null)?.trim()?.takeIf { it.isNotEmpty() }

    fun setMainAddress(context: Context, address: String) = prefs(context).edit().putString("main_address", address.trim()).apply()

    /**
     * How a side phone records for [placement]: the widest back lens at 30 fps beside the net, where a
     * whole court must fit in a few metres; otherwise the main lens in slow motion at 120 fps. Null when
     * this phone has no such camera, and Play falls back to its usual choice.
     */
    fun sideChoice(context: Context, placement: SidePlacement): Choice? {
        val reports = CameraProbe.probe(context).filter { it.back }
        if (placement.wideLens) {
            val wide = reports.filter { it.focalLengthsMm.isNotEmpty() }.minByOrNull { it.focalLengthsMm.min() } ?: return null
            val route = wide.physicalOf?.let { CameraRoute(it, wide.cameraId) } ?: CameraRoute(wide.cameraId)
            val fps = placement.fps.coerceAtMost(wide.maxNormalFps)
            // Some phones will not film normal video from a lens inside a combined camera (the Razr's wide
            // lens refused, and its preview stayed black): the main camera is tried next, so the side camera
            // still films, narrower.
            val main = reports.firstOrNull { it.physicalOf == null && it.cameraId != wide.cameraId }?.let { CameraRoute(it.cameraId) }
            return Choice("Side camera: wide lens $fps fps", listOfNotNull(route, main), RecordMode.Ordinary(1920, 1080, fps))
        }
        return recordChoices(context).firstOrNull { (it.mode as? RecordMode.HighSpeed)?.fps == placement.fps }
            ?: recordChoices(context).firstOrNull { it.mode is RecordMode.HighSpeed }
    }

    /**
     * The four outer corners as placed on a side phone, in any order, put in the main phone's order so
     * both phones' courts are one court. [corners] are upright view fractions, right and down.
     */
    fun mainOrder(context: Context, corners: List<Offset>): List<Offset> {
        val px = corners.map { Pixel(it.x.toDouble(), it.y.toDouble()) }
        val ordered = SideCorners.toMainOrder(px, placement(context), onMainsRight(context))
        return ordered.map { p -> corners[px.indexOf(p)] }
    }
}
