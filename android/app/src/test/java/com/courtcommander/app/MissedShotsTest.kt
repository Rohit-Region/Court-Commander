package com.courtcommander.app

import org.junit.Assert.assertEquals
import org.junit.Test

class MissedShotsTest {
    @Test
    fun shotsFollowingCloselyMissNothing() = assertEquals(0, missedShotsIn(listOf(0.0 to 0.9, 1.1 to 2.0, 2.3 to 3.1)))

    @Test
    fun aTwoSecondHoleHoldsTwoUnseenShots() = assertEquals(2, missedShotsIn(listOf(0.0 to 0.8, 3.0 to 3.9)))

    @Test
    fun overlappingFlightsCountNothingNegative() = assertEquals(0, missedShotsIn(listOf(0.0 to 1.5, 1.2 to 2.0)))
}
