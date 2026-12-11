package com.courtcommander.court

import com.courtcommander.court.DetectFixtures.double
import com.courtcommander.court.DetectFixtures.int
import com.courtcommander.court.DetectFixtures.ints
import org.junit.Test

/**
 * Prints timings on a 1920x1080 fixture; never fails on speed, since the
 * machine running the tests may be busy. Compare numbers within one run.
 */
class DetectBenchmarkTest {
    private val c = DetectFixtures.case("smash_on_sideline")
    private val threads = Runtime.getRuntime().availableProcessors().coerceAtMost(8)

    private fun msPerFrame(frames: List<GrayFrame>, detect: (GrayFrame) -> Unit): Double {
        repeat(3) { for (f in frames) detect(f) }
        val t0 = System.nanoTime()
        repeat(3) { for (f in frames) detect(f) }
        return (System.nanoTime() - t0) / 1e6 / (3 * frames.size)
    }

    @Test
    fun detectPerFrame() {
        val bg = DetectFixtures.background(c)
        val frames = DetectFixtures.frames(c).drop(40).take(20).map { it.second }.toList()
        val ref = ReferenceDetector(bg)
        val one = ShuttleDetector(bg)
        val many = ShuttleDetector(bg, threads = threads)
        val before = msPerFrame(frames) { ref.detect(it) }
        val single = msPerFrame(frames) { one.detect(it) }
        val multi = msPerFrame(frames) { many.detect(it) }
        println(
            "detect 1920x1080: full computation ${"%.2f".format(before)} ms/frame, " +
                "fast 1 thread ${"%.2f".format(single)} ms (${"%.1f".format(before / single)}x), " +
                "fast $threads threads ${"%.2f".format(multi)} ms (${"%.1f".format(before / multi)}x)",
        )
    }

    /** Detection and tracking on the stored clip: every frame searched whole in turn, against [FollowPipeline]. */
    @Test
    fun followPerFrame() {
        val bg = DetectFixtures.background(c)
        val all = DetectFixtures.frames(c).toList()
        val fps = c.double("fps")
        fun ms(run: () -> Unit): Double {
            repeat(3) { run() }
            return (0 until 3).minOf { System.nanoTime().also { run() }.let { t0 -> System.nanoTime() - t0 } } / 1e6 / all.size
        }
        for (n in listOf(1, threads)) {
            val whole = ms {
                val t = ShuttleTracker(fps)
                val d = ShuttleDetector(bg, threads = n)
                for ((i, f) in all) t.add(i, d.detect(f))
            }
            val piped = ms {
                val p = FollowPipeline(bg, fps, n)
                for ((i, frame) in all) p.add(i, frame)
                p.finish()
            }
            println(
                "follow ${all.size} frames, $n threads: whole frames ${"%.2f".format(whole)} ms/frame, " +
                    "pipeline (near the shuttle, frames measured in parallel) ${"%.2f".format(piped)} ms",
            )
        }
    }

    @Test
    fun backgroundBuild() {
        val idx = Lighting.backgroundSampleIndices(c.int("frame_count")).toSet()
        val samples = DetectFixtures.frames(c).filter { it.first in idx }.map { it.second }.toList()
        fun ms(build: () -> Unit): Double {
            repeat(2) { build() }
            val t0 = System.nanoTime()
            repeat(3) { build() }
            return (System.nanoTime() - t0) / 1e6 / 3
        }
        val before = ms { ReferenceDetector.background(samples) }
        val single = ms { Lighting.background(samples) }
        val multi = ms { Lighting.background(samples, threads) }
        println(
            "background from ${samples.size} samples at 1920x1080: per-pixel sort ${"%.0f".format(before)} ms, " +
                "network 1 thread ${"%.0f".format(single)} ms, $threads threads ${"%.0f".format(multi)} ms",
        )
    }

    /** The whole analyse on the stored clip, frames already decoded into memory so decoding is not timed. */
    @Test
    fun wholeAnalyse() {
        @Suppress("UNCHECKED_CAST")
        val cal = DetectFixtures.root["calibration"] as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        fun pixels(k: String) = (cal[k] as List<List<Number>>).map { Pixel(it[0].toDouble(), it[1].toDouble()) }
        val size = cal.ints("size")
        val cam = CameraPose.fromCorners(pixels("corners"), size[0], size[1], postTops = pixels("net_post_tops"))
        val all = DetectFixtures.frames(c).toList()
        val idx = Lighting.backgroundSampleIndices(c.int("frame_count")).toSet()
        val samples = all.filter { it.first in idx }.map { it.second }
        val fps = c.double("fps")
        val mode = Mode.valueOf(DetectFixtures.root["mode"] as String)
        val exposure = DetectFixtures.root.double("exposure")

        fun before(): Double {
            val t0 = System.nanoTime()
            val background = ReferenceDetector.background(samples)
            val detector = ReferenceDetector(background)
            val tracker = ShuttleTracker(fps)
            for ((i, f) in all) tracker.add(i, detector.detect(f))
            val (flightTrack, _) = FlightFit.splitAtLanding(tracker.track())
            FlightFit.call(FlightFit.fit(flightTrack, cam, exposureS = exposure), flightTrack, mode)
            return (System.nanoTime() - t0) / 1e6
        }

        fun after(n: Int): Double {
            val t0 = System.nanoTime()
            analyse(samples, all.asSequence(), fps, cam, mode, exposureS = exposure, threads = n)
            return (System.nanoTime() - t0) / 1e6
        }
        before()
        after(1)
        after(threads)
        val b = before()
        val one = after(1)
        val multi = after(threads)
        println(
            "analyse ${all.size} frames at 1920x1080: full computation ${"%.0f".format(b)} ms, " +
                "fast 1 thread ${"%.0f".format(one)} ms, $threads threads ${"%.0f".format(multi)} ms",
        )
    }
}
