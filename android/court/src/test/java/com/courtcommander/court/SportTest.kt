package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SportTest {
    private val ft = 0.3048
    private val inch = 0.0254
    private val pb = Sport.PICKLEBALL

    @Test
    fun badmintonKeepsTheCourtConstants() {
        val b = Sport.BADMINTON
        assertEquals(Court.LENGTH, b.length, 0.0)
        assertEquals(Court.DOUBLES_WIDTH, b.width, 0.0)
        assertEquals(Court.LINE_WIDTH, b.lineWidth, 0.0)
        assertEquals(0.46, Court.SINGLES_INSET, 0.0)
        assertEquals(Court.outline, b.outline)
        assertEquals(Bounds(0.46, 6.10 - 0.46, 0.0, 13.40), rallyBounds(Mode.SINGLES))
        assertEquals(CameraPose.NET_POST_TOPS, listOf(Vec3(0.0, 6.7, 1.55), Vec3(6.10, 6.7, 1.55)))
        assertEquals(12, b.lines.size)
        assertEquals(Physics.DEFAULT_VT, b.terminalVelocity, 0.0)
        assertEquals(LandingStyle.STOPS, b.landing)
        assertTrue(b.supported)
        assertTrue(b.scoring(Mode.SINGLES) === BadmintonScoring)
    }

    @Test
    fun pickleballCourtIs20By44FeetWith2InchLines() {
        assertEquals(20 * ft, pb.width, 1e-12)
        assertEquals(6.096, pb.width, 1e-9)
        assertEquals(13.4112, pb.length, 1e-9)
        assertEquals(0.0508, pb.lineWidth, 1e-9)
        assertEquals(6.7056, pb.netY, 1e-9)
    }

    @Test
    fun pickleballNetIs36InchesAtTheSidelinesAnd34InTheMiddle() {
        assertEquals(0.9144, pb.netHeightAtPostsM, 1e-9)
        assertEquals(0.8636, pb.netHeightAtCentreM, 1e-9)
        val (left, right) = pb.netPostTops
        assertEquals(22 * ft, right.x - left.x, 1e-9)
        assertEquals(-12 * inch, left.x, 1e-9)
        assertEquals(pb.netY, left.y, 0.0)
    }

    @Test
    fun kitchenLinesSit7FeetFromTheNetAndBelongToTheKitchen() {
        val across = pb.lines.filter { it.x0 == 0.0 && it.x1 == pb.width && it.y0 > 1.0 && it.y1 < pb.length - 1.0 }
        assertEquals(2, across.size)
        val (near, far) = across.sortedBy { it.y0 }
        assertEquals(7 * ft, pb.netY - near.y0, 1e-9) // outer edge, away from the net
        assertEquals(pb.lineWidth, near.y1 - near.y0, 1e-9)
        assertEquals(7 * ft, far.y1 - pb.netY, 1e-9)
    }

    @Test
    fun pickleballHasNoSinglesSidelinesOrLongServiceLineAndCentreLinesStopAtTheKitchen() {
        assertEquals(8, pb.lines.size) // 2 baselines, 2 sidelines, 2 kitchen lines, 2 centre lines
        val centre = pb.lines.filter { it.x0 > 1.0 && it.x1 < pb.width - 1.0 }
        assertEquals(2, centre.size)
        val kitchen = 7 * ft
        assertTrue(centre.none { minOf(it.y0, it.y1) < pb.netY + kitchen && maxOf(it.y0, it.y1) > pb.netY - kitchen })
        assertEquals(pb.width / 2, (centre[0].x0 + centre[0].x1) / 2, 1e-12)
        for (r in pb.lines) {
            assertTrue(r.x0 >= 0 && r.x1 <= pb.width && r.y0 >= 0 && r.y1 <= pb.length + 1e-12)
        }
    }

    @Test
    fun singlesAndDoublesShareTheWholePickleballCourt() {
        val full = Bounds(0.0, pb.width, 0.0, pb.length)
        assertEquals(full, rallyBounds(Mode.SINGLES, pb))
        assertEquals(full, rallyBounds(Mode.DOUBLES, pb))
        // Outside the badminton singles line but inside a pickleball singles court.
        assertEquals(Verdict.OUT, classify(0.30, 3.0, Mode.SINGLES, Covariance2.ZERO).verdict)
        assertEquals(Verdict.IN, classify(0.30, 3.0, Mode.SINGLES, Covariance2.ZERO, sport = pb).verdict)
        assertEquals(Verdict.OUT, classify(3.0, 13.42, Mode.DOUBLES, Covariance2.ZERO, sport = pb).verdict)
    }

    @Test
    fun pickleballIsMarkedNotYetSupported() {
        assertFalse(pb.supported)
        assertEquals(LandingStyle.BOUNCES, pb.landing)
        assertTrue(pb.terminalVelocity > 2 * Sport.BADMINTON.terminalVelocity)
        assertTrue((pb.scoring(Mode.DOUBLES) as PickleballScoring).doubles)
        assertFalse((pb.scoring(Mode.SINGLES) as PickleballScoring).doubles)
        assertNull(MatchState(emptyList(), GameScore(0, 0), Team.A, true, null, null).serverNumber)
    }
}
