package com.courtcommander.court

import org.junit.Assert.assertTrue
import org.junit.Test

/** Players without a tripod: the coach must still advise, within the stand's heights. */
class LowStandTest {
    private val chair = Limits(maxHeightM = 1.0, minHeightM = 0.4)
    private val floor = Limits(maxHeightM = 0.45, minHeightM = 0.1)

    private fun cam(z: Double, back: Double = 4.0) =
        CameraPose.lookAt(Vec3(3.05, -back, z), Vec3(3.05, 6.7, 0.0), 1920, 1080, 70.0)

    @Test
    fun chairHeightPlacementGetsAdviceThatStaysLow() {
        val advice = Coach.advise(cam(0.8), chair)
        assertTrue(advice.steps.isNotEmpty())
        advice.predicted?.let { assertTrue("suggested ${it.position.z} m", it.position.z <= 1.0 + 1e-6) }
    }

    @Test
    fun floorHeightJudgesNearLinesBetterThanFarOnes() {
        val now = Coach.assess(cam(0.3, back = 2.0))
        val near = now.cmPerPx.getValue("near baseline")
        val far = now.cmPerPx.getValue("far baseline")
        assertTrue("near $near cm/px, far $far cm/px", near < far)
        Coach.advise(cam(0.3, back = 2.0), floor).predicted?.let { assertTrue(it.position.z <= 0.45 + 1e-6) }
    }
}
