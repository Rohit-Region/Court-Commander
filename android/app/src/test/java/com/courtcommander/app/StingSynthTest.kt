package com.courtcommander.app

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class StingSynthTest {
    @Test
    fun everyStingIsShortLoudAndUnclipped() {
        Sting.entries.forEach { s ->
            val pcm = StingSynth.render(s)
            val seconds = pcm.size.toDouble() / StingSynth.RATE
            val peak = pcm.maxOf { abs(it.toInt()) }
            assertTrue("$s lasts $seconds s", seconds in 0.04..0.8)
            assertTrue("$s peaks at $peak", peak in 20_000 until Short.MAX_VALUE.toInt())
        }
    }

    @Test
    fun stingsStartWithoutAClick() {
        Sting.entries.forEach { s ->
            val pcm = StingSynth.render(s)
            assertTrue("$s first sample ${pcm[0]}", abs(pcm[0].toInt()) < 500)
        }
    }

    @Test
    fun verdictsMapToTheirStings() {
        assertTrue(Stings.forCall("IN") == Sting.IN)
        assertTrue(Stings.forCall("OUT") == Sting.OUT)
        assertTrue(Stings.forCall("TOO CLOSE") == Sting.TOO_CLOSE)
        assertTrue(Stings.forCall("NO CALL") == null)
    }
}
