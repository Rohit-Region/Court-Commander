package com.courtcommander.capture

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraCharacteristics.LENS_FACING_BACK
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.util.Size

/** One high-speed (slow-motion) mode: a frame size and the frame rates it allows. */
data class HighSpeedMode(
    val width: Int,
    val height: Int,
    val maxFps: Int,
    /** Every fixed rate this size records at, 120 and 240 on most phones. */
    val rates: List<Int> = listOf(maxFps),
) {
    override fun toString() = "${width}x$height @ $maxFps fps"
}

/**
 * What one camera can do, as far as line calls and speed care.
 *
 * Constrained high-speed sessions (slow motion) do not accept a manual
 * shutter on Android, so the fastest rate with a fixed 1/1000 s shutter is
 * reported separately: it comes from a normal session.
 */
data class CameraReport(
    val cameraId: String,
    /**
     * Set when this is one physical sensor inside a logical camera. Some drivers
     * (Motorola's Qualcomm HAL) refuse slow motion on the logical camera but allow
     * it on the sensor, so physical sensors are probed too.
     */
    val physicalOf: String?,
    val back: Boolean,
    val hardwareLevel: String,
    val highSpeedModes: List<HighSpeedMode>,
    val manualSensor: Boolean,
    val maxNormalFps: Int,
    /** Fastest 1080p rate with auto exposure off; can beat [maxNormalFps], which only bounds auto exposure. */
    val maxManualFps1080: Int,
    val exposureRangeNs: LongRange?,
    val isoRange: IntRange?,
    val focalLengthsMm: List<Float>,
    val sensorWidthMm: Float,
    val pixelArrayWidth: Int,
    val canDisableAntibanding: Boolean,
    val canDisableVideoStabilization: Boolean,
    val canDisableOis: Boolean,
    val realtimeTimestamps: Boolean,
) {
    val bestHighSpeed: HighSpeedMode? get() = highSpeedModes.maxWithOrNull(compareBy({ it.maxFps }, { it.width }))

    /** Fixed 1/1000 s shutter is possible in a normal session. */
    val canFixShutter: Boolean
        get() = manualSensor && exposureRangeNs != null && 1_000_000L in exposureRangeNs

    /** Focal length in pixels at the given frame width, assuming the frame spans the sensor width. */
    fun focalPx(frameWidth: Int): Float? {
        val f = focalLengthsMm.firstOrNull() ?: return null
        if (sensorWidthMm <= 0f) return null
        return f / sensorWidthMm * frameWidth
    }

    fun summary(): List<String> = buildList {
        val part = physicalOf?.let { ", sensor inside camera $it" } ?: ""
        add("Camera $cameraId (${if (back) "back" else "front"}$part), hardware level $hardwareLevel")
        add(
            if (highSpeedModes.isEmpty()) "No slow-motion modes available to apps"
            else "Slow motion: " + highSpeedModes.sortedByDescending { it.maxFps }.joinToString()
        )
        add("Normal video up to $maxNormalFps fps")
        add(
            if (canFixShutter) "Shutter can be fixed at 1/1000 s (normal video only, up to $maxManualFps1080 fps at 1080p)"
            else "Shutter cannot be fixed at 1/1000 s"
        )
        isoRange?.let { add("ISO ${it.first}-${it.last}") }
        if (focalLengthsMm.isNotEmpty()) add("Focal length ${focalLengthsMm.joinToString()} mm, sensor ${"%.2f".format(sensorWidthMm)} mm wide")
        add("Flicker setting can be turned off: ${yesNo(canDisableAntibanding)}")
        add("Stabilisation can be turned off: video ${yesNo(canDisableVideoStabilization)}, OIS ${yesNo(canDisableOis)}")
        add("Frame timestamps share the system clock: ${yesNo(realtimeTimestamps)}")
    }

    private fun yesNo(b: Boolean) = if (b) "yes" else "no"
}

object CameraProbe {
    fun probe(context: Context): List<CameraReport> {
        val manager = context.getSystemService(CameraManager::class.java)
        val ids = manager.cameraIdList.toList()
        val physical = ids.flatMap { id -> manager.getCameraCharacteristics(id).physicalCameraIds.map { it to id } }
            .filter { it.first !in ids }
            .distinctBy { it.first }
        val logical = ids.map { id -> report(id, null, manager.getCameraCharacteristics(id)) }
        val sensors = physical.mapNotNull { (id, parent) ->
            runCatching { report(id, parent, manager.getCameraCharacteristics(id)) }.getOrNull()
        }
        return (logical + sensors)
            .sortedWith(compareByDescending<CameraReport> { it.back }.thenByDescending { it.bestHighSpeed?.maxFps ?: 0 })
    }

    private fun report(id: String, physicalOf: String?, c: CameraCharacteristics): CameraReport {
        val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.toSet().orEmpty()
        val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val highSpeed = if (CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO in caps && map != null) {
            map.highSpeedVideoSizes.map { size: Size ->
                val ranges = map.getHighSpeedVideoFpsRangesFor(size)
                HighSpeedMode(size.width, size.height, ranges.maxOf { it.upper }, ranges.filter { it.lower == it.upper }.map { it.upper }.distinct().sorted())
            }
        } else emptyList()
        val fpsRanges = c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty()
        val antibanding = c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES)?.toSet().orEmpty()
        val videoStab = c.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)?.toSet().orEmpty()
        val ois = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)?.toSet().orEmpty()
        val exposure = c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        val iso = c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        return CameraReport(
            cameraId = id,
            physicalOf = physicalOf,
            back = c.get(CameraCharacteristics.LENS_FACING) == LENS_FACING_BACK,
            hardwareLevel = hardwareLevelName(c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)),
            highSpeedModes = highSpeed,
            manualSensor = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in caps,
            maxNormalFps = fpsRanges.maxOfOrNull { it.upper } ?: 30,
            maxManualFps1080 = manualFps(c, 1920, 1080),
            exposureRangeNs = exposure?.let { it.lower..it.upper },
            isoRange = iso?.let { it.lower..it.upper },
            focalLengthsMm = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.toList().orEmpty(),
            sensorWidthMm = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.width ?: 0f,
            pixelArrayWidth = c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)?.width ?: 0,
            canDisableAntibanding = CameraMetadata.CONTROL_AE_ANTIBANDING_MODE_OFF in antibanding,
            canDisableVideoStabilization = CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF in videoStab || videoStab.isEmpty(),
            canDisableOis = CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF in ois || ois.isEmpty(),
            realtimeTimestamps = c.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE) ==
                CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME,
        )
    }

    /**
     * Fastest rate the sensor can deliver frames of this size to a video encoder.
     * With auto exposure off the frame duration is set directly, so the auto
     * exposure fps ranges (often capped at 30) do not apply.
     */
    fun manualFps(c: CameraCharacteristics, width: Int, height: Int): Int {
        val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return 30
        val size = Size(width, height)
        if (map.getOutputSizes(android.media.MediaRecorder::class.java)?.contains(size) != true) return 30
        val minDuration = map.getOutputMinFrameDuration(android.media.MediaRecorder::class.java, size)
        return if (minDuration > 0) (1_000_000_000L / minDuration).toInt() else 30
    }

    private fun hardwareLevelName(level: Int?) = when (level) {
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
        else -> "UNKNOWN"
    }
}
