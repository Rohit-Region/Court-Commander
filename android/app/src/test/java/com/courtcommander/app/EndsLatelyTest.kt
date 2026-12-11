package com.courtcommander.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EndsLatelyTest {
    @Test
    fun noRallyEverClosedMeansCheckEveryPiece() = assertFalse(endsLately(null, 600_000))

    @Test
    fun aRallyClosedHalfAMinuteAgoIsTrusted() = assertTrue(endsLately(570_000, 600_000))

    /** One rally closed, then a minute of play with none (9 Dec replay): its silence no longer skips pieces. */
    @Test
    fun aMinuteWithoutAClosedRallyIsNotTrusted() = assertFalse(endsLately(540_000, 600_000))

    @Test
    fun threeMinutesWithoutAClosedRallyIsNotTrusted() = assertFalse(endsLately(420_000, 600_000))
}
