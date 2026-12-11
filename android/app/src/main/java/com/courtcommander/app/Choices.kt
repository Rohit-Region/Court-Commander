package com.courtcommander.app

import android.content.Context
import com.courtcommander.capture.CameraProbe
import com.courtcommander.capture.CameraRoute
import com.courtcommander.capture.HighSpeedMode
import com.courtcommander.capture.RecordMode
import com.courtcommander.capture.ShotRecorder
import com.courtcommander.capture.slowMotionRoutes

/** One way to record, with the camera routes to try for it on this phone. */
internal data class Choice(val label: String, val routes: List<CameraRoute>, val mode: RecordMode)

private fun prefs(context: Context) = context.getSharedPreferences("camera", Context.MODE_PRIVATE)

private fun routeKey(mode: RecordMode) = "route-${mode.width}x${mode.height}@${mode.fps}-${mode::class.simpleName}"

/** The route that worked last time goes first, so a phone with a quirky driver opens fast after the first run. */
internal fun rememberRoute(context: Context, mode: RecordMode, route: CameraRoute) {
    prefs(context).edit().putString(routeKey(mode), route.key()).apply()
}

/** Every recording choice this phone offers, fastest slow motion first. */
internal fun recordChoices(context: Context): List<Choice> = buildList {
    val reports = CameraProbe.probe(context)
    val back = reports.filter { it.back }
    back.flatMap { it.highSpeedModes }
        .sortedWith(compareByDescending<HighSpeedMode> { it.maxFps }.thenByDescending { it.width })
        .distinctBy { it.maxFps }
        // A long session films at 120 where the phone can: half the frames to store and check.
        .map { hs -> if (LongSession.on(context) && hs.maxFps > LongSession.FPS && LongSession.FPS in hs.rates) hs.copy(maxFps = LongSession.FPS) else hs }
        .distinctBy { it.maxFps }
        .forEach { hs ->
            val mode = RecordMode.HighSpeed(hs.width, hs.height, hs.maxFps)
            val remembered = prefs(context).getString(routeKey(mode), null)?.let(CameraRoute::fromKey)
            add(Choice("Slow motion ${hs.maxFps} fps, ${hs.height}p", slowMotionRoutes(reports, hs, remembered), mode))
        }
    back.firstOrNull { it.physicalOf == null && it.canFixShutter }?.let { cam ->
        val fps = ShotRecorder.maxFixedShutterFps(context, cam.cameraId, 1920, 1080)
        listOf(800, 1600, 3200).forEach { iso ->
            add(Choice("1/1000 s, $fps fps, ISO $iso", listOf(CameraRoute(cam.cameraId)), RecordMode.FixedShutter(1920, 1080, fps, iso = iso)))
        }
    }
    // Every phone ends the list with ordinary video, so the app always has something to record with.
    back.firstOrNull { it.physicalOf == null }?.let { cam ->
        val fps = cam.maxNormalFps.coerceIn(15, 60)
        add(Choice("Ordinary video $fps fps", listOf(CameraRoute(cam.cameraId)), RecordMode.Ordinary(1920, 1080, fps)))
    }
}

/**
 * Focal length in pixels of the sensor behind [route], at the recording width.
 * Assumes the video spans the sensor's full width; slow-motion modes that crop
 * the sensor make this too small, which the net-post check on court will show.
 */
internal fun focalPx(context: Context, route: CameraRoute, width: Int): Float? {
    val id = route.physicalId ?: route.cameraId
    return CameraProbe.probe(context).firstOrNull { it.cameraId == id }?.focalPx(width)
}

/**
 * Long session: for an evening of play rather than a match. The camera films at 120 fps instead of
 * 240, and only the pieces in which live tracking saw a rally end get the full check: the landing
 * and its call are there, and the long middle of a rally, the phone's biggest heat, is left to the
 * live tracker. Speeds and calls are a little less exact, and the phone lasts far longer.
 */
internal object LongSession {
    const val FPS = 120
    private fun prefs(context: Context) = context.getSharedPreferences("camera", Context.MODE_PRIVATE)
    fun on(context: Context) = prefs(context).getBoolean("long_session", false)
    fun set(context: Context, on: Boolean) = prefs(context).edit().putBoolean("long_session", on).apply()
}
