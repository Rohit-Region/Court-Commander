package com.courtcommander.capture

/**
 * Where frames come from: a camera to open, and optionally one of its
 * physical sensors to route the streams to.
 *
 * Phones disagree about which of these slow motion works on. Some drivers
 * refuse it on a logical (multi-sensor) camera but accept it on the main
 * sensor, opened directly or routed through the logical camera, so the
 * recorder tries routes in order until one delivers frames.
 */
data class CameraRoute(val cameraId: String, val physicalId: String? = null) {
    override fun toString() = physicalId?.let { "camera $cameraId via sensor $it" } ?: "camera $cameraId"

    /** Stable text form, for remembering the route that worked on this phone. */
    fun key() = "$cameraId|${physicalId.orEmpty()}"

    companion object {
        fun fromKey(key: String): CameraRoute? {
            val parts = key.split("|")
            if (parts.size != 2 || parts[0].isEmpty()) return null
            return CameraRoute(parts[0], parts[1].ifEmpty { null })
        }
    }
}

/**
 * Every route to a back camera that lists [mode] as a slow-motion mode, best
 * guess first: each logical camera, then its sensors closest in focal length
 * (the main lens rather than the ultra-wide), opened directly and then routed
 * through the logical camera. [remembered] goes first when it is still valid.
 */
fun slowMotionRoutes(reports: List<CameraReport>, mode: HighSpeedMode, remembered: CameraRoute? = null): List<CameraRoute> {
    val back = reports.filter { it.back }
    val offers = back.filter { r -> r.highSpeedModes.any { it.width == mode.width && it.height == mode.height && it.maxFps >= mode.maxFps } }
    val routes = mutableListOf<CameraRoute>()
    back.filter { it.physicalOf == null }.forEach { logical ->
        if (logical in offers) routes += CameraRoute(logical.cameraId)
        val focal = logical.focalLengthsMm.firstOrNull() ?: 0f
        val sensors = offers.filter { it.physicalOf == logical.cameraId }
            .sortedBy { kotlin.math.abs((it.focalLengthsMm.firstOrNull() ?: 0f) - focal) }
        sensors.forEach { routes += CameraRoute(it.cameraId) }
        sensors.forEach { routes += CameraRoute(logical.cameraId, it.cameraId) }
    }
    if (remembered != null && remembered in routes) {
        routes.remove(remembered)
        routes.add(0, remembered)
    }
    return routes
}
