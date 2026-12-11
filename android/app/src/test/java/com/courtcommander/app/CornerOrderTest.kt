package com.courtcommander.app

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CornerOrderTest {
    private val nearLeft = Offset(0.1f, 0.9f)
    private val nearRight = Offset(0.9f, 0.92f)
    private val farRight = Offset(0.7f, 0.35f)
    private val farLeft = Offset(0.3f, 0.33f)

    @Test
    fun anyPlacementOrderGivesTheSameCourt() {
        val expected = listOf(nearLeft, nearRight, farRight, farLeft)
        // The order the Razr saved on court: 2 and 4 swapped, which turned the court sideways.
        assertEquals(expected, orderCourtCorners(listOf(nearLeft, farLeft, farRight, nearRight)))
        assertEquals(expected, orderCourtCorners(listOf(farRight, nearLeft, farLeft, nearRight)))
        assertEquals(expected, orderCourtCorners(expected))
    }

    @Test
    fun nearCornersOutOfViewGoOnAServiceLine() {
        // Seen from close behind the baseline: the near corners fall below and beside the picture.
        val outer = listOf(Offset(-0.45f, 1.6f), Offset(1.45f, 1.6f), Offset(0.66f, 0.30f), Offset(0.34f, 0.30f))
        val (line, circles) = circlesInView(outer)!!
        assert(line != com.courtcommander.court.NearLine.BASELINE)
        circles.forEach { assert(it.x in 0f..1f && it.y in 0f..1f) }
        // Back from those circles, the outer corners are where they were.
        outerFromCircles(circles, line).zip(outer).forEach { (a, b) ->
            assertEquals(b.x, a.x, 1e-3f)
            assertEquals(b.y, a.y, 1e-3f)
        }
    }

    @Test
    fun aCornerOnThePictureEdgeIsCaught() {
        assertEquals(3, cornerAtEdge(listOf(nearLeft, nearRight, farRight, Offset(1f, 0.99f))))
        assertEquals(0, cornerAtEdge(listOf(Offset(0f, 0.99f), nearRight, farRight, farLeft)))
        assertNull(cornerAtEdge(listOf(nearLeft, nearRight, farRight, farLeft)))
    }
}
