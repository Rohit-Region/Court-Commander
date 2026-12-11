package com.courtcommander.court

import kotlin.math.sqrt

/**
 * A hall's look in a few numbers, from the empty-court picture: walls, windows, lines and light,
 * shrunk to a small grid and evened out for brightness. Two prints from the same hall and roughly the
 * same camera spot match closely; another hall, or the same hall seen from the other end, does not.
 * Used to keep what was learned in each hall apart, without anyone choosing the hall.
 */
object HallPrint {
    const val COLS = 16
    const val ROWS = 9

    /** Prints this alike or more are the same hall. */
    const val SAME_HALL = 0.6

    fun of(background: GrayFrame): DoubleArray {
        val out = DoubleArray(COLS * ROWS)
        val cw = background.width / COLS
        val ch = background.height / ROWS
        for (r in 0 until ROWS) for (c in 0 until COLS) {
            var s = 0L
            for (y in r * ch until (r + 1) * ch step 2) for (x in c * cw until (c + 1) * cw step 2) s += background[x, y]
            out[r * COLS + c] = s.toDouble()
        }
        // Brightness and contrast evened out, so a hall with its lights a little dimmer is still the same hall.
        val mean = out.average()
        val sd = sqrt(out.sumOf { (it - mean) * (it - mean) } / out.size).coerceAtLeast(1e-9)
        return DoubleArray(out.size) { (out[it] - mean) / sd }
    }

    /** Correlation of two prints, -1 to 1. */
    fun likeness(a: DoubleArray, b: DoubleArray): Double {
        if (a.size != b.size) return 0.0
        return a.indices.sumOf { a[it] * b[it] } / a.size
    }
}
