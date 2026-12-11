package com.courtcommander.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class MatchFootageTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun segment(clips: File, name: String, bytes: Int = 10): SavedRally {
        val video = File(clips, "$name.mp4").apply { writeBytes(ByteArray(bytes)) }
        File(clips, "$name.court.json").writeText("{}")
        File(clips, "$name.phonecall.json").writeText("{}")
        return SavedRally(video)
    }

    @Test
    fun keepsTheMatchInFilmingOrderAndNumbersTheRallies() {
        val clips = tmp.newFolder("Movies")
        val match = File(clips, "match")
        MatchFootage.keepIn(match, segment(clips, "a"), called = false, minFreeBytes = 0)
        MatchFootage.keepIn(match, segment(clips, "b"), called = true, minFreeBytes = 0)
        MatchFootage.keepIn(match, segment(clips, "c"), called = false, minFreeBytes = 0)
        MatchFootage.keepIn(match, segment(clips, "d"), called = true, minFreeBytes = 0)

        val m = MatchFootage.loadFrom(match)!!
        assertEquals(listOf("a", "b", "c", "d"), m.pieces.map { it.video.nameWithoutExtension })
        assertEquals(listOf(null, 1, null, 2), m.pieces.map { it.rally })
        // Rally clips stay where History lists them; the rest move out of its way with their sidecars gone.
        assertEquals(clips, m.pieces[1].video.parentFile)
        assertEquals(match, m.pieces[0].video.parentFile)
        assertFalse(File(clips, "a.mp4").exists())
        assertFalse(File(clips, "a.court.json").exists())
        assertTrue(File(clips, "b.court.json").exists())
        assertFalse(m.capped)
    }

    @Test
    fun pastTheCapOnlyRalliesAreKept() {
        val clips = tmp.newFolder("Movies")
        val match = File(clips, "match")
        MatchFootage.keepIn(match, segment(clips, "a", 60), called = false, capBytes = 100, minFreeBytes = 0)
        MatchFootage.keepIn(match, segment(clips, "b", 60), called = false, capBytes = 100, minFreeBytes = 0)
        MatchFootage.keepIn(match, segment(clips, "c", 60), called = true, capBytes = 100, minFreeBytes = 0)

        val m = MatchFootage.loadFrom(match)!!
        assertEquals(listOf("a", "c"), m.pieces.map { it.video.nameWithoutExtension })
        assertTrue(m.capped)
        assertFalse(File(clips, "b.mp4").exists())
    }

    @Test
    fun aDeletedRallyClipLeavesAGapNotABrokenPart() {
        val clips = tmp.newFolder("Movies")
        val match = File(clips, "match")
        MatchFootage.keepIn(match, segment(clips, "a"), called = true, minFreeBytes = 0)
        File(clips, "a.mp4").delete()
        assertNull(MatchFootage.loadFrom(match))
    }
}
