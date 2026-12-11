package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Test

class CourtPointsTest {
    // The synthetic court's true outer corners, 1920 x 1080.
    private val outer = listOf(Pixel(274.086, 980.328), Pixel(1645.914, 980.328), Pixel(1184.594, 332.905), Pixel(735.406, 332.905))

    @Test
    fun theLinesAreWhereTheRulesPutThem() {
        assertEquals(0.0, NearLine.BASELINE.y(), 1e-9)
        assertEquals(0.74, NearLine.LONG_SERVICE.y(), 0.03) // 0.76 m to the far edge of the paint
        assertEquals(4.70, NearLine.SHORT_SERVICE.y(), 0.03) // 1.98 m short of the net at 6.70 m
    }

    @Test
    fun outerCornersComeBackFromAnyLine() {
        for (line in NearLine.entries) {
            val circles = CourtPoints.pointsFrom(outer, line.y(), farY = line.farY())
            val back = CourtPoints.outerFrom(circles, line.y(), farY = line.farY())
            back.zip(outer).forEach { (b, o) ->
                assertEquals("$line u", o.u, b.u, 1e-6)
                assertEquals("$line v", o.v, b.v, 1e-6)
            }
        }
    }

    @Test
    fun serviceLineCirclesSitInsideTheCourtPicture() {
        // The near circles move up the picture, towards the net, when they mark a line further in.
        val base = outer[0].v
        val long = CourtPoints.pointsFrom(outer, NearLine.LONG_SERVICE.y())[0].v
        val short = CourtPoints.pointsFrom(outer, NearLine.SHORT_SERVICE.y())[0].v
        assert(long < base && short < long)
    }

    @Test
    fun aSideViewHalfGivesTheWholeCourtEvenWhenPlacedMirrored() {
        val sport = Sport.BADMINTON
        // Seen from beside the near sideline: the near half's baseline at the right, the far half running
        // off the left edge of a 1920 x 1080 picture.
        val picture = listOf(1700.0 to 950.0, 1550.0 to 520.0, -900.0 to 560.0, -1400.0 to 1250.0)
        val h = homography(sport.outline, picture)
        fun at(x: Double, y: Double) = (h * Vec3(x, y, 1.0)).let { Pixel(it.x / it.z, it.y / it.z) }
        val w = sport.width
        val net = NearLine.SIDE_HALF.farY(sport)
        assertEquals(sport.length / 2, net, 1e-9)
        val placed = listOf(at(0.0, 0.0), at(w, 0.0), at(w, net), at(0.0, net))
        // The same circles with 1 put on the far baseline corner instead, and 3 and 4 swapped to match.
        val mirrored = listOf(placed[1], placed[0], placed[3], placed[2])
        for (circles in listOf(placed, mirrored)) {
            val outer = CourtPoints.outerFrom(CourtPoints.sideOrder(circles), NearLine.SIDE_HALF.y(sport), sport, net)
            outer.zip(picture).forEach { (o, p) ->
                assertEquals(p.first, o.u, 1e-6)
                assertEquals(p.second, o.v, 1e-6)
            }
        }
    }

    @Test
    fun everyCrossingOfTheBadmintonCourtIsListed() {
        val c = CourtPoints.crossings(Sport.BADMINTON)
        // 6 lines across (baseline, long and short service line in each half) by 4 sidelines (doubles and
        // singles, both sides), plus the centre line meeting the baseline and both service lines in each half.
        assertEquals(6 * 4 + 6, c.size)
        Sport.BADMINTON.outline.forEach { corner -> assert(corner in c) { "missing corner $corner" } }
    }

    @Test
    fun anyFourCrossingsGiveTheWholeCourtHoweverTheyArePlaced() {
        val sport = Sport.BADMINTON
        // A phone beside the near sideline, level with the near half, as on court.
        val cam = CameraPose.lookAt(Vec3(-2.0, 3.0, 1.5), Vec3(3.0, 6.0, 0.0), 1920, 1080, 75.0)
        fun at(p: Pair<Double, Double>) = cam.project(Vec3(p.first, p.second, 0.0))
        val picture = sport.outline.map { at(it).let { q -> q.u to q.v } }
        val c = CourtPoints.crossings(sport)
        val ss = NearLine.SHORT_SERVICE.y(sport)
        // Both ends of the near short service line, and of the near baseline.
        val marks = listOf(c.first { it.first == 0.0 && kotlin.math.abs(it.second - ss) < 0.01 }, c.first { it.first == sport.width && kotlin.math.abs(it.second - ss) < 0.01 }, sport.width to 0.0, 0.0 to 0.0)
        val circles = marks.map(::at)
        val w = sport.width
        val l = sport.length
        // The same circles named mirrored, and named from the far end: the court looks the same either way.
        for (named in listOf(marks, marks.map { (x, y) -> w - x to y }, marks.map { (x, y) -> w - x to l - y })) {
            assert(CourtPoints.usable(named))
            val outer = CourtPoints.outerFromMarks(circles, named, sport)
            outer.zip(picture).forEach { (o, p) ->
                assertEquals(p.first, o.u, 1e-6)
                assertEquals(p.second, o.v, 1e-6)
            }
            CourtPoints.pointsFromMarks(outer, named, sport, near = circles).zip(circles).forEach { (a, b) ->
                assertEquals(b.u, a.u, 1e-6)
                assertEquals(b.v, a.v, 1e-6)
            }
        }
        assert(!CourtPoints.usable(listOf(0.0 to 0.0, w to 0.0, w / 2 to 0.0, 0.0 to l)))
    }
}
