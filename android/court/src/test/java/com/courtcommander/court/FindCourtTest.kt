package com.courtcommander.court

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.util.zip.GZIPInputStream
import kotlin.math.hypot

/** Courts found with no help, on pictures from the Razr's 0.5x lens with the net post feet read off by eye. */
class FindCourtTest {
    private fun picture(name: String): PinCourt.Picture {
        val b = ByteArray(960 * 540)
        DataInputStream(GZIPInputStream(requireNotNull(javaClass.getResourceAsStream("/pincourt/$name.gray.gz")))).use { it.readFully(b) }
        return PinCourt.Picture(960, 540, b)
    }

    /** Left post foot, right post foot. The court next door shows on the right of every one. */
    private val feet = mapOf(
        "court_0747" to listOf(Pixel(300.0, 299.0), Pixel(655.0, 303.0)),
        "court_a" to listOf(Pixel(318.0, 300.0), Pixel(668.0, 305.0)),
        "court_b" to listOf(Pixel(301.0, 297.0), Pixel(656.0, 305.0)),
    )

    private fun feetOff(img: PinCourt.Picture, cam: PinCourt.Cam, real: List<Pixel>): Double {
        val got = PinCourt.posts(img, cam).map { it.first }
        return real.indices.maxOf { i -> got[i]?.let { hypot(it.u - real[i].u, it.v - real[i].v) } ?: 1e4 }
    }

    @Test
    fun `finds each court on its own, and Match far side then lays it on the paint`() {
        for ((name, real) in feet) {
            val img = picture(name)
            val cam = requireNotNull(PinCourt.findCourt(img)) { "$name: nothing found" }
            val found = PinCourt.judge(img, cam)
            assertTrue("$name post feet ${feetOff(img, cam, real)} px", feetOff(img, cam, real) < 12)
            assertTrue("$name on paint ${found.share}, slid off ${found.off}", found.share > 0.5 && found.share - found.off > 0.3)
            // As the screen does: the near lines held where the found court has them.
            val near = PinCourt.TRACE.flatMap { (seg, _) -> PinCourt.holdLine(img, cam, emptyList(), seg) }
            val m = PinCourt.matchFar(img, cam, near)
            assertTrue("$name matched ${PinCourt.judge(img, m).share}", PinCourt.judge(img, m).share >= found.share)
            assertTrue("$name matched post feet ${feetOff(img, m, real)} px", feetOff(img, m, real) < 12)
        }
    }

    @Test
    fun `a picture with no court finds none`() {
        val img = PinCourt.Picture(960, 540, ByteArray(960 * 540) { 60 })
        assertTrue(PinCourt.findCourt(img) == null)
    }
}
