package com.courtcommander.capture

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SweepEmptyClipsTest {
    @Test
    fun removesOnlyEmptyClipsAndTheirFrameLogs() {
        val dir = Files.createTempDirectory("clips").toFile()
        File(dir, "shot-20261108-172449-30fps.mp4").writeBytes(ByteArray(0))
        File(dir, "shot-20261108-172449-30fps.frames.csv").writeText("")
        File(dir, "shot-20261108-172751-30fps.mp4").writeBytes(ByteArray(10))
        File(dir, "shot-20261108-172751-30fps.frames.csv").writeText("0,0")
        File(dir, "shot-20261108-172751-30fps.call.json").writeText("{}")
        // Not a clip of ours: left alone even though it is empty.
        File(dir, "notes.mp4").writeBytes(ByteArray(0))

        sweepEmptyClips(dir)

        assertEquals(
            listOf("notes.mp4", "shot-20261108-172751-30fps.call.json", "shot-20261108-172751-30fps.frames.csv", "shot-20261108-172751-30fps.mp4"),
            dir.list()!!.sorted(),
        )
        dir.deleteRecursively()
    }
}
