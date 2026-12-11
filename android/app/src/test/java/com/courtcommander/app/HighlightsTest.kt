package com.courtcommander.app

import com.courtcommander.court.Call
import com.courtcommander.court.EndSeen
import com.courtcommander.court.RallyEnd
import com.courtcommander.court.RallyStory
import com.courtcommander.court.ShotFacts
import com.courtcommander.court.ShotKind
import com.courtcommander.court.ShuttleTrack
import com.courtcommander.court.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class HighlightsTest {
    private fun shot(video: String, first: Int) = VideoImport.Shot(
        File(video), 240.0, 1920, 1080, 0,
        ShuttleTrack(intArrayOf(first, first + 100), doubleArrayOf(0.0, 1.0), doubleArrayOf(0.0, 1.0), 240.0), first / 240.0,
    )

    private fun facts(start: Int, kmh: Double?, kind: ShotKind? = null) = ShotFacts(start, start + 100, kmh, 10.0, 3.0, 1.0, null, null, kind = kind)

    private fun rally(video: String, starts: List<Int>, kmh: List<Double?>, kinds: List<ShotKind?> = starts.map { null }, call: Call? = null): ReelRally {
        val shots = starts.map { shot(video, it) }
        val story = RallyStory(starts.indices.map { facts(starts[it], kmh[it], kinds[it]) }, if (call != null) RallyEnd.IN else RallyEnd.UNSEEN, EndSeen.SEEN, call)
        return ReelRally(shots, mapOf(storyKey(File(video), starts.first()) to story))
    }

    @Test
    fun theReelRunsFastestSmashLongestThenCloseCalls() {
        val rallies = listOf(
            rally("a.mp4", listOf(0, 300), listOf(250.0, 180.0), listOf(ShotKind.CLEAR, ShotKind.SMASH)),
            rally("b.mp4", listOf(0, 300, 600, 900), listOf(100.0, null, 90.0, 80.0)),
            rally("c.mp4", listOf(0), listOf(60.0), call = Call(Verdict.IN, 0.02, 0.01)),
            rally("d.mp4", listOf(0), listOf(60.0), call = Call(Verdict.IN, 0.5, 0.01)),
        )
        val reel = pickHighlights(rallies)
        assertEquals(listOf("FASTEST SHOT", "HARDEST SMASH", "LONGEST RALLY", "CLOSE CALL"), reel.map { it.title })
        assertEquals(ShotWindow(0, 0, 100), reel[0].only)
        assertEquals(ShotWindow(0, 300, 400), reel[1].only)
        assertNull(reel[2].only)
        assertEquals("IN by 2.0 cm", reel[3].detail)
    }

    @Test
    fun aDayWithNoSpeedsStillShowsItsLongestRally() {
        val reel = pickHighlights(listOf(rally("a.mp4", listOf(0, 300, 600), listOf(null, null, null))))
        assertEquals(listOf("LONGEST RALLY"), reel.map { it.title })
    }

    @Test
    fun onlyTheScoreTabCodeGivesAnAddress() {
        assertEquals("192.168.43.1:8080", addressFromQr("http://192.168.43.1:8080"))
        assertEquals("10.0.0.5:8080", addressFromQr(" http://10.0.0.5:8080/ "))
        assertNull(addressFromQr("https://example.com"))
        assertNull(addressFromQr("WIFI:S:hall;T:WPA;P:x;;"))
    }
}
