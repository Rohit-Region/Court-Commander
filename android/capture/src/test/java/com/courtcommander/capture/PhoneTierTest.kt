package com.courtcommander.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneTierTest {
    private val header = "sensor_timestamp_ns,exposure_ns,iso,frame_duration_ns,rolling_shutter_skew_ns"

    private fun log(timestamps: List<Long>, exposure: Long = 1_000_000L, iso: Int = 1600, skew: Long = 8_000_000L) =
        listOf(header) + timestamps.map { "$it,$exposure,$iso,4166666,$skew" }

    private fun steady(fps: Int, seconds: Double, start: Long = 5_000_000_000L): MutableList<Long> {
        val period = 1_000_000_000L / fps
        return MutableList((fps * seconds).toInt()) { start + it * period }
    }

    @Test
    fun steadyClipHasTrueRateAndNoDrops() {
        val s = FrameStats.parse(log(steady(240, 3.0)))!!
        assertEquals(240.0, s.fps, 0.5)
        assertEquals(720, s.frames)
        assertEquals(0, s.dropped)
        assertEquals(1_000_000L, s.exposureNs)
        assertEquals(1600, s.iso)
        assertEquals(8_000_000L, s.skewNs)
        assertTrue(s.delivers(240))
    }

    @Test
    fun gapsCountTheFramesTheyLost() {
        val ts = steady(240, 3.0)
        // Remove 3 frames in one place and 1 in another, well after the warm-up.
        repeat(3) { ts.removeAt(400) }
        ts.removeAt(600)
        val s = FrameStats.parse(log(ts))!!
        assertEquals(4, s.dropped)
        assertEquals(240.0, s.fps, 0.5)
        assertTrue(s.delivers(240)) // 4 of 720 is under 1%
    }

    @Test
    fun manyDropsFailTheMode() {
        val ts = steady(240, 3.0)
        repeat(10) { ts.removeAt(300 + it * 20) }
        val s = FrameStats.parse(log(ts))!!
        assertEquals(10, s.dropped)
        assertFalse(s.delivers(240))
    }

    @Test
    fun warmUpStallIsNotADrop() {
        val ts = steady(240, 3.0)
        repeat(20) { ts.removeAt(2) }
        assertEquals(0, FrameStats.parse(log(ts))!!.dropped)
    }

    @Test
    fun modeDeliveringHalfItsRateFails() {
        val s = FrameStats.parse(log(steady(120, 3.0)))!!
        assertEquals(120.0, s.fps, 0.5)
        assertFalse(s.delivers(240))
        assertTrue(s.delivers(120))
    }

    @Test
    fun duplicateReportsOfAFrameAreIgnored() {
        val ts = steady(240, 1.0)
        val doubled = ts.flatMap { listOf(it, it + 3_000) }.shuffled(kotlin.random.Random(1))
        val s = FrameStats.parse(log(doubled))!!
        assertEquals(240, s.frames)
        assertEquals(240.0, s.fps, 0.5)
    }

    @Test
    fun tooShortOrEmptyLogHasNoStats() {
        assertNull(FrameStats.parse(listOf(header)))
        assertNull(FrameStats.parse(log(listOf(1L, 2_000_000L))))
    }

    @Test
    fun missingColumnsLeaveFieldsEmpty() {
        val lines = listOf(header) + steady(120, 1.0).map { "$it,,,," }
        val s = FrameStats.parse(lines)!!
        assertNull(s.exposureNs)
        assertNull(s.iso)
        assertNull(s.skewNs)
    }

    @Test
    fun tiersFollowTheRateThatWasDelivered() {
        assertEquals(Tier.A, tierFor(slowMotion = true, measuredFps = 239.8))
        assertEquals(Tier.A, tierFor(slowMotion = true, measuredFps = 480.0))
        assertEquals(Tier.B, tierFor(slowMotion = true, measuredFps = 200.0))
        assertEquals(Tier.B, tierFor(slowMotion = true, measuredFps = 119.9))
        assertEquals(Tier.D, tierFor(slowMotion = true, measuredFps = 60.0))
        assertEquals(Tier.C, tierFor(slowMotion = false, measuredFps = 60.0))
        assertEquals(Tier.C, tierFor(slowMotion = false, measuredFps = 240.0))
        assertEquals(Tier.D, tierFor(slowMotion = false, measuredFps = 30.0))
        assertEquals(Tier.D, tierFor(slowMotion = true, measuredFps = null))
    }

    @Test
    fun processingLadder() {
        assertEquals(Processing.ON_PHONE, processingFor(4.0))
        assertEquals(Processing.AFTER_RALLY, processingFor(15.0))
        assertEquals(Processing.AFTER_RALLY, processingFor(59.9))
        assertEquals(Processing.ANOTHER_DEVICE, processingFor(60.0))
    }

    @Test
    fun callTimeIsSamplingPassPlusOverlappedPass() {
        // 1200 frames: 1.2 s sampling decode, 0.5 s background, 1200 x 4 ms overlapped pass.
        assertEquals(1.2 + 0.5 + 4.8, secondsToCall(240.0, decodeMsPerFrame = 1.0, detectMsPerFrame = 4.0, backgroundSeconds = 0.5), 1e-9)
        // Decoding slower than detecting sets the pace instead.
        assertEquals(3.0 + 0.0 + 3.0, secondsToCall(120.0, decodeMsPerFrame = 5.0, detectMsPerFrame = 2.0, backgroundSeconds = 0.0), 1e-9)
    }
}
