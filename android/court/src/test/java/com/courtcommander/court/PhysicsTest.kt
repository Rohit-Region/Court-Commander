package com.courtcommander.court

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.exp

/** Reference numbers come from courtcmd/physics.py on the same launches (see GoldenFlights.kt). */
class PhysicsTest {
    private fun assertVec(expected: DoubleArray, at: Int, actual: Vec3, tol: Double) {
        assertEquals("x", expected[at], actual.x, tol)
        assertEquals("y", expected[at + 1], actual.y, tol)
        assertEquals("z", expected[at + 2], actual.z, tol)
    }

    @Test
    fun simulateMatchesPython() {
        for (g in Golden.physics) {
            val fine = Physics.simulate(g.p0, g.v0, g.times, g.vt)
            val coarse = Physics.simulate(g.p0, g.v0, g.times, g.vt, substeps = 2)
            for (i in g.times.indices) {
                assertVec(g.positions, 3 * i, fine[i].position, 1e-9)
                assertVec(g.velocities, 3 * i, fine[i].velocity, 1e-9)
                assertVec(g.positionsSubsteps2, 3 * i, coarse[i].position, 1e-9)
            }
        }
    }

    @Test
    fun floorContactMatchesPython() {
        for (g in Golden.physics) {
            val c = checkNotNull(Physics.floorContact(g.p0, g.v0, g.vt))
            assertEquals(g.contactTime, c.timeS, 1e-9)
            assertEquals(0.0, c.position.z, 1e-9)
            assertVec(doubleArrayOf(g.contactPosition.x, g.contactPosition.y, g.contactPosition.z), 0, c.position, 1e-9)
            assertVec(doubleArrayOf(g.contactVelocity.x, g.contactVelocity.y, g.contactVelocity.z), 0, c.velocity, 1e-9)
        }
    }

    @Test
    fun fallsAtTerminalVelocity() {
        val v = Physics.simulate(Vec3(0.0, 0.0, 50.0), Vec3(0.0, 0.0, 0.0), doubleArrayOf(5.0)).single().velocity
        assertEquals(Physics.DEFAULT_VT, v.norm(), Physics.DEFAULT_VT * 1e-3)
    }

    @Test
    fun speedDecaysExponentiallyWithDistance() {
        // Horizontal flight over a short distance: gravity is negligible next to drag.
        val v0 = 150.0
        val times = DoubleArray(50) { 0.02 * it / 49 }
        val end = Physics.simulate(Vec3(0.0, 0.0, 10.0), Vec3(v0, 0.0, 0.0), times).last()
        val x = end.position.x
        assertEquals(v0 * exp(-Physics.dragK() * x), end.velocity.norm(), 0.01 * end.velocity.norm())
        assertEquals(v0, Physics.speedAtRacket(end.velocity.norm(), x), 0.01 * v0)
    }

    @Test
    fun floorContactMatchesSimulation() {
        val p0 = Vec3(3.0, 10.0, 2.5)
        val v0 = Vec3(0.0, -30.0, -5.0)
        val c = Physics.floorContact(p0, v0)!!
        val sim = Physics.simulate(p0, v0, doubleArrayOf(c.timeS)).single().position
        assertEquals(c.position.x, sim.x, 1e-4)
        assertEquals(c.position.y, sim.y, 1e-4)
        assertEquals(c.position.z, sim.z, 1e-4)
    }
}
