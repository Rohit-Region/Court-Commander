package com.courtcommander.app

import com.courtcommander.court.ShotFacts
import com.courtcommander.court.ShotKind
import com.courtcommander.court.ShuttleTrack
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class RallyExportTest {
    private fun shot(video: String, first: Int, last: Int, fps: Double = 120.0) = VideoImport.Shot(
        File(video), fps, 1920, 1080, 0, ShuttleTrack(intArrayOf(first, last), doubleArrayOf(0.0, 1.0), doubleArrayOf(0.0, 1.0), fps), first / fps,
    )

    private fun facts(start: Int, end: Int, speed: Double? = null) = ShotFacts(start, end, speed, -12.0, 3.0, 0.4, null, null, kind = ShotKind.SMASH, hitter = "P2")

    @Test
    fun aRallyInOnePieceIsCutWithALittleEitherSide() {
        val rally = listOf(shot("p1.mp4", 240, 300), shot("p1.mp4", 360, 480))
        val plan = exportPlan(rally, listOf(0 to facts(240, 300), 0 to facts(360, 480))) { 8.0 }
        assertEquals(1, plan.clips.size)
        assertEquals(1.0, plan.clips[0].fromS, 1e-9) // a second before the serve at 2 s
        assertEquals(5.5, plan.clips[0].toS, 1e-9) // a second and a half after the last shot ends at 4 s
        assertEquals(listOf(1.0, 2.0), plan.shots.map { it.atS })
    }

    @Test
    fun aRallyAcrossACutPlaysOnFromOnePieceToTheNext() {
        val rally = listOf(shot("p1.mp4", 840, 900), shot("p2.mp4", 60, 180))
        val plan = exportPlan(rally, listOf(0 to facts(840, 900), 1 to facts(60, 180))) { 8.0 }
        assertEquals(listOf(6.0 to 8.0, 0.0 to 3.0), plan.clips.map { it.fromS to it.toS })
        // The second shot is half a second into the second piece, which starts 2 s into the saved video.
        assertEquals(listOf(1.0, 2.5), plan.shots.map { it.atS })
        assertEquals(5.0, plan.seconds, 1e-9)
    }

    @Test
    fun theWritingNamesTheShotAndItsNumbers() {
        val s = ExportShot(3, facts(0, 10, speed = 182.4), 1.0, 1.5)
        val (head, detail) = overlayLines("Rally 5 · 20:13", s, 6, "OUT") { "Rohit ($it)" }
        assertEquals("Rally 5 · 20:13 · shot 3 of 6 · ends OUT", head)
        assertEquals("Rohit (P2) · SMASH · 182 km/h · 12° down · 0.40 m over the net", detail)
        assertEquals("Rally 5 · 20:13" to "6 shots", overlayLines("Rally 5 · 20:13", null, 6, null) { it })
    }
}
