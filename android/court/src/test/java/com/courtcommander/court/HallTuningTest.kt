package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class HallTuningTest {
    private fun flight(y: Double, b: Double, r: Double, n: Int = 40, rnd: Random = Random(1)) =
        List(n) { Triple(y + rnd.nextDouble(-6.0, 6.0), b + rnd.nextDouble(-4.0, 4.0), r + rnd.nextDouble(-3.0, 3.0)) }

    @Test
    fun theDefaultsStandUntilEnoughSureFlights() {
        val t = HallTuning()
        repeat(4) { t.learn(flight(190.0, 85.0, 115.0)) }
        assertEquals(ColourLimits.DEFAULT, t.limits())
    }

    @Test
    fun aDarkerHallLowersTheBrightnessLimitButNeverFar() {
        val t = HallTuning()
        // Shuttles in a dim hall: full-range brightness about 150, where the default limit is about 151.
        repeat(8) { t.learn(flight(150.0, 85.0, 115.0)) }
        val l = t.limits()
        assertTrue(l.minLuma < ColourLimits.DEFAULT.minLuma)
        assertTrue(l.minLuma >= ColourLimits.DEFAULT.minLuma - 15)
        // A hall far darker still is held at the same floor: floor and skin must never pass.
        val dark = HallTuning()
        repeat(8) { dark.learn(flight(60.0, 85.0, 115.0)) }
        assertEquals(ColourLimits.DEFAULT.minLuma - 15, dark.limits().minLuma)
    }

    @Test
    fun itComesBackAsSaved() {
        val t = HallTuning()
        repeat(6) { t.learn(flight(170.0, 88.0, 118.0)) }
        val back = HallTuning.fromText(t.toText())
        assertEquals(t.flights, back.flights)
        assertEquals(t.limits(), back.limits())
    }

    @Test
    fun aRefitLearnsFromAnswersAndKeepsTheOldScoreWhenItCannotDoBetter() {
        val base = FlightModel.BASE
        fun x(red: Double, luma: Double) = doubleArrayOf(2.5, 3.5, 0.9, 1.5, 0.3, 0.05, 6.0, red, luma)
        // In this hall shuttles look redder than the fitted score expects, and shoes are redder still.
        val shuttles = List(8) { x(127.0 + it * 0.2, 190.0) to true }
        val shoes = List(8) { x(132.0 + it * 0.2, 175.0) to false }
        val refit = FlightModel.refit(shuttles + shoes, base)
        assertNotNull(refit)
        assertTrue(shuttles.count { refit!!.score(it.first) >= FlightModel.THRESHOLD } > shuttles.count { base.score(it.first) >= FlightModel.THRESHOLD })
        // Too few answers: no refit.
        assertNull(FlightModel.refit(shuttles.take(3) + shoes.take(3), base))
    }

    @Test
    fun mostlyYesAnswersStillRefitButNeverLetInANo() {
        val base = FlightModel.BASE
        fun x(red: Double, luma: Double) = doubleArrayOf(2.5, 3.5, 0.9, 1.5, 0.3, 0.05, 6.0, red, luma)
        // As on 8 Dec: many yes answers on shuttles the fitted score finds too red, a couple of no answers.
        val shuttles = List(12) { x(127.0 + it * 0.2, 190.0) to true }
        val shoes = List(2) { x(134.0 + it * 0.5, 170.0) to false }
        val refit = FlightModel.refit(shuttles + shoes, base)
        assertNotNull(refit)
        assertTrue(shuttles.count { refit!!.score(it.first) >= FlightModel.THRESHOLD } > shuttles.count { base.score(it.first) >= FlightModel.THRESHOLD })
        assertTrue(shoes.none { refit!!.score(it.first) >= FlightModel.THRESHOLD })
        // A "no" that looks just like the shuttles cannot be kept out by any refit that gains the yeses: none is kept.
        val lookalike = listOf(x(128.0, 190.0) to false, x(128.4, 190.0) to false)
        assertNull(FlightModel.refit(shuttles + lookalike, base))
    }

    @Test
    fun learningWhileLiveTrackingReadsNeverBreaksTheRead() {
        // As on the phone: the clip checks learn on one thread while live tracking reads the limits.
        val t = HallTuning()
        val sight = List(60) { Triple(170.0 + it % 5, 88.0, 118.0) }
        repeat(6) { t.learn(sight) }
        val learner = Thread { repeat(4000) { t.learn(sight) } }
        var failed: Throwable? = null
        val reader = Thread { runCatching { repeat(400) { t.limits(); t.band() } }.onFailure { failed = it } }
        learner.start(); reader.start()
        learner.join(); reader.join()
        assertNull(failed)
    }
}
