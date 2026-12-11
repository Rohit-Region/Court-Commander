package com.courtcommander.app

import org.junit.Assert.assertEquals
import org.junit.Test

class VideoImportTest {
    @Test
    fun piecesStartOnKeyFramesOnceLongEnough() {
        val clock = PieceClock(8_000_000)
        // Frames before the first key frame cannot be decoded alone, so they are dropped.
        assertEquals(PieceClock.Step.SKIP, clock.next(0, sync = false))
        assertEquals(PieceClock.Step.NEW, clock.next(33_000, sync = true))
        assertEquals(PieceClock.Step.SAME, clock.next(4_000_000, sync = true))
        // Long enough, but not a key frame: the piece runs on until one comes.
        assertEquals(PieceClock.Step.SAME, clock.next(8_100_000, sync = false))
        assertEquals(PieceClock.Step.NEW, clock.next(9_033_000, sync = true))
        assertEquals(PieceClock.Step.SAME, clock.next(16_000_000, sync = true))
    }

    @Test
    fun uprightTapsMapBackToStoredPixels() {
        // A 1920x1080 frame stored sideways and shown as portrait: the upright top left is the stored bottom left.
        assertEquals(com.courtcommander.court.Pixel(0.0, 1080.0), displayToBuffer(0f, 0f, 1920, 1080, 90))
        assertEquals(com.courtcommander.court.Pixel(1920.0, 0.0), displayToBuffer(1f, 1f, 1920, 1080, 90))
        assertEquals(com.courtcommander.court.Pixel(1920.0, 1080.0), displayToBuffer(0f, 0f, 1920, 1080, 180))
        assertEquals(com.courtcommander.court.Pixel(1920.0, 0.0), displayToBuffer(0f, 0f, 1920, 1080, 270))
        assertEquals(com.courtcommander.court.Pixel(960.0, 270.0), displayToBuffer(0.5f, 0.25f, 1920, 1080, 0))
    }

    @Test
    fun foundCornersMapBackToTheUprightPicture() {
        // Every turn: stored pixel to upright fraction and back lands where it started.
        for (rotation in listOf(0, 90, 180, 270)) for ((x, y) in listOf(0.1f to 0.2f, 0.7f to 0.9f)) {
            val p = displayToBuffer(x, y, 1920, 1080, rotation)
            val back = bufferToDisplay(p, 1920, 1080, rotation)
            assertEquals(x, back.x, 1e-4f)
            assertEquals(y, back.y, 1e-4f)
        }
    }

    @Test
    fun filmingRateRoundsToTheUsualOnes() {
        assertEquals(30, nearestFps(29.97))
        assertEquals(60, nearestFps(59.94))
        assertEquals(240, nearestFps(230.0))
        assertEquals(120, nearestFps(119.0))
    }

    @Test
    fun pieceNamesGiveTheirStartInTheVideo() {
        assertEquals(192, pieceStartSeconds("p025-t192-240fps.mp4"))
        assertEquals(null, pieceStartSeconds("shot-20261106-111705-240fps.mp4"))
    }
}
