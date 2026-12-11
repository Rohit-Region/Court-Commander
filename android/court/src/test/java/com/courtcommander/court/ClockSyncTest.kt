package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Random
import kotlin.math.abs

class ClockSyncTest {
    /**
     * A hotspot ping every 2 s for two minutes: 3 to 30 ms round trips, uneven each way, and the other
     * clock 7.25 s ahead and drifting 40 millionths a second. The time read back stays within 1.5 ms:
     * no ping can tell a slow trip out from a slow trip back, so half the quickest trips' unevenness
     * stays. Combining the two phones' sightings fits what is left.
     */
    @Test
    fun anUnevenHotspotWithDriftStaysWithinOneAndAHalfMilliseconds() {
        val rnd = Random(3)
        val offset0 = 7_250_000_000L
        val drift = 40e-6
        fun peerAt(t: Long) = t + offset0 + (drift * t).toLong()
        val sync = ClockSync()
        var t = 1_000_000_000L
        repeat(60) {
            val out = 1_000_000L + (rnd.nextDouble() * 14_000_000).toLong()
            val back = 1_000_000L + (rnd.nextDouble() * 14_000_000).toLong()
            sync.add(t, peerAt(t + out), t + out + back)
            t += 2_000_000_000L
        }
        val worst = (0..10).maxOf { k -> val at = t - k * 5_000_000_000L; abs(sync.peerTime(at)!! - peerAt(at)) }
        assertEquals(0.0, worst / 1e6, 1.5)
    }

    @Test
    fun nothingIsKnownBeforeTheFirstPing() = assertNull(ClockSync().peerTime(0))

    @Test
    fun aTripThatCameBackBeforeItLeftIsIgnored() {
        val s = ClockSync()
        s.add(100, 50, 90)
        assertEquals(0, s.count)
    }
}
