package com.courtcommander.court

/**
 * How far another phone's clock is from this one's, from ping round trips: this phone notes when it
 * sent ([sentNs]) and got back ([receivedNs]) a ping, the other when it answered ([peerNs]). The answer
 * was given somewhere in the round trip, so the offset is known to half the trip; the quickest trips
 * pin it best. Two phones' clocks also drift apart (tens of millionths of a second a second, a few
 * milliseconds a minute), so the offset is fitted as a line through time, not one number.
 */
class ClockSync(private val keep: Int = 60) {
    private class Sample(val atNs: Long, val offsetNs: Double, val rttNs: Long)

    private val samples = ArrayDeque<Sample>()

    /** One round trip; a trip that came back before it left (a clock jumped) is ignored. */
    @Synchronized
    fun add(sentNs: Long, peerNs: Long, receivedNs: Long) {
        val rtt = receivedNs - sentNs
        if (rtt < 0) return
        val mid = sentNs + rtt / 2
        samples.addLast(Sample(mid, (peerNs - mid).toDouble(), rtt))
        while (samples.size > keep) samples.removeFirst()
    }

    /** Round trips kept. */
    val count: Int @Synchronized get() = samples.size

    /** Half the quickest round trip: how far off the offset can be, at worst. Null before any trip. */
    val errorNs: Long? @Synchronized get() = samples.minOfOrNull { it.rttNs }?.let { it / 2 }

    /**
     * The other clock's time when this clock reads [atNs]; null before any round trip. Fitted through the
     * quickest third of the trips, never fewer than [MIN_FIT]: a slow trip was held up somewhere on the
     * way, and too few trips cannot follow the drift.
     */
    @Synchronized
    fun peerTime(atNs: Long): Long? {
        if (samples.isEmpty()) return null
        val good = samples.sortedBy { it.rttNs }.take(maxOf(MIN_FIT, samples.size / 3))
        if (good.size < 3) return atNs + good.map { it.offsetNs }.sorted()[good.size / 2].toLong()
        // Least squares line: offset = a + b (t - mean t).
        val mt = good.map { it.atNs.toDouble() }.average()
        val mo = good.map { it.offsetNs }.average()
        var stt = 0.0
        var sto = 0.0
        for (s in good) {
            val dt = s.atNs - mt
            stt += dt * dt
            sto += dt * (s.offsetNs - mo)
        }
        val b = if (stt > 0) sto / stt else 0.0
        return atNs + (mo + b * (atNs - mt)).toLong()
    }

    private companion object {
        const val MIN_FIT = 6
    }
}
