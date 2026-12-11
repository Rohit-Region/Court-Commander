package com.courtcommander.capture

import org.junit.Assert.assertEquals
import org.junit.Test

class CameraRouteTest {
    private val hs240 = HighSpeedMode(1920, 1080, 240)

    private fun cam(id: String, physicalOf: String? = null, hs: List<HighSpeedMode> = listOf(hs240), focal: Float = 4.7f, back: Boolean = true) =
        CameraReport(
            cameraId = id, physicalOf = physicalOf, back = back, hardwareLevel = "FULL", highSpeedModes = hs,
            manualSensor = true, maxNormalFps = 30, maxManualFps1080 = 30, exposureRangeNs = null, isoRange = null,
            focalLengthsMm = listOf(focal), sensorWidthMm = 6.5f, pixelArrayWidth = 4000,
            canDisableAntibanding = true, canDisableVideoStabilization = true, canDisableOis = true, realtimeTimestamps = true,
        )

    @Test
    fun singleCameraPhoneHasOneRoute() {
        assertEquals(listOf(CameraRoute("0")), slowMotionRoutes(listOf(cam("0"), cam("1", back = false)), hs240))
    }

    @Test
    fun logicalCameraFallsBackToMainSensorBeforeUltraWide() {
        val reports = listOf(
            cam("0", focal = 4.68f),
            cam("3", physicalOf = "0", focal = 2.0f),
            cam("2", physicalOf = "0", focal = 4.68f),
        )
        assertEquals(
            listOf(
                CameraRoute("0"),
                CameraRoute("2"), CameraRoute("3"),
                CameraRoute("0", "2"), CameraRoute("0", "3"),
            ),
            slowMotionRoutes(reports, hs240),
        )
    }

    @Test
    fun rememberedRouteGoesFirst() {
        val reports = listOf(cam("0"), cam("2", physicalOf = "0"))
        assertEquals(CameraRoute("2"), slowMotionRoutes(reports, hs240, remembered = CameraRoute("2")).first())
    }

    @Test
    fun cameraWithoutTheModeIsSkipped() {
        val reports = listOf(cam("0", hs = emptyList()), cam("2", physicalOf = "0"))
        assertEquals(listOf(CameraRoute("2"), CameraRoute("0", "2")), slowMotionRoutes(reports, hs240))
    }

    @Test
    fun routeKeyRoundTrips() {
        listOf(CameraRoute("0"), CameraRoute("0", "2")).forEach { assertEquals(it, CameraRoute.fromKey(it.key())) }
    }
}
