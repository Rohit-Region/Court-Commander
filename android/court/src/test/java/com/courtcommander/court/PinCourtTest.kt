package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.util.zip.GZIPInputStream
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * The empty court filmed at 07:47 on 24 Nov 2026 with the Razr's 0.5x lens, 960 x 540. The post
 * feet and tops and the near corners were read off the picture by eye.
 */
class PinCourtTest {
    private val img: PinCourt.Picture by lazy {
        val b = ByteArray(960 * 540)
        DataInputStream(GZIPInputStream(requireNotNull(javaClass.getResourceAsStream("/pincourt/court_0747.gray.gz")))).use { it.readFully(b) }
        PinCourt.Picture(960, 540, b)
    }
    private val realPosts = listOf(Pixel(300.0, 210.0), Pixel(300.0, 299.0), Pixel(657.0, 218.0), Pixel(655.0, 303.0))

    private fun crossing(x: Double, y: Double) = PinCourt.CROSSINGS.indexOfFirst { it.first == x && it.second == y }
    private val nearPins = listOf(
        PinCourt.Pin(Pixel(97.0, 448.0), crossing(0.0, 0.76)),
        PinCourt.Pin(Pixel(860.0, 447.0), crossing(5.64, 0.76)),
        PinCourt.Pin(Pixel(702.0, 334.0), crossing(6.1, 4.72)),
        PinCourt.Pin(Pixel(250.0, 330.0), crossing(0.0, 4.72)),
    )

    private fun postsOffPx(p: PinCourt.Cam): Double {
        val q = PinCourt.posts(img, p)
        val got = listOf(q[0].second, q[0].first, q[1].second, q[1].first)
        return sqrt(got.indices.sumOf { i -> got[i]?.let { (it.u - realPosts[i].u).let { d -> d * d } + (it.v - realPosts[i].v).let { d -> d * d } } ?: 1e4 } / 4)
    }

    private fun worstPinPx(p: PinCourt.Cam) = nearPins.maxOf { pin ->
        val c = PinCourt.CROSSINGS[pin.crossing]
        val r = PinCourt.project(img, p, c.first, c.second)!!
        hypot(r.u - pin.at.u, r.v - pin.at.v)
    }

    @Test
    fun `near corners with the measured lens put the far posts close`() {
        val p = PinCourt.fromPins(img, PinCourt.startPose(img), nearPins, thorough = true).first
        assertTrue("posts ${postsOffPx(p)}", postsOffPx(p) < 11)
        assertTrue("share ${PinCourt.judge(img, p).share}", PinCourt.judge(img, p).share > 0.40)
    }

    @Test
    fun `matching the far side lays it on the paint and leaves the pins`() {
        val p = PinCourt.fromPins(img, PinCourt.startPose(img), nearPins, thorough = true).first
        val before = PinCourt.judge(img, p).share
        val m = PinCourt.matchFar(img, p, nearPins)
        val after = PinCourt.judge(img, m)
        assertTrue("on paint $before -> ${after.share}", after.share > before + 0.08)
        assertTrue("far side real, not slid: ${after.share} vs ${after.off}", after.share - after.off > 0.3)
        assertTrue("posts ${postsOffPx(m)}", postsOffPx(m) < 9)
        assertTrue("pins moved ${worstPinPx(m)}", worstPinPx(m) <= worstPinPx(p) + 2.5)
    }

    @Test
    fun `the app court drawn from the saved corners matches the fitted one`() {
        val p = PinCourt.matchFar(img, PinCourt.fromPins(img, PinCourt.startPose(img), nearPins, thorough = true).first, nearPins)
        val app = PinCourt.toApp(img, p, 1920, 1080)
        val cam = CameraPose.fromCorners(app.corners, 1920, 1080, null, app.postTops, app.bend)
        var sum = 0.0
        var n = 0
        for (s in PinCourt.SEGS) for (i in 0..20) {
            val t = i / 20.0
            val x = s[0] + (s[2] - s[0]) * t
            val y = s[1] + (s[3] - s[1]) * t
            val a = PinCourt.project(img, p, x, y) ?: continue
            if (a.u !in 0.0..960.0 || a.v !in 0.0..540.0) continue
            val b = cam.project(Vec3(x, y, 0.0))
            sum += hypot(a.u * 2 - b.u, a.v * 2 - b.v)
            n++
        }
        println("app court: bend ${app.bend} posts ${app.postTops != null} mean ${app.meanPx} measured ${sum / n}")
        assertEquals(app.meanPx, sum / n, 0.5)
        assertTrue("mean ${sum / n} px at 1920", sum / n < 8)
        assertTrue(app.bend < -0.1)
    }

    @Test
    fun `projection round trips through the lens`() {
        val q = img.undistort(800.0, 100.0, -0.28, 5.0, -3.0, 0.04)
        val back = img.distort(q.u, q.v, -0.28, 5.0, -3.0, 0.04)!!
        assertEquals(800.0, back.u, 1e-6)
        assertEquals(100.0, back.v, 1e-6)
    }

    @Test
    fun `four traced lines place the court on the paint`() {
        // The court the near corners and Match far side give, as the lines a finger follows.
        val truth = PinCourt.matchFar(img, PinCourt.fromPins(img, PinCourt.startPose(img), nearPins, thorough = true).first, nearPins)
        val wobble = java.util.Random(7)
        val pins = PinCourt.TRACE.flatMap { (seg, _) ->
            val s = PinCourt.SEGS[seg]
            val across = s[1] == s[3]
            val stroke = (0..30).mapNotNull { k ->
                val t = if (across) 0.08 + 0.84 * k / 30 else 0.02 + 0.4 * k / 30
                PinCourt.project(img, truth, s[0] + (s[2] - s[0]) * t, s[1] + (s[3] - s[1]) * t)
                    ?.let { Pixel(it.u + wobble.nextGaussian() * 2, it.v + wobble.nextGaussian() * 2) }
                    ?.takeIf { it.u in 0.0..960.0 && it.v in 0.0..540.0 }
            }
            PinCourt.tracedPins(seg, stroke)
        }
        val matched = PinCourt.fromTrace(img, pins)
        val share = PinCourt.judge(img, matched).share
        assertTrue("on paint $share", share > 0.5)
        assertTrue("posts ${postsOffPx(matched)}", postsOffPx(matched) < 12)
    }

    @Test
    fun `a stroke drawn either way round holds the same points`() {
        val stroke = (0..20).map { Pixel(100.0 + 30 * it, 450.0) }
        val one = PinCourt.tracedPins(5, stroke)
        val other = PinCourt.tracedPins(5, stroke.reversed())
        assertEquals(one, other)
    }

    @Test
    fun `dragging a sideline onto its paint moves the court there`() {
        // The court from the near corners, its right sideline then pulled 25 px off its paint and
        // dragged back, a few pixels a step as a finger moves, refitted at each step as the screen does.
        val truth = PinCourt.matchFar(img, PinCourt.fromPins(img, PinCourt.startPose(img), nearPins, thorough = true).first, nearPins)
        val lens = PinCourt.lensOf(img, truth)
        // A placed court holds its sidelines past the net too, as the screen does: the far half was matched to its paint.
        var pins = PinCourt.TRACE.flatMap { (seg, _) -> PinCourt.holdLine(img, truth, emptyList(), seg) } +
            listOf(0, 3).flatMap { PinCourt.holdLine(img, truth, emptyList(), it, far = true) }
        var cam = truth
        fun drag(by: Double) {
            repeat(5) {
                pins = PinCourt.moveLine(img, cam, pins, 3, by / 5, 0.0)
                cam = PinCourt.fromPins(img, cam, pins, lens = lens).first
            }
            cam = PinCourt.fromPins(img, cam, pins, thorough = true, lens = lens).first
        }
        drag(25.0)
        val worse = PinCourt.judge(img, cam).share
        drag(-25.0)
        val better = PinCourt.judge(img, cam).share
        val start = PinCourt.judge(img, truth).share
        assertTrue("dragged off $worse, back $better, started $start", better > worse && better > start - 0.03)
        val fixed = cam
        // Nothing but the right sideline was touched: the left one stays where it was held.
        val left = PinCourt.holdLine(img, truth, emptyList(), 0).first()
        val leftNow = PinCourt.project(img, fixed, PinCourt.midPoint(left.along()).first, PinCourt.midPoint(left.along()).second)!!
        assertTrue(hypot(leftNow.u - left.at.u, leftNow.v - left.at.v) < 4)
    }

    @Test
    fun `a dragged sideline lets go of the corners pinned on it`() {
        val p = PinCourt.fromPins(img, PinCourt.startPose(img), nearPins, thorough = true).first
        val moved = PinCourt.moveLine(img, p, nearPins, 3, 10.0, 0.0)
        val corners = moved.filter { !it.onLine }.map { PinCourt.CROSSINGS[it.crossing] }
        assertTrue(corners.toString(), corners.none { it.first == PinCourt.W })
        assertTrue(corners.toString(), corners.any { it.first == 0.0 })
    }

    @Test
    fun `a sideline's near half moves without its far half`() {
        val p = PinCourt.matchFar(img, PinCourt.fromPins(img, PinCourt.startPose(img), nearPins, thorough = true).first, nearPins)
        val near = PinCourt.holdLine(img, p, emptyList(), 0)
        val far = PinCourt.holdLine(img, p, near, 0, far = true)
        assertTrue(near.all { it.along().t < 0.5 } && far.all { it.along().t > 0.5 })
        val moved = PinCourt.moveLine(img, p, near + far, 0, 8.0, 0.0)
        assertEquals(far, moved.filter { it.along().t > 0.5 })
        assertTrue(moved.filter { it.along().t < 0.5 }.zip(near).all { (a, b) -> a.at.u == b.at.u + 8.0 })
    }

    @Test
    fun `a corner dropped near its crossing jumps onto it`() {
        // Judged against where the court found from the paint puts each corner: the eye readings above
        // differ from it by up to 9 px on the far corners, too loose to judge a few pixels by.
        val found = requireNotNull(PinCourt.findCourt(img))
        for ((x, y) in PinCourt.BOX) {
            val at = PinCourt.project(img, found, x, y)!!
            val drop = Pixel(at.u + 9, at.v - 7)
            val got = PinCourt.magnetise(img, drop)
            assertTrue("$at: dropped at $drop -> $got", hypot(got.u - at.u, got.v - at.v) < 7)
        }
    }

    @Test
    fun `four taps on the net posts place the court`() {
        val p = PinCourt.fromPosts(img, realPosts)
        assertTrue("posts ${postsOffPx(p)}", postsOffPx(p) < 11)
        assertTrue("share ${PinCourt.judge(img, p).share}", PinCourt.judge(img, p).share > 0.40)
    }

    @Test
    fun `two players on the near corners place the court`() {
        val m = PinCourt.matchFar(img, PinCourt.fromPins(img, PinCourt.startPose(img), nearPins, thorough = true).first, nearPins)
        val left = PinCourt.project(img, m, 0.0, 0.76)!!
        val right = PinCourt.project(img, m, PinCourt.W, 0.76)!!
        val (p, _) = PinCourt.fromFeet(img, left, right)
        assertTrue("share ${PinCourt.judge(img, p).share}", PinCourt.judge(img, p).share > 0.40)
        assertTrue("posts ${postsOffPx(p)}", postsOffPx(p) < 15)
    }
}
