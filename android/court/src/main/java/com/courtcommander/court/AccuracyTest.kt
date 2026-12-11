package com.courtcommander.court



/**
 * How far off the calls are in this hall, from shuttles stood on lines with Line check. A shuttle
 * stood on a line has its cork on the paint, and the paint is in: the true call is IN, with the cork's
 * front edge somewhere across the line's width. So a check is off by how far the reported edge falls
 * outside the line (wrong side of it), or further inside than the line is wide.
 */
object AccuracyTest {
    data class Check(val line: String, val marginCm: Double, val label: String)

    data class Summary(val checks: Int, val calledIn: Int, val meanOffCm: Double, val worstOffCm: Double, val worstLine: String?)

    /** Width of a badminton line: the paint a cork stood on can be anywhere across. */
    const val LINE_CM = 4.0

    fun offCm(c: Check): Double = when {
        c.marginCm < 0 -> -c.marginCm
        c.marginCm > LINE_CM -> c.marginCm - LINE_CM
        else -> 0.0
    }

    fun summary(checks: List<Check>): Summary? {
        if (checks.isEmpty()) return null
        val offs = checks.map { it to offCm(it) }
        val worst = offs.maxBy { it.second }
        return Summary(checks.size, checks.count { it.label == "IN" }, offs.map { it.second }.average(), worst.second, worst.first.line.takeIf { worst.second > 0 })
    }

    /** As kept between checks: `line:margin:label` joined by `;`. */
    fun encode(checks: List<Check>) = checks.joinToString(";") { "${it.line}:${"%.2f".format(java.util.Locale.US, it.marginCm)}:${it.label}" }

    fun decode(text: String?): List<Check> = text.orEmpty().split(';').mapNotNull { part ->
        val c = part.split(':')
        if (c.size != 3) null else c[1].toDoubleOrNull()?.let { Check(c[0], it, c[2]) }
    }

}
