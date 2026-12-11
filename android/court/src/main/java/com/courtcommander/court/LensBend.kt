package com.courtcommander.court

import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * How a lens bends straight lines, by one number: Fitzgibbon's division model (2001), about the
 * picture's centre, with radius measured in half-diagonals so the number means the same at any video
 * size and either way up. A straight point s and its bent picture point b satisfy s = b / (1 + k r²),
 * r being b's radius. Negative k is barrel bend, as wide and ultra-wide phone lenses have: lines away
 * from the centre bow outwards. 0 is a lens with no bend.
 *
 * The division model is used rather than the usual polynomial because a strong ultra-wide still
 * maps every straight point to exactly one picture point, out to the picture's corners and beyond,
 * where a one-term polynomial folds back on itself.
 */
object LensBend {
    /** Strongest barrel bend allowed: beyond a 0.5x phone lens. */
    const val MIN = -0.8
    /** Strongest pincushion bend allowed; phone lenses barely have any. */
    const val MAX = 0.3

    /** Straightens a picture point. */
    fun straighten(p: Pixel, k: Double, width: Int, height: Int): Pixel {
        if (k == 0.0) return p
        val cu = width / 2.0
        val cv = height / 2.0
        val r2 = 4 * ((p.u - cu) * (p.u - cu) + (p.v - cv) * (p.v - cv)) / (width.toDouble() * width + height.toDouble() * height)
        // A point bent past where barrel bend sends straight lines to infinity is far outside any picture.
        val s = 1 / maxOf(1 + k * r2, MIN_DENOMINATOR)
        return Pixel(cu + (p.u - cu) * s, cv + (p.v - cv) * s)
    }

    /** Where a straight point shows in the bent picture: the inverse of [straighten]. */
    fun bend(p: Pixel, k: Double, width: Int, height: Int): Pixel {
        if (k == 0.0) return p
        val cu = width / 2.0
        val cv = height / 2.0
        val s = scale((p.u - cu) / halfDiagonal(width, height), (p.v - cv) / halfDiagonal(width, height), k)
        return Pixel(cu + (p.u - cu) * s, cv + (p.v - cv) * s)
    }

    /**
     * Bent over straight radius for a straight point at (x, y) half-diagonals from the centre, for
     * inner loops that must not allocate. Solves k r_s r_b² - r_b + r_s = 0 in the form that stays
     * exact as k goes to 0.
     */
    fun scale(x: Double, y: Double, k: Double): Double {
        if (k == 0.0) return 1.0
        val r = hypot(x, y)
        if (r < 1e-12) return 1.0
        val disc = maxOf(1 - 4 * k * r * r, 0.0)
        return 2 / (1 + sqrt(disc))
    }

    fun halfDiagonal(width: Int, height: Int) = hypot(width.toDouble(), height.toDouble()) / 2

    private const val MIN_DENOMINATOR = 0.05
}
