package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LowRateLearningTest {
    private fun x(red: Double, straight: Double) = doubleArrayOf(2.4, 4.5, straight, 1.2, 0.3, 0.3, 5.9, red, 175.0)

    @Test
    fun aModelLearnedFromNothingTellsShuttlesFromShoes() {
        val shuttles = List(10) { x(117.0 + it * 0.5, 0.7) to true }
        val shoes = List(10) { x(129.0 + it * 0.3, 1.0) to false }
        val m = FlightModel.train(shuttles + shoes, FlightModel.NONE)
        assertTrue(shuttles.all { m.score(it.first) >= FlightModel.LOW_RATE_THRESHOLD })
        assertTrue(shoes.all { m.score(it.first) < FlightModel.LOW_RATE_THRESHOLD })
    }

    @Test
    fun aLearnedLowRateModelReplacesTheRules() {
        val cam = CameraPose.lookAt(Vec3(3.05, -4.0, 1.7), Vec3(3.05, 7.0, 0.5), 1920, 1080, hfovDeg = 70.0)
        fun run(model: FlightModel?): Int {
            val sc = ShuttleChains(30.0, 1920, streaks = true, lowRateModel = model)
            val hit = Vec3(2.0, 3.0, 2.6)
            val v = Vec3(1.0, 14.0, 7.0)
            for (f in 0 until 40) {
                val p = Physics.simulate(hit, v, doubleArrayOf(f / 30.0)).single().position
                if (p.z > 0) { val px = cam.project(p); sc.add(f, listOf(Candidate(px.u, px.v, 90, 0.3, 0.3, 175.0, 118.0, 80.0))) }
            }
            return sc.flights().size
        }
        // The rules pass this clean flight; a model that has learned to say no to everything does not.
        assertTrue(run(null) == 1)
        assertTrue(run(FlightModel(DoubleArray(9), -5.0)) == 0)
    }

    @Test
    fun aPathFollowedThroughAHitIsStillAFlight() {
        // From a phone video at 30 fps, as the tracker followed it: a clear up from the near court, its
        // fall, the far player's hit at frame 105, and the return into the near court.
        val frames = intArrayOf(66, 67, 69, 70, 71, 72, 73, 74, 75, 76, 77, 78, 79, 80, 81, 82, 83, 84, 85, 86, 87, 88, 89, 90, 91, 92, 93, 94, 95, 96, 97, 98, 99, 100, 101, 102, 103, 104, 105, 106, 107, 108, 109, 110, 111, 112, 115, 116, 117, 118, 119, 120, 121, 122, 123, 124, 125, 126, 127, 128, 129, 130, 131, 132, 133, 134, 135, 136, 137, 138, 139)
        val u = intArrayOf(773, 647, 407, 358, 315, 301, 289, 280, 276, 273, 273, 274, 276, 280, 284, 290, 295, 301, 309, 318, 327, 337, 346, 357, 369, 380, 393, 406, 418, 432, 444, 459, 473, 488, 502, 518, 533, 549, 557, 550, 536, 526, 511, 502, 499, 497, 487, 489, 489, 492, 497, 502, 510, 519, 529, 540, 552, 567, 584, 601, 620, 641, 662, 687, 709, 736, 761, 787, 815, 843, 871)
        val v = intArrayOf(891, 831, 768, 734, 732, 727, 722, 718, 716, 714, 713, 713, 710, 710, 709, 708, 709, 708, 708, 707, 707, 707, 706, 706, 707, 706, 706, 706, 705, 705, 704, 704, 704, 704, 704, 703, 702, 702, 701, 697, 694, 693, 689, 686, 687, 686, 676, 677, 671, 671, 673, 668, 667, 665, 663, 661, 659, 658, 656, 655, 655, 655, 652, 649, 649, 648, 646, 645, 644, 643, 642)
        val sc = ShuttleChains(30.0, 1920, streaks = true)
        for (k in frames.indices) sc.add(frames[k], listOf(Candidate(u[k].toDouble(), v[k].toDouble(), 90, 0.3, 0.0, 190.0, 117.0, 85.0)))
        val f = sc.flights().single()
        assertEquals(66, f.frames.first())
        assertEquals(139, f.frames.last())
    }

    /** 30 fps: a shot coming down fast, stopping dead at frame 20 and rolling a little, the spot wobbling as it does in a phone video. */
    private fun landingAt30(): Triple<IntArray, DoubleArray, DoubleArray> {
        val frames = IntArray(40) { it }
        val u = DoubleArray(40) { if (it <= 20) 300.0 + 28.0 * it else 860.0 + 1.5 * (it - 20) + if (it % 2 == 0) 6.0 else -6.0 }
        val v = DoubleArray(40) { if (it <= 20) 400.0 + 12.0 * it else 640.0 + if (it % 3 == 0) 4.0 else -3.0 }
        return Triple(frames, u, v)
    }

    @Test
    fun aShuttleThatStopsDeadAndRollsIsFollowedToItsRest() {
        val (frames, u, v) = landingAt30()
        val sc = ShuttleChains(30.0, 1920, streaks = true)
        for (k in frames.indices) sc.add(frames[k], listOf(Candidate(u[k], v[k], 90, 0.3, 0.0, 190.0, 117.0, 85.0)))
        val t = sc.track()
        assertTrue("followed for a rest's length after landing", t.frames.last() >= 32)
        assertEquals(20.0, FlightFit.splitAtLanding(t).second!!.toDouble(), 1.0)
    }

    @Test
    fun theTopOfALobAt30FpsIsNoRest() {
        // Hangs nearly still for a few frames at the top, then falls away.
        val n = 40
        val frames = IntArray(n) { it }
        val v = DoubleArray(n) { val t = (it - 15) / 30.0; 300.0 + 2000.0 * t * t }
        val u = DoubleArray(n) { 500.0 + 3.0 * it }
        assertEquals(null, FlightFit.restIndex(frames, u, v, 30.0, 1.0))
    }
}
