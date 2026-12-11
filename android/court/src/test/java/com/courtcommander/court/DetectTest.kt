package com.courtcommander.court

import com.courtcommander.court.DetectFixtures.double
import com.courtcommander.court.DetectFixtures.doubles
import com.courtcommander.court.DetectFixtures.int
import com.courtcommander.court.DetectFixtures.ints
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max

/**
 * Golden cases from courtcmd/lighting.py and courtcmd/detect.py, written by
 * tools/golden_detection.py: the rendered sample shots, a dim flickering
 * render, and a tiny synthetic clip with deep flicker and dark rows. One
 * sample clip is stored whole for the end-to-end test; the rest keep their
 * Python background, a couple of frames, and every frame's candidates.
 */
class DetectTest {
    private val withFrames = DetectFixtures.cases.filter { (it["stored"] as List<*>).isNotEmpty() }

    private fun assertSameTrack(label: String, want: ShuttleTrack, got: ShuttleTrack, tolPx: Double) {
        assertArrayEquals(label, want.frames, got.frames)
        for (i in 0 until want.size) {
            assertEquals("$label u[$i]", want.u[i], got.u[i], tolPx)
            assertEquals("$label v[$i]", want.v[i], got.v[i], tolPx)
        }
    }

    @Test
    fun sampleIndicesMatchNumpyLinspace() {
        assertArrayEquals(
            intArrayOf(0, 5, 10, 16, 21, 26, 32, 37, 42, 48, 53, 58, 64, 69, 74, 80, 85, 90, 96, 101, 106, 112, 117, 122, 128),
            Lighting.backgroundSampleIndices(129),
        )
        assertArrayEquals(
            intArrayOf(0, 5, 10, 16, 21, 26, 32, 37, 43, 48, 53, 59, 64, 69, 75, 80, 86, 91, 96, 102, 107, 112, 118, 123, 129),
            Lighting.backgroundSampleIndices(130),
        )
        assertArrayEquals(
            intArrayOf(0, 22, 45, 67, 90, 112, 135, 157, 180, 202, 225, 247, 270, 293, 315, 338, 360, 383, 405, 428, 450, 473, 495, 518, 541),
            Lighting.backgroundSampleIndices(542),
        )
        assertArrayEquals(IntArray(24) { it }, Lighting.backgroundSampleIndices(24))
        assertArrayEquals(intArrayOf(0), Lighting.backgroundSampleIndices(1))
    }

    @Test
    fun trackerMatchesPythonOnEveryFrameOfEveryClip() {
        for (c in DetectFixtures.cases) {
            val tracker = ShuttleTracker(c.double("fps"))
            DetectFixtures.candidates(c).forEachIndexed { i, cands -> tracker.add(i, cands) }
            assertSameTrack(c["name"] as String, DetectFixtures.track(c), tracker.track(), 1e-9)
        }
    }

    @Test
    fun trackerTreatsSkippedFramesAsEmpty() {
        val c = DetectFixtures.case("clear_near_baseline")
        val tracker = ShuttleTracker(c.double("fps"))
        DetectFixtures.candidates(c).forEachIndexed { i, cands -> if (cands.isNotEmpty()) tracker.add(i, cands) }
        assertSameTrack("skipped", DetectFixtures.track(c), tracker.track(), 1e-9)
    }

    @Test
    fun rowGainMatchesPython() {
        for (c in withFrames) {
            @Suppress("UNCHECKED_CAST")
            val want = (c["row_gain"] as List<List<Number>>)[0]
            val frame = DetectFixtures.frames(c).first().second
            val got = Lighting.rowGain(frame, DetectFixtures.background(c))
            for (r in want.indices) assertEquals("${c["name"]} row $r", want[r].toDouble(), got[r].toDouble(), 1e-5)
        }
    }

    @Test
    fun detectorMatchesPythonCandidatesAndNoise() {
        for (c in withFrames) {
            val name = c["name"] as String
            val detector = ShuttleDetector(DetectFixtures.background(c))
            val all = DetectFixtures.candidates(c)
            val noise = c.doubles("noise")
            var worstPx = 0.0
            var worstArea = 0
            DetectFixtures.frames(c).forEachIndexed { k, (index, frame) ->
                val got = detector.detect(frame)
                val want = all[index]
                assertEquals("$name frame $index count", want.size, got.size)
                for (j in want.indices) {
                    worstPx = max(worstPx, max(abs(want[j].u - got[j].u), abs(want[j].v - got[j].v)))
                    worstArea = max(worstArea, abs(want[j].area - got[j].area))
                }
                assertEquals("$name frame $index noise", noise[k], detector.lastNoise, 1e-4 * max(1.0, noise[k]))
            }
            println("detector $name: worst centre error ${"%.2e".format(worstPx)} px, worst area error $worstArea px")
            assertTrue("$name centre error $worstPx px", worstPx < 0.5)
            assertTrue("$name area error $worstArea px", worstArea <= 2)
        }
    }

    @Test
    fun backgroundMatchesPython() {
        for (name in listOf("tiny", FULL)) {
            val c = DetectFixtures.case(name)
            val idx = Lighting.backgroundSampleIndices(c.int("frame_count")).toSet()
            val samples = DetectFixtures.frames(c).filter { it.first in idx }.map { it.second }.toList()
            val got = Lighting.background(samples)
            val want = DetectFixtures.background(c)
            var off = 0
            var worst = 0
            for (i in want.pixels.indices) {
                val d = abs((want.pixels[i].toInt() and 0xFF) - (got.pixels[i].toInt() and 0xFF))
                if (d > 0) off++
                worst = max(worst, d)
            }
            println("background $name: $off of ${want.pixels.size} pixels differ, worst by $worst")
            assertTrue("$name worst $worst", worst <= 1)
            assertTrue("$name differing $off", off <= want.pixels.size / 10_000)
        }
    }

    @Test
    fun lightMeterMatchesPython() {
        for (name in listOf("tiny", FULL)) {
            val c = DetectFixtures.case(name)
            @Suppress("UNCHECKED_CAST")
            val want = c["measure"] as Map<String, Any?>
            val meter = LightMeter(DetectFixtures.background(c), c.int("frame_count"))
            DetectFixtures.frames(c).forEach { meter.add(it.second) }
            val got = meter.report()
            assertEquals(name, want.double("flicker_depth"), got.flickerDepth, 1e-5)
            assertEquals(name, want.double("dark_frame_share"), got.darkFrameShare, 1e-12)
            assertEquals(name, want.double("noise"), got.noise, 1e-4 * max(1.0, got.noise))
            assertEquals(name, want["advice"], got.advice)
        }
    }

    @Test
    fun setupGridReadsTheLightsAsTheFullPictureDoes() {
        for (name in listOf("tiny", FULL)) {
            val c = DetectFixtures.case(name)
            val bg = DetectFixtures.background(c)
            val full = LightMeter(bg, c.int("frame_count"))
            val sparse = LightMeter(bg, c.int("frame_count"), LightMeter.SETUP_ROW_STEP, LightMeter.SETUP_COL_STEP)
            DetectFixtures.frames(c).forEach { full.add(it.second); sparse.add(it.second) }
            val want = full.report()
            val got = sparse.report()
            println("light $name: depth ${want.flickerDepth} vs ${got.flickerDepth}, dark ${want.darkFrameShare} vs ${got.darkFrameShare}")
            assertEquals(name, want.flickerDepth, got.flickerDepth, 0.02)
            assertEquals(name, want.darkFrameShare, got.darkFrameShare, 0.02)
            assertEquals(name, want.advice, got.advice)
        }
    }

    @Test
    fun analyseMatchesPythonEndToEnd() {
        val c = DetectFixtures.case(FULL)
        val result = analyseFixture(c) { it }
        @Suppress("UNCHECKED_CAST")
        val want = c["analyse"] as Map<String, Any?>
        assertSameTrack("analyse", DetectFixtures.track(c), result.track, 0.5)
        assertEquals(want.int("frames_tracked"), result.framesTracked)
        assertEquals(want.int("landing_frame"), result.landingFrame)
        val xy = want.doubles("landing_xy")
        assertEquals(xy[0], result.flight.landingX, 2e-3)
        assertEquals(xy[1], result.flight.landingY, 2e-3)
        assertEquals(want["call"], result.call.verdict.label)
        assertEquals(want.double("margin_m"), result.call.marginM, 2e-3)
        assertEquals(want.double("sigma_m"), result.call.sigmaM, 2e-3)
        assertEquals(want.double("first_speed_kmh"), result.firstSpeedKmh!!, 0.5)
        assertEquals(want.double("landing_speed_kmh"), result.landingSpeedKmh!!, 0.5)
    }

    /**
     * The phone decodes to limited-range luma, not OpenCV's full-range grey.
     * Expanded with GrayFrame.fromVideoLuma it gives the same call; raw Y must
     * still find the same flight, because the shuttle is far above threshold.
     */
    @Test
    fun videoLumaGivesTheSameCall() {
        val c = DetectFixtures.case(FULL)
        @Suppress("UNCHECKED_CAST")
        val want = c["analyse"] as Map<String, Any?>
        val toY = ByteArray(256) { Math.round(16 + it * 219 / 255.0).toInt().toByte() }
        fun luma(f: GrayFrame) = ByteArray(f.pixels.size) { toY[f.pixels[it].toInt() and 0xFF] }

        val raw = analyseFixture(c) { GrayFrame(it.width, it.height, luma(it)) }
        assertSameTrack("raw Y vs Python on Y", DetectFixtures.track(c, "y_track"), raw.track, 0.5)
        assertEquals(want["call"], raw.call.verdict.label)

        val expanded = analyseFixture(c) { GrayFrame.fromVideoLuma(it.width, it.height, luma(it)) }
        assertEquals(want.int("frames_tracked"), expanded.framesTracked)
        assertEquals(want["call"], expanded.call.verdict.label)
        println("luma: raw Y tracked ${raw.framesTracked}, expanded ${expanded.framesTracked}, Python grey ${want["frames_tracked"]}")
    }

    @Test
    fun detectorSpeedAt1080p() {
        val c = DetectFixtures.case(FULL)
        val detector = ShuttleDetector(DetectFixtures.background(c))
        val frames = DetectFixtures.frames(c).drop(40).take(20).map { it.second }.toList()
        repeat(2) { for (f in frames) detector.detect(f) }
        val t0 = System.nanoTime()
        repeat(2) { for (f in frames) detector.detect(f) }
        val perFrame = (System.nanoTime() - t0) / 1e6 / (2 * frames.size)
        val t1 = System.nanoTime()
        val idx = Lighting.backgroundSampleIndices(c.int("frame_count")).toSet()
        Lighting.background(DetectFixtures.frames(c).filter { it.first in idx }.map { it.second }.toList())
        val bgMs = (System.nanoTime() - t1) / 1e6
        println("1920x1080 on the JVM: detect ${"%.1f".format(perFrame)} ms/frame, background (decode + build) ${"%.0f".format(bgMs)} ms")
    }

    private fun analyseFixture(c: Map<String, Any?>, convert: (GrayFrame) -> GrayFrame): ClipAnalysis {
        @Suppress("UNCHECKED_CAST")
        val cal = DetectFixtures.root["calibration"] as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        fun pixels(k: String) = (cal[k] as List<List<Number>>).map { Pixel(it[0].toDouble(), it[1].toDouble()) }
        val size = cal.ints("size")
        val cam = CameraPose.fromCorners(pixels("corners"), size[0], size[1], postTops = pixels("net_post_tops"))
        val idx = Lighting.backgroundSampleIndices(c.int("frame_count")).toSet()
        val samples = DetectFixtures.frames(c).filter { it.first in idx }.map { convert(it.second) }.toList()
        return analyse(
            samples,
            DetectFixtures.frames(c).map { (i, f) -> i to convert(f) },
            c.double("fps"),
            cam,
            Mode.valueOf(DetectFixtures.root["mode"] as String),
            exposureS = DetectFixtures.root.double("exposure"),
        )
    }

    private companion object {
        const val FULL = "smash_on_sideline"
    }
}
