package com.courtcommander.app

import com.courtcommander.court.ShuttleTrack
import org.junit.Assert.assertEquals
import org.junit.Test

class OwnShotsTest {
    private fun shot(vararg frames: Int) = ShuttleTrack(frames, DoubleArray(frames.size) { it * 10.0 }, DoubleArray(frames.size), 240.0)

    @Test
    fun shotsFromTheBorrowedLeadInAreLeftToTheClipBefore() {
        val own = ownShots(listOf(shot(10, 11, 12), shot(130, 131), shot(119, 120, 121)), borrowed = 120)
        assertEquals(1, own.size)
        assertEquals(listOf(10, 11), own[0].frames.toList())
        assertEquals(10.0, own[0].u[1], 1e-9)
    }

    @Test
    fun withNothingBorrowedEveryShotIsKeptAsItIs() {
        val own = ownShots(listOf(shot(0, 1, 2)), borrowed = 0)
        assertEquals(listOf(0, 1, 2), own.single().frames.toList())
    }

    @Test
    fun aFlightAcrossACutIsToldOnceWholeByThePieceItLandsIn() {
        // Two 240-frame pieces at 30 fps; the second borrows the first's last 60. A lob from frame 210
        // lands at frame 245 of the video: 35 combined frames past the cut in the second piece's numbering.
        val touch = 4
        val lobInFirst = shot(210, 220, 238) // last seen two frames before the cut: still in the air there
        val earlierInFirst = shot(100, 120) // over before the cut
        val first = ownShots(listOf(earlierInFirst, lobInFirst), borrowed = 0, owner = ShotOwner.ENDS_HERE_MORE_TO_COME, combinedFrames = 240, touch = touch)
        assertEquals(listOf(100), first.map { it.frames.first() })

        val lobInSecond = shot(30, 40, 65) // 30 = frame 210 of the first piece
        val tailOfEarlier = shot(0, 10) // a flight that ended inside the borrowed frames
        val second = ownShots(listOf(tailOfEarlier, lobInSecond), borrowed = 60, owner = ShotOwner.ENDS_HERE, combinedFrames = 300, touch = touch)
        assertEquals(1, second.size)
        assertEquals(listOf(-30, -20, 5), second[0].frames.toList())
    }

    @Test
    fun theFirstPieceKeepsEveryShotEndingInIt() {
        val own = ownShots(listOf(shot(0, 5), shot(50, 60)), borrowed = 0, owner = ShotOwner.ENDS_HERE)
        assertEquals(2, own.size)
    }
}
