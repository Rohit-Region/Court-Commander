package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CourtDrawingTest {
    private val sport = Sport.BADMINTON
    private val centre = Vec3(sport.width / 2, sport.length / 2, 0.0)

    private fun distanceToSegments(p: Pixel, segs: List<CourtDrawing.Segment>): Double = segs.minOf { s ->
        val dx = s.b.u - s.a.u
        val dy = s.b.v - s.a.v
        val t = (((p.u - s.a.u) * dx + (p.v - s.a.v) * dy) / (dx * dx + dy * dy).coerceAtLeast(1e-9)).coerceIn(0.0, 1.0)
        kotlin.math.hypot(s.a.u + t * dx - p.u, s.a.v + t * dy - p.v)
    }

    @Test
    fun theDrawnLinesPassThroughWhereTheCameraSeesThem() {
        val cam = CameraPose.lookAt(Vec3(3.05, -4.0, 2.0), centre, 1920, 1080, hfovDeg = 70.0)
        val segs = CourtDrawing.segments(cam, sport)
        // Centre line, short service line, the singles sideline and a net post top.
        val marks = listOf(Vec3(3.05, 3.0, 0.0), Vec3(2.0, sport.netY - 1.98 - 0.02, 0.0), Vec3(0.48, 9.0, 0.0), sport.netPostTops[1])
        marks.forEach { assertEquals(0.0, distanceToSegments(cam.project(it), segs), 0.5) }
    }

    @Test
    fun aCircleOffItsCornerPutsTheServiceLinesOffThePaint() {
        val truth = CameraPose.lookAt(Vec3(-2.1, -2.1, 1.6), centre, 1920, 1080, hfovDeg = 70.0)
        val focal = truth.focalPx
        val corners = sport.outline.map { (x, y) -> truth.project(Vec3(x, y, 0.0)) }
        // The far-left circle on the far short service line end instead of the far corner.
        val wrong = corners.toMutableList().apply { this[3] = truth.project(Vec3(0.0, sport.netY + 1.98, 0.0)) }
        val solved = CameraPose.fromCorners(wrong, 1920, 1080, focal)
        val segs = CourtDrawing.segments(solved, sport)
        val nearShortService = truth.project(Vec3(3.05, sport.netY - 1.98 - 0.02, 0.0))
        assertTrue(distanceToSegments(nearShortService, segs) > 20.0)
    }

    @Test
    fun linesBehindTheCameraAreLeftOut() {
        // A camera standing on the court looking at the far end has the near baseline behind it.
        val cam = CameraPose.lookAt(Vec3(3.05, 3.0, 1.5), Vec3(3.05, 13.4, 0.0), 1920, 1080, hfovDeg = 70.0)
        val segs = CourtDrawing.segments(cam, sport)
        assertTrue(segs.isNotEmpty())
        assertTrue(segs.all { s -> listOf(s.a, s.b).all { kotlin.math.abs(it.u) < 1e5 && kotlin.math.abs(it.v) < 1e5 } })
    }
}
