package com.courtcommander.app

import androidx.compose.ui.geometry.Offset
import com.courtcommander.court.CameraPose
import com.courtcommander.court.Court
import com.courtcommander.court.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CourtLensTest {
    private val turn = ViewTurn(0, 1920, 1080)

    /** The court's corners as a 60 degree lens behind the baseline sees them, as screen fractions. */
    private val real = CameraPose.lookAt(Vec3(3.05, -4.0, 3.0), Vec3(3.05, 6.7, 0.0), 1920, 1080, 60.0)
    private val circles = Court.outline.map { (x, y) -> real.project(Vec3(x, y, 0.0)).let { Offset((it.u / 1920).toFloat(), (it.v / 1080).toFloat()) } }

    @Test
    fun aCourtPlacedRightFitsWhenThePhoneOverstatesHowWideItsLensIs() {
        // As in slow motion, where the video crops the sensor but the phone's figure assumes it does not.
        val lines = courtLinesFor(circles, circles, false, turn, lensPx = 0.7 * real.focalPx)
        assertNotNull(lines)
        assertTrue(lines!!.fits)
        assertEquals(real.focalPx, lines.cam.focalPx, 0.02 * real.focalPx)
    }

    @Test
    fun thePhonesOwnLensIsKeptWhenTheCourtFitsIt() {
        val lines = courtLinesFor(circles, circles, false, turn, lensPx = real.focalPx)!!
        assertTrue(lines.fits)
        assertEquals(real.focalPx, lines.cam.focalPx, 1e-9)
    }
}
