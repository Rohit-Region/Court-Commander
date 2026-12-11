package com.courtcommander.court

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.File
import kotlin.math.hypot
import kotlin.math.max

/**
 * [FollowPipeline] against searching every frame whole in turn, on real footage
 * too big to keep in the repository: raw grey frames NAME.raw with a line
 * "width height frames fps" in NAME.txt, in the folder named by the
 * COURT_GREY_DIR environment variable. Skipped without it.
 */
class RealClipFollowTest {
    private val dir = System.getenv("COURT_GREY_DIR")?.let(::File)

    private fun frames(raw: File, w: Int, h: Int, n: Int): Sequence<Pair<Int, GrayFrame>> = sequence {
        DataInputStream(raw.inputStream().buffered(1 shl 22)).use { input ->
            for (i in 0 until n) {
                val px = ByteArray(w * h)
                input.readFully(px)
                yield(i to GrayFrame(w, h, px))
            }
        }
    }

    /** Frames in one track only, and the largest move of a frame in both. */
    private fun difference(a: ShuttleTrack, b: ShuttleTrack): String {
        val inB = b.frames.withIndex().associate { it.value to it.index }
        var common = 0
        var worst = 0.0
        for (i in 0 until a.size) {
            val j = inB[a.frames[i]] ?: continue
            common++
            worst = max(worst, hypot(a.u[i] - b.u[j], a.v[i] - b.v[j]))
        }
        return "${a.size - common} frames only whole, ${b.size - common} only in the pipeline, common frames moved up to ${"%.2f".format(worst)} px"
    }

    @Test
    fun pipelineAgreesWithWholeFrames() {
        assumeTrue("COURT_GREY_DIR not set", dir?.isDirectory == true)
        val threads = Runtime.getRuntime().availableProcessors().coerceAtMost(8)
        for (meta in dir!!.listFiles { f -> f.name.endsWith(".txt") }!!.sortedBy { it.name }) {
            val parts = meta.readText().trim().split(" ")
            val w = parts[0].toInt()
            val h = parts[1].toInt()
            val n = parts[2].toInt()
            val fps = parts.getOrNull(3)?.toDoubleOrNull()?.takeIf { it > 1 } ?: 240.0
            val raw = File(dir, meta.nameWithoutExtension + ".raw")
            val idx = Lighting.backgroundSampleIndices(n).toSet()
            val bg = Lighting.background(frames(raw, w, h, n).filter { it.first in idx }.map { it.second }.toList(), threads)

            val plain = ShuttleTracker(fps)
            val detector = ShuttleDetector(bg, threads = threads)
            val noises = ArrayList<Double>()
            var t0 = System.nanoTime()
            for ((i, f) in frames(raw, w, h, n)) {
                plain.add(i, detector.detect(f))
                noises += detector.lastNoise
            }
            val wholeMs = (System.nanoTime() - t0) / 1e6
            val want = plain.track()
            val sorted = noises.sorted()
            println(
                "${meta.nameWithoutExtension} ${w}x$h, $n frames: noise median ${"%.2f".format(sorted[n / 2])}, " +
                    "range ${"%.2f".format(sorted.first())} to ${"%.2f".format(sorted.last())}; " +
                    "threshold above the floor in ${noises.count { Lighting.NOISE_K * it > Lighting.MIN_THRESH }} frames; " +
                    "whole-frame track ${want.size} frames, ${"%.0f".format(wholeMs)} ms on $threads threads within each frame",
            )
            val pipeline = FollowPipeline(bg, fps, threads)
            t0 = System.nanoTime()
            for ((i, f) in frames(raw, w, h, n)) pipeline.add(i, f)
            report("pipeline on $threads threads", want, pipeline.finish(), System.nanoTime() - t0, "${pipeline.nearFrames} near, ${pipeline.fullFrames} whole")
        }
    }

    private fun report(label: String, want: ShuttleTrack, got: ShuttleTrack, ns: Long, counts: String) {
        val same = want.frames.contentEquals(got.frames) && want.u.contentEquals(got.u) && want.v.contentEquals(got.v)
        println("  $label: $counts, ${"%.0f".format(ns / 1e6)} ms (reading frames included), track " + if (same) "identical" else "DIFFERENT (${difference(want, got)})")
        check(same) { "$label track differs" }
    }
}
