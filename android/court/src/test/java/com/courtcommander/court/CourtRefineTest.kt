package com.courtcommander.court

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.util.zip.GZIPInputStream
import kotlin.math.abs

/** Golden cases from tools/golden_refine.py: Python's refine_corners on perturbed taps. */
class CourtRefineTest {
    private class Case(
        val name: String,
        val background: String,
        val width: Int,
        val height: Int,
        val pythonSeconds: Double,
        val tapped: List<Pixel>,
        val python: List<Pixel>,
        val truth: List<Pixel>,
    )

    private fun resource(name: String) =
        requireNotNull(javaClass.getResourceAsStream("/refine/$name")) { "Missing fixture $name; run tools/golden_refine.py" }

    private val cases: List<Case> by lazy {
        resource("cases.txt").bufferedReader().readLines().filter { it.isNotBlank() }.map { line ->
            val f = line.trim().split(Regex("\\s+"))
            val nums = f.drop(5).map { it.toDouble() }
            fun corners(k: Int) = (0 until 4).map { Pixel(nums[8 * k + 2 * it], nums[8 * k + 2 * it + 1]) }
            Case(f[0], f[1], f[2].toInt(), f[3].toInt(), f[4].toDouble(), corners(0), corners(1), corners(2))
        }
    }

    private val backgrounds = mutableMapOf<String, ByteArray>()

    private fun background(c: Case) = backgrounds.getOrPut(c.background) {
        ByteArray(c.width * c.height).also { b -> DataInputStream(GZIPInputStream(resource("${c.background}.gray.gz"))).use { it.readFully(b) } }
    }

    private fun maxError(a: List<Pixel>, b: List<Pixel>) = a.indices.maxOf { maxOf(abs(a[it].u - b[it].u), abs(a[it].v - b[it].v)) }

    @Test
    fun refinedCornersMatchPython() {
        assertEquals(10, cases.size)
        // One untimed run so the timings below are of compiled code.
        cases.first().let { CourtRefine.refineCorners(it.width, it.height, background(it), it.tapped) }
        for (c in cases) {
            val t0 = System.nanoTime()
            val refined = CourtRefine.refineCorners(c.width, c.height, background(c), c.tapped)
            val seconds = (System.nanoTime() - t0) / 1e9
            val vsPython = maxError(refined, c.python)
            val vsTruth = maxError(refined, c.truth)
            val pythonVsTruth = maxError(c.python, c.truth)
            println(
                "%-12s tap %.2f px  python-truth %.3f  kotlin-python %.4f  kotlin-truth %.3f  kotlin %.2f s  python %.2f s"
                    .format(c.name, maxError(c.tapped, c.truth), pythonVsTruth, vsPython, vsTruth, seconds, c.pythonSeconds),
            )
            assertTrue("${c.name}: ${"%.4f".format(vsPython)} px from Python", vsPython < 0.3)
            if (pythonVsTruth < 0.5) assertTrue("${c.name}: ${"%.4f".format(vsTruth)} px from truth", vsTruth < 0.5)
        }
    }

    @Test
    fun failedAlignmentKeepsTheTaps() {
        val c = cases.first()
        val flat = ByteArray(c.width * c.height) { 90 }
        assertEquals(c.tapped, CourtRefine.refineCorners(c.width, c.height, flat, c.tapped))
    }

    @Test
    fun blurKernelsMatchOpenCv() {
        // Impulse responses of cv2.GaussianBlur on 8-bit images, times 256.
        assertArrayEquals(intArrayOf(1, 3, 6, 12, 20, 30, 36, 40, 36, 30, 20, 12, 6, 3, 1), CourtRefine.fixedPointKernel(15))
        assertArrayEquals(intArrayOf(8, 28, 56, 72, 56, 28, 8), CourtRefine.fixedPointKernel(7))
        assertArrayEquals(intArrayOf(64, 128, 64), CourtRefine.fixedPointKernel(3))
    }
}
