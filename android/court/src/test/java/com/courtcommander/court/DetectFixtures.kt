package com.courtcommander.court

import java.io.DataInputStream
import java.util.zip.GZIPInputStream

/**
 * Fixtures written by tools/golden_detection.py into src/test/resources/detect.
 * org.json is only a stub in JVM unit tests, so a minimal parser reads them.
 */
internal object DetectFixtures {
    @Suppress("UNCHECKED_CAST")
    val root: Map<String, Any?> by lazy { Json(resource("detect.json").readBytes().decodeToString()).parse() as Map<String, Any?> }

    @Suppress("UNCHECKED_CAST")
    val cases: List<Map<String, Any?>> get() = root["cases"] as List<Map<String, Any?>>

    fun case(name: String) = cases.first { it["name"] == name }

    private fun resource(name: String) =
        requireNotNull(DetectFixtures::class.java.getResourceAsStream("/detect/$name")) { "Missing fixture $name; run tools/golden_detection.py" }

    fun background(c: Map<String, Any?>): GrayFrame {
        val w = c.int("width")
        val h = c.int("height")
        val bytes = ByteArray(w * h)
        DataInputStream(GZIPInputStream(resource("${c["name"]}.bg.gz"))).use { it.readFully(bytes) }
        return GrayFrame(w, h, bytes)
    }

    /** The stored frames in order, undoing the frame-to-frame delta coding, one at a time. */
    fun frames(c: Map<String, Any?>): Sequence<Pair<Int, GrayFrame>> = sequence {
        val w = c.int("width")
        val h = c.int("height")
        val stored = c.ints("stored")
        DataInputStream(GZIPInputStream(resource("${c["name"]}.frames.gz"), 1 shl 16)).use { input ->
            var prev: ByteArray? = null
            for (index in stored) {
                val bytes = ByteArray(w * h)
                input.readFully(bytes)
                prev?.let { p -> for (i in bytes.indices) bytes[i] = (bytes[i] + p[i]).toByte() }
                prev = bytes
                yield(index to GrayFrame(w, h, bytes))
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun candidates(c: Map<String, Any?>): List<List<Candidate>> =
        (c["candidates"] as List<List<List<Number>>>).map { frame ->
            frame.map { Candidate(it[0].toDouble(), it[1].toDouble(), it[2].toInt()) }
        }

    @Suppress("UNCHECKED_CAST")
    fun track(c: Map<String, Any?>, key: String = "track"): ShuttleTrack {
        val t = c[key] as Map<String, Any?>
        return ShuttleTrack(t.ints("frames"), t.doubles("u"), t.doubles("v"), c.double("fps"))
    }

    fun Map<String, Any?>.int(k: String) = (this[k] as Number).toInt()

    fun Map<String, Any?>.double(k: String) = (this[k] as Number).toDouble()

    @Suppress("UNCHECKED_CAST")
    fun Map<String, Any?>.ints(k: String) = (this[k] as List<Number>).map { it.toInt() }.toIntArray()

    @Suppress("UNCHECKED_CAST")
    fun Map<String, Any?>.doubles(k: String) = (this[k] as List<Number>).map { it.toDouble() }.toDoubleArray()

    private class Json(private val s: String) {
        private var i = 0

        fun parse(): Any? {
            ws()
            return when (val ch = s[i]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> str()
                't' -> lit("true", true)
                'f' -> lit("false", false)
                'n' -> lit("null", null)
                else -> if (ch == '-' || ch.isDigit() || ch == 'N' || ch == 'I') num() else error("Bad JSON at $i")
            }
        }

        private fun ws() {
            while (i < s.length && s[i].isWhitespace()) i++
        }

        private fun lit(word: String, v: Any?): Any? {
            i += word.length
            return v
        }

        private fun obj(): Map<String, Any?> {
            val m = LinkedHashMap<String, Any?>()
            i++
            ws()
            if (s[i] == '}') return m.also { i++ }
            while (true) {
                ws()
                val k = str()
                ws()
                i++ // ':'
                m[k] = parse()
                ws()
                if (s[i++] == '}') return m
            }
        }

        private fun arr(): List<Any?> {
            val a = ArrayList<Any?>()
            i++
            ws()
            if (s[i] == ']') return a.also { i++ }
            while (true) {
                a.add(parse())
                ws()
                if (s[i++] == ']') return a
            }
        }

        private fun str(): String {
            val b = StringBuilder()
            i++
            while (s[i] != '"') {
                if (s[i] == '\\') {
                    i++
                    when (s[i]) {
                        'n' -> b.append('\n')
                        't' -> b.append('\t')
                        'u' -> {
                            b.append(s.substring(i + 1, i + 5).toInt(16).toChar())
                            i += 4
                        }
                        else -> b.append(s[i])
                    }
                } else {
                    b.append(s[i])
                }
                i++
            }
            i++
            return b.toString()
        }

        private fun num(): Number {
            val start = i
            while (i < s.length && (s[i].isLetterOrDigit() || s[i] in "+-.")) i++
            val t = s.substring(start, i)
            return when (t) {
                "NaN" -> Double.NaN
                "Infinity" -> Double.POSITIVE_INFINITY
                "-Infinity" -> Double.NEGATIVE_INFINITY
                else -> if (t.any { it in ".eE" }) t.toDouble() else t.toLong()
            }
        }
    }
}
