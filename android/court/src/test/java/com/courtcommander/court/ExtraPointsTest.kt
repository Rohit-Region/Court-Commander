package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtraPointsTest {
    private val sport = Sport.BADMINTON
    private val cam = CameraPose.lookAt(Vec3(-2.1, -2.1, 1.6), Vec3(sport.width / 2, sport.length / 2, 0.0), 1920, 1080, 70.0)

    private fun seen(x: Double, y: Double) = cam.project(Vec3(x, y, 0.0))

    /** How far, in centimetres, a court from these corners puts points along every line, on average. */
    private fun lineErrorCm(corners: List<Pixel>): Double {
        val toFloor = homography(corners.map { it.u to it.v }, sport.outline)
        val checks = (0..10).flatMap { i -> listOf(sport.width * i / 10 to 0.0, sport.width * i / 10 to sport.length, 0.0 to sport.length * i / 10, sport.width to sport.length * i / 10) }
        return checks.sumOf { (x, y) ->
            val p = seen(x, y)
            val q = toFloor * Vec3(p.u, p.v, 1.0)
            kotlin.math.hypot(q.x / q.z - x, q.y / q.z - y)
        } / checks.size * 100
    }

    @Test
    fun extraPointsMakeACornerViewCourtMoreAccurate() {
        val rnd = java.util.Random(11)
        var fourOnly = 0.0
        var withExtras = 0.0
        val trials = 200
        repeat(trials) {
            fun tap(p: Pixel) = Pixel(p.u + rnd.nextGaussian() * 3, p.v + rnd.nextGaussian() * 3)
            val corners = sport.outline.map { (x, y) -> tap(seen(x, y)) }
            val extras = CourtPoints.serviceEnds().map { (x, y) -> tap(seen(x, y)) }.shuffled(rnd)
            fourOnly += lineErrorCm(corners)
            withExtras += lineErrorCm(CourtPoints.refitWithExtras(corners, extras).corners)
        }
        println("mean line error from a corner: 4 points %.1f cm, 8 points %.1f cm".format(fourOnly / trials, withExtras / trials))
        assertTrue(withExtras < 0.75 * fourOnly)
    }

    @Test
    fun anExtraPointOffItsSpotIsLeftOut() {
        val corners = sport.outline.map { (x, y) -> seen(x, y) }
        val extras = CourtPoints.serviceEnds().map { (x, y) -> seen(x, y) }.toMutableList()
        extras[2] = Pixel(extras[2].u + 150, extras[2].v - 120)
        val r = CourtPoints.refitWithExtras(corners, extras)
        assertEquals(listOf(2), r.leftOut)
        corners.zip(r.corners).forEach { (a, b) -> assertEquals(0.0, kotlin.math.hypot(a.u - b.u, a.v - b.v), 0.01) }
    }
}
