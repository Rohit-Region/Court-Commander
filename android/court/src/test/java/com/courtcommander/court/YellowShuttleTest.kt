package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class YellowShuttleTest {
    private val w = 1920
    private val h = 1080

    /** Planes filled with wooden floor, then patches painted in. */
    private class Planes(w: Int, h: Int) {
        val y = ByteArray(w * h) { 120.toByte() }
        val u = ByteArray(w / 2 * (h / 2)) { 110.toByte() } // floor: some blue
        val v = ByteArray(w / 2 * (h / 2)) { 146.toByte() } // floor: a lot of red
    }

    private fun paint(p: Planes, cx: Int, cy: Int, r: Int, y: Int, u: Int, v: Int) {
        for (yy in cy - r..cy + r) for (xx in cx - r..cx + r) {
            p.y[yy * w + xx] = y.toByte()
            p.u[(yy / 2) * (w / 2) + xx / 2] = u.toByte()
            p.v[(yy / 2) * (w / 2) + xx / 2] = v.toByte()
        }
    }

    @Test
    fun onlyTheYellowShuttleIsFound() {
        val p = Planes(w, h)
        paint(p, 600, 300, 4, y = 215, u = 84, v = 113) // the shuttle, as measured
        paint(p, 1200, 500, 5, y = 230, u = 128, v = 128) // white: a shirt, a line, glare
        paint(p, 300, 800, 5, y = 170, u = 125, v = 150) // bright floorboard
        paint(p, 1500, 200, 60, y = 210, u = 84, v = 113) // big yellow: a sign, not a shuttle
        val found = YellowShuttleDetector(w, h).detect(p.y, p.u, p.v)
        assertEquals(1, found.size)
        assertEquals(600.0, found[0].u, 2.0)
        assertEquals(300.0, found[0].v, 2.0)
        // A solid 9 x 9 patch in a 17 x 17 window, on bright floor: about a quarter yellow, nothing dark.
        assertEquals(0.28, found[0].yellow, 0.08)
        assertEquals(0.0, found[0].dark, 1e-9)
        // Its own colour back on the full range: painted at luma 215 and red 113 in video values.
        assertEquals((215 - 16) * 255.0 / 219, found[0].luma, 1.0)
        assertEquals((113 - 128) * 255.0 / 224 + 128, found[0].red, 1.0)
    }

    /**
     * By the roof lights in haze (8 Dec, wide lens) the shuttle is near white, too blue for the plain
     * test, yet plainly yellower than the lit haze round it; a glare patch as blue as its haze is not taken.
     */
    @Test
    fun aWashedOutShuttleInLitHazeIsFoundButGlareIsNot() {
        val p = Planes(w, h)
        // Lit haze near the lights: bright, neutral.
        for (yy in 0 until 400) for (xx in 0 until w) p.y[yy * w + xx] = 200.toByte()
        for (yy in 0 until 200) for (xx in 0 until w / 2) { p.u[yy * (w / 2) + xx] = 131.toByte(); p.v[yy * (w / 2) + xx] = 126.toByte() }
        paint(p, 600, 150, 3, y = 230, u = 112, v = 128) // the shuttle: luma 250, blue 109 full range
        paint(p, 1200, 150, 4, y = 232, u = 129, v = 127) // glare: as blue as the haze
        paint(p, 1500, 150, 4, y = 232, u = 123, v = 127) // warm glare: a little yellow, not enough
        val found = YellowShuttleDetector(w, h).detect(p.y, p.u, p.v)
        assertEquals(1, found.size)
        assertEquals(600.0, found[0].u, 3.0)
        assertEquals(150.0, found[0].v, 3.0)
    }

    /** A far lob falling slowly through a wide lens crosses under 150 pixels but stays in view: still a flight. */
    @Test
    fun aSlowFarLobIsAFlightButAShortDartIsNot() {
        fun flights(frames: Int, travel: Double): Int {
            val chains = ShuttleChains(120.0)
            for (i in 0 until frames) {
                val t = i / (frames - 1.0)
                chains.add(i, listOf(Candidate(860.0 + 12 * t, 140.0 + travel * t, 24, yellow = 0.3, dark = 0.0, luma = 225.0, red = 120.0)))
            }
            for (i in frames until frames + 10) chains.add(i, emptyList())
            return chains.flights().size
        }
        assertEquals(1, flights(frames = 34, travel = 88.0)) // 0.28 s, 88 px: the 8 Dec lob
        assertEquals(0, flights(frames = 20, travel = 88.0)) // 0.16 s: too brief for so short a path
        assertEquals(0, flights(frames = 40, travel = 50.0)) // barely moves: a speck
    }

    @Test
    fun followsTheFlightThroughClutterAndIgnoresStillSpecks() {
        val rnd = Random(11)
        val chains = ShuttleChains(240.0)
        // A clear: up and across, then down; plus a still yellow speck and random flecks every frame.
        for (i in 0 until 300) {
            val c = ArrayList<Candidate>()
            if (i in 40..260 && i % 17 != 0) { // missed now and then
                val t = (i - 40) / 240.0
                c += Candidate(300 + 1400 * t, 900 - 2200 * t + 2600 * t * t, 60, yellow = 0.4, dark = 0.05, luma = 210.0, red = 114.0)
            }
            c += Candidate(800.0 + rnd.nextDouble(), 950.0 + rnd.nextDouble(), 20) // speck on the floor
            repeat(3) { c += Candidate(rnd.nextDouble() * w, rnd.nextDouble() * h, 12) }
            chains.add(i, c.shuffled(rnd))
        }
        val t = chains.track()
        assertTrue("too short: ${t.size}", t.size > 150)
        // Every point of the chosen track lies on the flight.
        for (k in 0 until t.size) {
            val s = (t.frames[k] - 40) / 240.0
            assertEquals(300 + 1400 * s, t.u[k], 3.0)
            assertTrue(abs(900 - 2200 * s + 2600 * s * s - t.v[k]) < 3.0)
        }
    }

    @Test
    fun racketSwingsAreNotTakenForAFlight() {
        val rnd = Random(4)
        val chains = ShuttleChains(240.0)
        for (i in 0 until 400) {
            val c = ArrayList<Candidate>()
            // A player swinging, sized as measured on real rallies: about 200 px of travel, with the few
            // pixels of jitter a racket frame's yellow sliver gives, a thin line beside dark strings.
            // (A swing far smoother and longer than any measured would be taken for a flight.)
            val k = i % 80
            if (k < 30) {
                val a = Math.PI * k / 45
                c += Candidate(1000 + 100 * Math.cos(a) + rnd.nextDouble(-4.0, 4.0), 600 + 100 * Math.sin(a) + rnd.nextDouble(-4.0, 4.0), 30, yellow = 0.08, dark = 0.25, luma = 185.0, red = 127.0)
            }
            // One real flight late in the clip: a solid yellow spot.
            if (i in 300..360) c += Candidate(200.0 + 12 * (i - 300), 300.0 + 4 * (i - 300) + 0.05 * (i - 300) * (i - 300), 60, yellow = 0.4, dark = 0.05, luma = 210.0, red = 114.0)
            chains.add(i, c)
        }
        val shots = chains.flights()
        assertEquals(1, shots.size)
        assertTrue(shots[0].frames.first() >= 300)
    }

    @Test
    fun aLobRisingAndFallingBackIsStillAFlight() {
        // Seen from behind the court a high clear goes up and comes back down the same line.
        val chains = ShuttleChains(240.0)
        for (i in 0 until 300) {
            val t = i / 240.0
            chains.add(i, listOf(Candidate(960.0 + 30 * t, 900 - 1800 * t + 1500 * t * t, 70, yellow = 0.4, dark = 0.05, luma = 210.0, red = 114.0)))
        }
        assertTrue(chains.track().size > 200)
    }

    @Test
    fun cubicFitIsExact() {
        val t = DoubleArray(10) { it / 9.0 }
        val y = DoubleArray(10) { 2 - 3 * t[it] + 0.5 * t[it] * t[it] + 4 * t[it] * t[it] * t[it] }
        val c = cubicFit(t, y)
        assertEquals(2.0, c[0], 1e-6); assertEquals(-3.0, c[1], 1e-6); assertEquals(0.5, c[2], 1e-6); assertEquals(4.0, c[3], 1e-6)
    }

    @Test
    fun everyShotOfAClipIsListedInOrder() {
        val chains = ShuttleChains(240.0)
        for (i in 0 until 600) {
            val c = ArrayList<Candidate>()
            if (i in 50..150) c += Candidate(300.0 + 10 * (i - 50), 800.0 - 4 * (i - 50), 60, yellow = 0.4, dark = 0.05, luma = 210.0, red = 114.0)
            if (i in 300..420) c += Candidate(1500.0 - 9 * (i - 300), 300.0 + 3 * (i - 300), 60, yellow = 0.4, dark = 0.05, luma = 210.0, red = 114.0)
            chains.add(i, c)
        }
        val shots = chains.flights()
        assertEquals(2, shots.size)
        assertEquals(50, shots[0].frames.first())
        assertEquals(300, shots[1].frames.first())
    }

    @Test
    fun aStillSpeckAloneGivesNoTrack() {
        val chains = ShuttleChains(240.0)
        for (i in 0 until 100) chains.add(i, listOf(Candidate(500.0, 500.0, 20)))
        assertEquals(0, chains.track().size)
    }

    @Test
    fun aFlightThatEndsOnTheFloorCountsAndKeepsItsLanding() {
        // The rally-ending shot: 100 frames of flight, then the shuttle lies still for over a second,
        // which on its own would make the whole chain look slow and short.
        val rnd = Random(7)
        val chains = ShuttleChains(240.0)
        for (i in 0 until 450) {
            val c = ArrayList<Candidate>()
            if (i <= 150) {
                if (i >= 50) c += Candidate(300.0 + 10 * (i - 50), 400.0 + 4 * (i - 50), 60, yellow = 0.4, dark = 0.05, luma = 210.0, red = 114.0)
            } else {
                c += Candidate(1300.0 + rnd.nextDouble(-0.3, 0.3), 800.0 + rnd.nextDouble(-0.3, 0.3), 60, yellow = 0.4, dark = 0.05, luma = 210.0, red = 114.0)
            }
            chains.add(i, c)
        }
        assertEquals(1, chains.flights().size)
        val t = chains.track()
        assertEquals(50, t.frames.first())
        assertTrue("the resting points are kept for the landing: ends at ${t.frames.last()}", t.frames.last() > 400)
    }

    @Test
    fun theFlightHandedToLineCallingIsTheOneThatLanded() {
        // A long clear that leaves the picture, then a shorter drop shot that lands and stays.
        val chains = ShuttleChains(240.0)
        for (i in 0 until 600) {
            val c = ArrayList<Candidate>()
            if (i in 20..160) c += Candidate(200.0 + 11 * (i - 20), 900.0 - 5 * (i - 20), 60, yellow = 0.4, dark = 0.05, luma = 210.0, red = 114.0)
            if (i in 300..380) c += Candidate(1500.0 - 9 * (i - 300), 300.0 + 6 * (i - 300), 60, yellow = 0.4, dark = 0.05, luma = 210.0, red = 114.0)
            if (i in 381..600) c += Candidate(780.0, 780.0, 60, yellow = 0.4, dark = 0.05, luma = 210.0, red = 114.0)
            chains.add(i, c)
        }
        assertEquals(2, chains.flights().size)
        assertEquals(300, chains.track().frames.first())
    }

    @Test
    fun aFlightIsFollowedWhenOnlyEveryThirdPictureIsLookedAt() {
        // Live on a hot phone: pictures numbered at 30 a second, but only every third one looked at.
        val chains = ShuttleChains(30.0)
        for (i in 0 until 30 step 3) {
            val t = i / 30.0
            chains.add(i, listOf(Candidate(300 + 1400 * t, 900 - 2200 * t + 2600 * t * t, 60, yellow = 0.4, dark = 0.05, luma = 210.0, red = 114.0)))
        }
        assertEquals(1, chains.flights().size)
    }

    // A flight seen from another view and lens: dimmer and duller than the clips the score was fitted
    // on, so it scores far below the line while flying plainly as a shuttle does.
    private fun dullFlight(red: Double) = (0 until 15).map { i ->
        val t = i / 30.0
        i to Candidate(400 + 1200 * t, 300 + 900 * t + 1500 * t * t, 60, yellow = 0.08, dark = 0.5, luma = 165.0, red = red)
    }

    @Test
    fun liveTakesAFlightTheScoreTurnsDownWhenItFliesLikeAShuttle() {
        val scoreOnly = ShuttleChains(30.0)
        val rules = ShuttleChains(30.0, flightRules = true)
        for ((i, c) in dullFlight(red = 119.0)) {
            scoreOnly.add(i, listOf(c))
            rules.add(i, listOf(c))
        }
        assertEquals(0, scoreOnly.flights().size)
        assertEquals(1, rules.flights().size)
    }

    @Test
    fun theFlightRulesStillTurnAwayYellowShoeTrim() {
        val rules = ShuttleChains(30.0, flightRules = true)
        for ((i, c) in dullFlight(red = 124.6)) rules.add(i, listOf(c))
        assertEquals(0, rules.flights().size)
    }

    // Five looks of a shuttle climbing out of the top of the picture after a clear, as live tracking
    // saw one at 07:18 on 24 Nov: dull, so the score turns it down, and in view only 0.13 s.
    private fun clearLeaving(topV: Double) = listOf(123.8, 92.3, 63.8, 38.3, 11.9).mapIndexed { i, v ->
        (83 + i) to Candidate(768.8 - 3.4 * i, v - 11.9 + topV, 18, yellow = 0.08, dark = 0.5, luma = 165.0, red = 119.0)
    }

    @Test
    fun liveKeepsAClearCutShortByTheTopOfThePicture() {
        val rules = ShuttleChains(30.0, flightRules = true)
        for ((i, c) in clearLeaving(topV = 11.9)) rules.add(i, listOf(c))
        assertEquals(1, rules.flights().size)
    }

    @Test
    fun theSameShortRiseInMidPictureIsNotAFlight() {
        // Nothing cut it short: a rise this brief and short is a racket or a glint.
        val rules = ShuttleChains(30.0, flightRules = true)
        for ((i, c) in clearLeaving(topV = 400.0)) rules.add(i, listOf(c))
        assertEquals(0, rules.flights().size)
    }
}
