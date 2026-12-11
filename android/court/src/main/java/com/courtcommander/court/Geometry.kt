package com.courtcommander.court

import kotlin.math.abs
import kotlin.math.sqrt

/** A point or direction in court metres (see [Court] for the frame). */
data class Vec3(val x: Double, val y: Double, val z: Double) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Double) = Vec3(x * s, y * s, z * s)
    operator fun unaryMinus() = Vec3(-x, -y, -z)
    infix fun dot(o: Vec3) = x * o.x + y * o.y + z * o.z
    infix fun cross(o: Vec3) = Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    fun norm() = sqrt(this dot this)
    fun normalized() = this * (1.0 / norm())
}

/** A 3x3 matrix, row-major. */
internal class Mat3(val m: DoubleArray) {
    init {
        require(m.size == 9)
    }

    operator fun get(r: Int, c: Int) = m[3 * r + c]

    fun row(r: Int) = Vec3(m[3 * r], m[3 * r + 1], m[3 * r + 2])

    fun col(c: Int) = Vec3(m[c], m[3 + c], m[6 + c])

    operator fun times(v: Vec3) = Vec3(row(0) dot v, row(1) dot v, row(2) dot v)

    operator fun times(o: Mat3) = Mat3(DoubleArray(9) { i -> row(i / 3) dot o.col(i % 3) })

    operator fun plus(o: Mat3) = Mat3(DoubleArray(9) { m[it] + o.m[it] })

    operator fun times(s: Double) = Mat3(DoubleArray(9) { m[it] * s })

    fun transpose() = Mat3(DoubleArray(9) { i -> this[i % 3, i / 3] })

    fun det() = row(0) dot (row(1) cross row(2))

    fun inverse(): Mat3 {
        // Rows of the inverse transpose are cross products of the rows.
        val a = row(0)
        val b = row(1)
        val c = row(2)
        val d = det()
        require(abs(d) > 1e-300) { "Singular matrix" }
        return fromCols(b cross c, c cross a, a cross b) * (1.0 / d)
    }

    companion object {
        fun fromRows(a: Vec3, b: Vec3, c: Vec3) = Mat3(doubleArrayOf(a.x, a.y, a.z, b.x, b.y, b.z, c.x, c.y, c.z))

        fun fromCols(a: Vec3, b: Vec3, c: Vec3) = fromRows(a, b, c).transpose()
    }
}

/** Solves A x = b by Gaussian elimination with partial pivoting; a is n x n, row-major. */
internal fun solveLinear(a: Array<DoubleArray>, b: DoubleArray): DoubleArray {
    val n = b.size
    val m = Array(n) { r -> a[r].copyOf(n + 1).also { it[n] = b[r] } }
    for (col in 0 until n) {
        val pivot = (col until n).maxBy { abs(m[it][col]) }
        require(abs(m[pivot][col]) > 1e-12) { "Degenerate points: no unique solution" }
        val tmp = m[col]
        m[col] = m[pivot]
        m[pivot] = tmp
        for (r in col + 1 until n) {
            val f = m[r][col] / m[col][col]
            for (c in col..n) m[r][c] -= f * m[col][c]
        }
    }
    val x = DoubleArray(n)
    for (r in n - 1 downTo 0) {
        var s = m[r][n]
        for (c in r + 1 until n) s -= m[r][c] * x[c]
        x[r] = s / m[r][r]
    }
    return x
}

/** Homography taking each src point to its dst point, exact for four points in general position. */
internal fun homography(src: List<Pair<Double, Double>>, dst: List<Pair<Double, Double>>): Mat3 {
    require(src.size == 4 && dst.size == 4)
    val a = Array(8) { DoubleArray(8) }
    val b = DoubleArray(8)
    for (i in 0 until 4) {
        val (x, y) = src[i]
        val (u, v) = dst[i]
        a[2 * i] = doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y)
        a[2 * i + 1] = doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y)
        b[2 * i] = u
        b[2 * i + 1] = v
    }
    return Mat3(solveLinear(a, b).copyOf(9).also { it[8] = 1.0 })
}

/**
 * Least-squares homography through four or more point pairs (direct linear transform with
 * Hartley's normalisation, so pixel and metre scales do not swamp each other).
 */
internal fun homographyFit(src: List<Pair<Double, Double>>, dst: List<Pair<Double, Double>>): Mat3 {
    require(src.size == dst.size && src.size >= 4)
    fun normaliser(p: List<Pair<Double, Double>>): Mat3 {
        val cx = p.sumOf { it.first } / p.size
        val cy = p.sumOf { it.second } / p.size
        val d = p.sumOf { sqrt((it.first - cx) * (it.first - cx) + (it.second - cy) * (it.second - cy)) } / p.size
        val s = if (d > 0) sqrt(2.0) / d else 1.0
        return Mat3(doubleArrayOf(s, 0.0, -s * cx, 0.0, s, -s * cy, 0.0, 0.0, 1.0))
    }
    val ns = normaliser(src)
    val nd = normaliser(dst)
    fun apply(m: Mat3, p: Pair<Double, Double>) = (m * Vec3(p.first, p.second, 1.0)).let { it.x / it.z to it.y / it.z }
    // Normal equations of the eight unknowns with h33 = 1.
    val ata = Array(8) { DoubleArray(8) }
    val atb = DoubleArray(8)
    for (i in src.indices) {
        val (x, y) = apply(ns, src[i])
        val (u, v) = apply(nd, dst[i])
        for ((row, rhs) in listOf(doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y) to u, doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y) to v)) {
            for (a in 0 until 8) {
                atb[a] += row[a] * rhs
                for (b in 0 until 8) ata[a][b] += row[a] * row[b]
            }
        }
    }
    val hn = Mat3(solveLinear(ata, atb).copyOf(9).also { it[8] = 1.0 })
    return nd.inverse() * hn * ns
}

/**
 * Minimises f on [lo, hi]: Brent's method, step for step as scipy's
 * minimize_scalar(method="bounded"), so the focal length agrees with Python.
 */
internal fun minimizeBounded(lo: Double, hi: Double, xatol: Double, maxEval: Int = 500, f: (Double) -> Double): Double {
    val sqrtEps = sqrt(2.2e-16)
    val goldenMean = 0.5 * (3.0 - sqrt(5.0))
    var a = lo
    var b = hi
    var fulc = a + goldenMean * (b - a)
    var nfc = fulc
    var xf = fulc
    var rat = 0.0
    var e = 0.0
    var fx = f(xf)
    var num = 1
    var ffulc = fx
    var fnfc = fx
    var xm = 0.5 * (a + b)
    var tol1 = sqrtEps * abs(xf) + xatol / 3.0
    var tol2 = 2.0 * tol1
    while (abs(xf - xm) > tol2 - 0.5 * (b - a)) {
        var golden = true
        if (abs(e) > tol1) {
            golden = false
            var r = (xf - nfc) * (fx - ffulc)
            var q = (xf - fulc) * (fx - fnfc)
            var p = (xf - fulc) * q - (xf - nfc) * r
            q = 2.0 * (q - r)
            if (q > 0.0) p = -p
            q = abs(q)
            r = e
            e = rat
            if (abs(p) < abs(0.5 * q * r) && p > q * (a - xf) && p < q * (b - xf)) {
                rat = p / q
                val x = xf + rat
                if (x - a < tol2 || b - x < tol2) rat = tol1 * signOrOne(xm - xf)
            } else {
                golden = true
            }
        }
        if (golden) {
            e = if (xf >= xm) a - xf else b - xf
            rat = goldenMean * e
        }
        val x = xf + signOrOne(rat) * maxOf(abs(rat), tol1)
        val fu = f(x)
        num++
        if (fu <= fx) {
            if (x >= xf) a = xf else b = xf
            fulc = nfc; ffulc = fnfc
            nfc = xf; fnfc = fx
            xf = x; fx = fu
        } else {
            if (x < xf) a = x else b = x
            if (fu <= fnfc || nfc == xf) {
                fulc = nfc; ffulc = fnfc
                nfc = x; fnfc = fu
            } else if (fu <= ffulc || fulc == xf || fulc == nfc) {
                fulc = x; ffulc = fu
            }
        }
        xm = 0.5 * (a + b)
        tol1 = sqrtEps * abs(xf) + xatol / 3.0
        tol2 = 2.0 * tol1
        if (num >= maxEval) break
    }
    return xf
}

private fun signOrOne(v: Double) = if (v < 0) -1.0 else 1.0
