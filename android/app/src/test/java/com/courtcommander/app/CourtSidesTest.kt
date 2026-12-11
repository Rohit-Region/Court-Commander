package com.courtcommander.app

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class CourtSidesTest {
    private val w = 1920
    private val h = 1080
    // Near corners out of the picture below, far corners in it: as filmed from close behind the baseline.
    private val outer = listOf(Offset(-0.2f, 1.3f), Offset(1.2f, 1.3f), Offset(0.7f, 0.3f), Offset(0.3f, 0.3f))

    @Test
    fun onlySidesThatShowGetAHandle() {
        val handles = sideHandles(outer, 0.0, w, h)
        // The near baseline runs wholly below the picture; the other three cross it.
        assertEquals(listOf(1, 2, 3), handles.map { it.side })
        handles.forEach { assertTrue(it.at.x in 0f..1f && it.at.y in 0f..1f) }
    }

    @Test
    fun draggingASideMovesBothItsCornersEvenOneOutOfView() {
        val right = sideHandles(outer, 0.0, w, h).first { it.side == 1 }
        val moved = moveSide(outer, 1, right.at, Offset(0.05f, 0f), 0.0, w, h)
        // Corners 1 (out of view) and 2 moved; 0 and 3 did not.
        assertTrue(moved[1] != outer[1] && moved[2] != outer[2])
        assertEquals(outer[0], moved[0])
        assertEquals(outer[3], moved[3])
        // The side kept its direction: both corners moved by the same step.
        assertEquals((moved[1] - outer[1]).x, (moved[2] - outer[2]).x, 1e-4f)
        assertEquals((moved[1] - outer[1]).y, (moved[2] - outer[2]).y, 1e-4f)
    }

    @Test
    fun aDragAlongTheSideLeavesItWhereItIs() {
        val right = sideHandles(outer, 0.0, w, h).first { it.side == 1 }
        val along = right.along.let { Offset(it.x / w, it.y / h) * 3f }
        val moved = moveSide(outer, 1, right.at, along, 0.0, w, h)
        for (i in 0 until 4) assertTrue(abs(moved[i].x - outer[i].x) < 1e-3f && abs(moved[i].y - outer[i].y) < 1e-3f)
    }

    @Test
    fun aBentSideStaysOnItsHandleAfterTheDrag() {
        val bend = -0.3
        val left = sideHandles(outer, bend, w, h).first { it.side == 3 }
        val step = Offset(-0.03f, 0.01f)
        val moved = moveSide(outer, 3, left.at, step, bend, w, h)
        // The dragged point, moved square to the side, lies on the new side: its handle is still on the line.
        val after = sideHandles(moved, bend, w, h).first { it.side == 3 }
        assertTrue(after.at.x < left.at.x)
    }
}
