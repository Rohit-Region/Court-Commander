package com.courtcommander.capture

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class FrameLogRepairTest {
    private val period = 8_333_333L

    /**
     * A 120 fps video with frames dropped here and there, as the encoder keeps it: sensor times, ns.
     * Drops come when the phone is busy, at no set beat (on 8 Dec: 33 gaps in 730 frames, 2 to 8 long).
     */
    private fun sensorTimes(start: Long): LongArray {
        val rnd = java.util.Random(8)
        val t = ArrayList<Long>()
        var at = start
        for (k in 0 until 730) {
            t += at
            at += if (rnd.nextInt(22) == 0) (2 + rnd.nextInt(6)) * period else period
        }
        return t.toLongArray()
    }

    /** As on 8 Dec: the Nothing phone logged every other frame, with rows from before the video began. */
    @Test
    fun aLogOfEveryOtherFrameIsFilledFromTheVideo() {
        val sensor = sensorTimes(48_000_000_000_000L)
        val before = (1..40).map { sensor[0] - it * 2 * period }.reversed()
        val logged = (before + sensor.filterIndexed { i, _ -> i % 2 == 1 }).toLongArray()
        // The video counts from zero, in whole microseconds.
        val video = LongArray(sensor.size) { (sensor[it] - sensor[0]) / 1000 }
        val got = FrameLogRepair.align(logged, video)
        assertNotNull(got)
        got!!.zip(sensor.toTypedArray()).forEach { (a, b) -> assert(kotlin.math.abs(a - b) < 1_000) { "$a vs $b" } }
    }

    /** The Razr logs a row a frame: left alone. */
    @Test
    fun aLogWithARowPerFrameIsLeftAlone() {
        val sensor = sensorTimes(1_000_000L)
        val video = LongArray(sensor.size) { (sensor[it] - sensor[0]) / 1000 }
        assertNull(FrameLogRepair.align(sensor, video))
    }

    /** A log from some other clip lines up with nothing: not rewritten. */
    @Test
    fun aLogThatMatchesNoFramesIsLeftAlone() {
        val sensor = sensorTimes(5_000_000_000L)
        val video = LongArray(sensor.size) { (sensor[it] - sensor[0]) / 1000 }
        val other = LongArray(300) { 9_000_000_000L + it * 13_000_017L }
        assertNull(FrameLogRepair.align(other, video))
    }
}
