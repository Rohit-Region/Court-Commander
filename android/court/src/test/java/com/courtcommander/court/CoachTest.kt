package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Expected numbers and advice come from courtcmd/coach.py on the same
 * cameras (the first two are the cases in tests/test_core.py), so the Kotlin
 * port and the Python reference agree.
 */
class CoachTest {
    private val hd = 1920 to 1080

    private fun px(vararg uv: Double) = uv.toList().chunked(2).map { Pixel(it[0], it[1]) }

    private fun assertNear(expected: Vec3, actual: Vec3, tol: Double) {
        assertEquals("x", expected.x, actual.x, tol)
        assertEquals("y", expected.y, actual.y, tol)
        assertEquals("z", expected.z, actual.z, tol)
    }

    private fun assertCm(expected: List<Double>, actual: Map<String, Double>, tol: Double = 1e-3) {
        Coach.LINES.forEachIndexed { i, line -> assertEquals(line.name, expected[i], actual.getValue(line.name), tol) }
    }

    private fun lookAt(x: Double, y: Double, z: Double, hfov: Double = 70.0) =
        CameraPose.lookAt(Vec3(x, y, z), Vec3(3.05, 6.0, 0.0), hd.first, hd.second, hfov)

    @Test
    fun fromCornersRecoversTheCameraThatSawThem() {
        val truth = lookAt(4.0, -5.5, 1.6)
        val corners = Court.outline.map { (x, y) -> truth.project(Vec3(x, y, 0.0)) }
        val cam = CameraPose.fromCorners(corners, hd.first, hd.second, focalPx = truth.focalPx)
        assertNear(truth.position, cam.position, 1e-9)
        assertNear(truth.forward, cam.forward, 1e-9)
        val (x, y) = cam.imageToFloor(corners[2].u, corners[2].v)
        assertEquals(Court.DOUBLES_WIDTH, x, 1e-9)
        assertEquals(Court.LENGTH, y, 1e-9)
    }

    @Test
    fun movesATooCloseTripodBack() {
        val advice = Coach.advise(lookAt(3.05, -3.0, 1.8), Limits(maxHeightM = 1.8))
        assertTrue("near-left corner" in advice.now.missing)
        assertEquals(listOf("near-left corner", "near-right corner"), advice.now.missing)
        assertEquals(-11.31, advice.now.pitchDeg, 1e-3)
        assertCm(listOf(0.4393, 10.8735, 2.3135, 2.3135), advice.now.cmPerPx)
        assertEquals(
            listOf(
                "Move the tripod back (away from the court) 2 m.",
                "Tilt down about 8°, so the court sits centred in the frame.",
            ),
            advice.steps,
        )
        val predicted = advice.predicted!!
        assertTrue(predicted.framed)
        assertNear(Vec3(3.05, -5.0, 1.8), predicted.position, 1e-6)
        assertEquals(-19.799, predicted.pitchDeg, 1e-3)
        assertCm(listOf(1.142, 12.9271, 2.4481, 2.4481), predicted.cmPerPx)
    }

    @Test
    fun recentresATripodOffToOneSide() {
        val advice = Coach.advise(lookAt(6.0, -4.0, 2.0), Limits(maxHeightM = 2.0))
        assertEquals(listOf("near-left corner"), advice.now.missing)
        assertCm(listOf(0.9152, 11.6604, 4.2091, 1.171), advice.now.cmPerPx)
        assertEquals(
            listOf(
                "Move the tripod left 3.25 m.",
                "Tilt down about 8°, so the court sits centred in the frame.",
            ),
            advice.steps,
        )
        val lines = advice.predicted!!.cmPerPx
        assertEquals(lines.getValue("left sideline"), lines.getValue("right sideline"), 0.2 * lines.getValue("right sideline"))
        assertNear(Vec3(3.0, -5.0, 2.0), advice.predicted!!.position, 1e-6)
        assertCm(listOf(1.0568, 11.8735, 2.2792, 2.3421), lines)
    }

    @Test
    fun focalFromNetPostsOnABalcony() {
        val cam = CameraPose.fromCorners(
            px(274.086403, 980.328261, 1645.913597, 980.328261, 1184.594079, 332.904886, 735.405921, 332.904886),
            hd.first, hd.second,
            postTops = px(605.796597, 322.176476, 1314.203403, 322.176476),
        )
        // Both searches stop within their 0.5 px tolerance; the true focal length is 1371.022.
        assertEquals(1370.977212169641, cam.focalPx, 0.5)
        val advice = Coach.advise(cam)
        assertNear(Vec3(3.05, -4.9998, 3.9999), advice.now.position, 1e-3)
        assertCm(listOf(0.677, 6.301, 1.6657, 1.6657), advice.now.cmPerPx)
        assertEquals(
            listOf(
                "Move the tripod forward (towards the court) 1 m.",
                "Tilt down about 9°, so the court sits centred in the frame.",
            ),
            advice.steps,
        )
        assertNear(Vec3(3.05, -3.9998, 3.9999), advice.predicted!!.position, 1e-3)
    }

    @Test
    fun asksToLevelARolledPhone() {
        val cam = CameraPose.fromCorners(
            px(317.458643, 750.2943, 1759.085784, 810.742547, 1148.867985, 457.503161, 678.28984, 428.82986),
            hd.first, hd.second, focalPx = 1506.8981540327907,
        )
        val advice = Coach.advise(cam)
        assertNear(Vec3(2.0, -6.0, 2.0), advice.now.position, 1e-4)
        assertEquals(3.946, advice.now.rollDeg, 1e-3)
        assertEquals(-9.427, advice.now.pitchDeg, 1e-3)
        assertCm(listOf(1.3604, 12.6715, 1.7697, 2.9568), advice.now.cmPerPx)
        assertEquals(
            listOf(
                "Level the phone: it leans 4° to the left.",
                "Move the tripod forward (towards the court) 0.5 m.",
                "Move the tripod right 1 m.",
                "Tilt down about 8°, so the court sits centred in the frame.",
            ),
            advice.steps,
        )
        assertNear(Vec3(3.0, -5.5, 2.0), advice.predicted!!.position, 1e-4)
    }

    @Test
    fun saysWhenNoPositionWithinReachWorks() {
        val advice = Coach.advise(lookAt(3.05, -2.0, 1.5, hfov = 30.0), Limits(maxMoveM = 1.0))
        assertEquals(
            listOf("near-left corner", "near-right corner", "left net-post top", "right net-post top"),
            advice.now.missing,
        )
        assertEquals(
            listOf(
                "No position within reach frames the whole court with this lens. " +
                    "Move further back or higher than the limits allow, or use a wider lens.",
            ),
            advice.steps,
        )
        assertNull(advice.predicted)
    }

    @Test
    fun leavesAGoodPlacementAlone() {
        val cam = CameraPose.fromCorners(
            px(173.113772, 540.0, 1746.886228, 540.0, 1193.322838, 192.781891, 726.677162, 192.781891),
            hd.first, hd.second, focalPx = 1371.0220864724301,
        )
        val advice = Coach.advise(cam, Limits(maxHeightM = 1.8))
        assertEquals(listOf("Placement is good. Lock the tripod."), advice.steps)
        assertEquals(advice.now, advice.predicted)
    }

    @Test
    fun handTapsWithAFewPixelsOfError() {
        // Whole-pixel taps a few pixels off the true corners of a camera at (4.0, -5.5, 1.6).
        val cam = CameraPose.fromCorners(
            px(151.0, 720.0, 1594.0, 756.0, 1228.0, 470.0, 784.0, 464.0),
            hd.first, hd.second, focalPx = 1371.0220864724301,
        )
        val advice = Coach.advise(cam)
        // Same IPPE pose as OpenCV, to well under a centimetre.
        assertNear(Vec3(3.9585, -5.5083, 1.6072), advice.now.position, 1e-3)
        assertEquals(0.334, advice.now.rollDeg, 1e-3)
        assertEquals(-7.912, advice.now.pitchDeg, 1e-3)
        assertCm(listOf(1.5571, 16.0015, 3.5622, 2.1993), advice.now.cmPerPx)
        assertEquals(
            listOf(
                "Move the tripod forward (towards the court) 0.5 m.",
                "Move the tripod left 0.5 m.",
                "Raise the phone 0.25 m.",
                "Tilt down about 7°, so the court sits centred in the frame.",
            ),
            advice.steps,
        )
        assertNear(Vec3(3.4585, -5.0083, 1.8572), advice.predicted!!.position, 1e-3)
    }

    /** Same lens as a 70° landscape phone, held either way; cases match tests/test_core.py. */
    private fun hdLens(width: Int, height: Int, x: Double, y: Double, z: Double): CameraPose {
        val f = 1920 / 2 / kotlin.math.tan(Math.toRadians(70.0) / 2)
        val hfov = 2 * Math.toDegrees(kotlin.math.atan(width / 2 / f))
        return CameraPose.lookAt(Vec3(x, y, z), Vec3(3.05, 6.0, 0.0), width, height, hfov)
    }

    @Test
    fun turnsAPortraitPhoneThatCannotFitTheCourt() {
        val advice = Coach.orientation(hdLens(1080, 1920, 3.05, -5.0, 1.6))
        assertEquals("portrait" to "landscape", advice.now to advice.suggest)
        assertEquals("Turn the phone to landscape: from this spot only landscape fits the whole court.", advice.text)
    }

    @Test
    fun keepsLandscapeWherePortraitDoesNotFit() {
        val advice = Coach.orientation(hdLens(1920, 1080, 3.05, -5.0, 1.6))
        assertEquals("landscape" to null, advice.now to advice.suggest)
        assertEquals("Keep it landscape: portrait would not fit the court from here.", advice.text)
    }

    @Test
    fun farBackAndHighEitherWayWorks() {
        val advice = Coach.orientation(hdLens(1920, 1080, 3.05, -11.0, 4.0))
        assertEquals("landscape" to null, advice.now to advice.suggest)
        assertEquals("Landscape is right here; portrait calls the lines just as well.", advice.text)
    }
}
