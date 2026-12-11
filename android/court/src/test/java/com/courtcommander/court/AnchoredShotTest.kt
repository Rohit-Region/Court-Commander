package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import kotlin.random.Random

class AnchoredShotTest {
    private val sport = Sport.BADMINTON
    // Behind the near baseline at tripod height, as on court: 1280 px across like the preview copy.
    private val cam = CameraPose.lookAt(Vec3(3.05, -4.0, 1.7), Vec3(3.05, 7.0, 0.5), 1280, 720, hfovDeg = 70.0)

    /** A shot from [hit] at [velocity], seen by [cam] at [fps] from [delayS] after the hit, with pixel noise. */
    private fun filmed(hit: Vec3, velocity: Vec3, fps: Double = 30.0, delayS: Double = 0.017, frames: Int = 8, noisePx: Double = 0.8): ShuttleTrack {
        val rnd = Random(7)
        val times = DoubleArray(frames) { delayS + it / fps }
        val path = Physics.simulate(hit, velocity, times)
        val px = path.map { cam.project(it.position) }
        return ShuttleTrack(IntArray(frames) { 100 + it }, DoubleArray(frames) { px[it].u + rnd.nextDouble(-noisePx, noisePx) },
            DoubleArray(frames) { px[it].v + rnd.nextDouble(-noisePx, noisePx) }, fps)
    }

    private fun velocity(kmh: Double, deg: Double, towardsX: Double, towardsY: Double, from: Vec3): Vec3 {
        val dir = Vec3(towardsX - from.x, towardsY - from.y, 0.0).normalized()
        val s = kmh / 3.6
        val r = Math.toRadians(deg)
        return Vec3(dir.x * s * Math.cos(r), dir.y * s * Math.cos(r), s * Math.sin(r))
    }

    @Test
    fun aNearSmashGetsItsSpeedBackFromSixBlurredSightings() {
        val hit = Vec3(2.0, 3.0, 2.7)
        val v = velocity(280.0, -12.0, 4.0, 10.5, hit)
        val shot = AnchoredShot.fit(filmed(hit, v, frames = 6), cam, hit)
        assertNotNull(shot)
        assertEquals(280.0, shot!!.speedKmh, 280.0 * 0.12)
        assertEquals(-12.0, shot.launchDeg, 4.0)
        assertEquals(ShotKind.SMASH, AnchoredShot.kind(shot))
    }

    @Test
    fun aLiftFromTheNetIsNamed() {
        val hit = Vec3(4.5, 5.0, 0.8)
        val v = velocity(110.0, 50.0, 2.0, 12.5, hit)
        val shot = AnchoredShot.fit(filmed(hit, v, frames = 10), cam, hit)!!
        assertEquals(110.0, shot.speedKmh, 110.0 * 0.15)
        assertEquals(ShotKind.LIFT, AnchoredShot.kind(shot))
    }

    @Test
    fun aFarClearIsMeasuredAndNamedTurnedRound() {
        val hit = Vec3(3.5, 11.5, 2.6)
        val v = velocity(150.0, 25.0, 3.0, 1.0, hit)
        val shot = AnchoredShot.fit(filmed(hit, v, frames = 10, noisePx = 0.5), cam, hit)!!
        assertEquals(150.0, shot.speedKmh, 150.0 * 0.2)
        assertEquals(ShotKind.CLEAR, AnchoredShot.kind(shot))
    }

    @Test
    fun theHitPointIsOnTheLineAboveTheFeetAtTheWristsHeight() {
        val wrist = cam.project(Vec3(2.0, 3.0, 2.1))
        val hit = AnchoredShot.hitPoint(cam, 2.0 to 3.0, wrist, overhead = true)!!
        assertEquals(2.0, hit.x, 1e-9)
        assertEquals(2.1 + 0.45, hit.z, 0.05)
    }
}
