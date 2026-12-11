package com.courtcommander.court

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PictureEdgeTest {
    private fun track(start: Int, u: List<Double>, v: List<Double>) =
        ShuttleTrack(IntArray(u.size) { start + it }, u.toDoubleArray(), v.toDoubleArray(), 120.0)

    // Up and out at frame 95, back in at frame 200 near where it left, falling (07:18, 24 Nov, 120 fps).
    private val rise = track(83, List(13) { 948.0 - 5.5 * it }, List(13) { 248.0 - 20.3 * it })
    private val fall = track(200, List(19) { 900.0 + 2.0 * it }, List(19) { 4.0 + 12.0 * it })

    @Test
    fun aClearOutOfTheTopAndBackIsOneShot() {
        assertTrue(PictureEdge.leavesTop(rise, 1.0))
        assertTrue(PictureEdge.entersTop(fall, 1.0))
        assertTrue(PictureEdge.sameShot(rise, fall, 1.0))
    }

    @Test
    fun aFallFarFromWhereItLeftIsAnotherShot() {
        // 288 px across in 0.04 s, as two different shuttles at 07:18 were.
        val other = track(100, List(19) { 1236.0 + 2.0 * it }, List(19) { 4.0 + 12.0 * it })
        assertFalse(PictureEdge.sameShot(rise, other, 1.0))
    }

    @Test
    fun aFallLongAfterIsAnotherShot() {
        val late = track(95 + 400, List(19) { 900.0 + 2.0 * it }, List(19) { 4.0 + 12.0 * it })
        assertFalse(PictureEdge.sameShot(rise, late, 1.0))
    }

    @Test
    fun aFlightInMidPictureTouchesNoEdge() {
        val mid = track(0, List(10) { 900.0 }, List(10) { 500.0 - 10.0 * it })
        assertFalse(PictureEdge.leavesTop(mid, 1.0))
        assertFalse(PictureEdge.entersTop(mid, 1.0))
    }
}
