package com.courtcommander.court

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * f: plain residuals at x. cost: the robust cost 0.5 sum rho(f^2).
 * jac: the robust-weighted Jacobian at x (rows per residual), so jac^T jac is
 * the Gauss-Newton Hessian of cost, as scipy's least_squares reports it.
 */
internal class LsqResult(val x: DoubleArray, val f: DoubleArray, val cost: Double, val jac: Array<DoubleArray>)

private const val EPS = 2.220446049250313e-16

/**
 * Bounded Levenberg-Marquardt with scipy's soft_l1 loss (rho(z) = 2 (sqrt(1 + z) - 1)
 * on z = (f / fScale)^2, scaled by fScale^2) and its forward-difference Jacobian.
 *
 * It is not scipy's trust-region-reflective algorithm, but both minimise the
 * same cost from the same start, and the tolerances here are tighter than
 * scipy's defaults, so converged fits land on the same minimum. xScale is the
 * characteristic size of each variable: the damping acts in x / xScale.
 * Steps that leave the box are clipped back onto it.
 */
internal fun robustLeastSquares(
    residuals: (DoubleArray) -> DoubleArray,
    x0: DoubleArray,
    lower: DoubleArray,
    upper: DoubleArray,
    xScale: DoubleArray,
    fScale: Double,
    maxNfev: Int = 400,
    ftol: Double = 1e-12,
    xtol: Double = 1e-12,
): LsqResult {
    val n = x0.size
    var x = x0.copyOf()
    var f = residuals(x)
    var nfev = 1
    var cost = robustCost(f, fScale)
    var jac = weightedJacobian(residuals, x, f, upper, fScale)
    var lambda = -1.0
    var nu = 2.0
    while (nfev < maxNfev) {
        // Normal equations in scaled variables z = x / xScale.
        val (js, fs) = jac
        val a = Array(n) { DoubleArray(n) }
        val g = DoubleArray(n)
        for (r in js.indices) {
            val row = js[r]
            for (i in 0 until n) {
                val ji = row[i] * xScale[i]
                g[i] += ji * fs[r]
                for (j in 0..i) a[i][j] += ji * row[j] * xScale[j]
            }
        }
        for (i in 0 until n) for (j in i + 1 until n) a[i][j] = a[j][i]
        if (g.maxOf { abs(it) } < 1e-14) break
        if (lambda < 0) lambda = 1e-3 * (0 until n).maxOf { a[it][it] }

        var accepted = false
        var done = false
        while (!accepted && nfev < maxNfev) {
            val damped = Array(n) { i -> a[i].copyOf().also { it[i] += lambda } }
            val dz = try {
                solveLinear(damped, DoubleArray(n) { -g[it] })
            } catch (e: IllegalArgumentException) {
                lambda *= nu; nu *= 2; continue
            }
            val xNew = DoubleArray(n) { (x[it] + dz[it] * xScale[it]).coerceIn(lower[it], upper[it]) }
            val step = DoubleArray(n) { (xNew[it] - x[it]) / xScale[it] }
            val fNew = residuals(xNew)
            nfev++
            val costNew = robustCost(fNew, fScale)
            var predicted = 0.0
            for (i in 0 until n) {
                var aStep = 0.0
                for (j in 0 until n) aStep += a[i][j] * step[j]
                predicted -= g[i] * step[i] + 0.5 * step[i] * aStep
            }
            val actual = cost - costNew
            if (actual > 0 && costNew.isFinite()) {
                val ratio = if (predicted > 0) actual / predicted else 0.0
                val t = 2 * ratio - 1
                lambda *= max(1.0 / 3, 1 - t * t * t)
                nu = 2.0
                val stepNorm = sqrt((0 until n).sumOf { (xNew[it] - x[it]) * (xNew[it] - x[it]) })
                val xNorm = sqrt(xNew.sumOf { it * it })
                done = actual < ftol * cost || stepNorm < xtol * (xtol + xNorm)
                x = xNew
                f = fNew
                cost = costNew
                jac = weightedJacobian(residuals, x, f, upper, fScale)
                accepted = true
            } else {
                lambda *= nu
                nu *= 2
                // No step this small helps: x is a minimum to machine precision.
                if (lambda > 1e30) {
                    done = true
                    break
                }
            }
        }
        if (done || !accepted) break
    }
    return LsqResult(x, f, cost, jac.first)
}

private fun robustCost(f: DoubleArray, c: Double): Double {
    var s = 0.0
    for (r in f) s += 2 * (sqrt(1 + r * r / (c * c)) - 1)
    return 0.5 * c * c * s
}

/**
 * Forward differences with scipy's step (sqrt(eps) max(1, |x|), stepping
 * down instead when up would leave the box), then scipy's robust rescaling
 * of the rows and residuals so that J^T f is the gradient of the robust cost.
 */
private fun weightedJacobian(
    residuals: (DoubleArray) -> DoubleArray,
    x: DoubleArray,
    f: DoubleArray,
    upper: DoubleArray,
    c: Double,
): Pair<Array<DoubleArray>, DoubleArray> {
    val n = x.size
    val j = Array(f.size) { DoubleArray(n) }
    for (i in 0 until n) {
        var h = sqrt(EPS) * (if (x[i] >= 0) 1.0 else -1.0) * max(1.0, abs(x[i]))
        if (x[i] + h > upper[i]) h = -h
        val xp = x.copyOf()
        xp[i] = x[i] + h
        val dx = xp[i] - x[i]
        val fp = residuals(xp)
        for (r in f.indices) j[r][i] = (fp[r] - f[r]) / dx
    }
    val fs = DoubleArray(f.size)
    for (r in f.indices) {
        val z = f[r] * f[r] / (c * c)
        val rho1 = 1 / sqrt(1 + z)
        val rho2 = -0.5 / (c * c) / ((1 + z) * sqrt(1 + z))
        val scale = sqrt(max(rho1 + 2 * rho2 * f[r] * f[r], EPS))
        fs[r] = f[r] * rho1 / scale
        for (i in 0 until n) j[r][i] *= scale
    }
    return j to fs
}
