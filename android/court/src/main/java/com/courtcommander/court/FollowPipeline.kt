package com.courtcommander.court

import java.util.ArrayDeque
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicInteger

/**
 * Detects and tracks the shuttle over a clip's frames, searching only near
 * the predicted shuttle while there is a track to follow, with the work
 * spread over threads a frame at a time rather than within each frame.
 *
 * The tracker never takes a candidate outside its gate while it follows a
 * track, so leaving the rest of the frame unlabelled gives the same track as
 * [ShuttleDetector.detect] on every frame. Most of a frame's work is measuring its row gain and noise, which needs the
 * whole frame but not the track, so up to [threads] frames are measured at
 * once, each on its own thread, never waiting on each other within a frame,
 * which matters on a phone whose slow cores would otherwise hold up the fast
 * ones every frame. Only labelling the blobs near the predicted shuttle and
 * the tracker itself wait for the frames before, so they run in order, from
 * the thread calling [add]. The track is the same.
 *
 * Holds up to [threads] frames until their candidates are found; [add]'s done
 * callback hands each back when it is no longer needed. Not thread-safe:
 * one thread calls [add] and then [finish], or [cancel] if it gives up.
 */
class FollowPipeline(
    background: GrayFrame,
    fps: Double,
    threads: Int,
    videoLuma: Boolean = false,
) {
    // Its threads label the blobs in order, which is the bottleneck on noisy footage, when the
    // measuring threads have nothing to do but wait for it.
    private val detector = ShuttleDetector(background, threads = threads, videoLuma = videoLuma)
    private val tracker = ShuttleTracker(fps)
    private val free = ArrayDeque<Foreground>()
    private val pending = ArrayDeque<Pending>()
    private val pool: ExecutorService

    private class Pending(val index: Int, val frame: GrayFrame, val fg: Foreground, val noise: Future<Double>, val done: (GrayFrame) -> Unit)

    /** Frames searched near the prediction, and frames searched whole. */
    var nearFrames = 0
        private set
    var fullFrames = 0
        private set

    init {
        require(threads >= 1) { "Need at least one thread" }
        repeat(threads) { free.add(detector.measurer()) }
        val n = AtomicInteger()
        pool = Executors.newFixedThreadPool(threads) { r -> Thread(r, "court-frame-${n.incrementAndGet()}").apply { isDaemon = true } }
    }

    /** Frames must come in increasing index order; a frame left out counts as one with no shuttle. */
    fun add(index: Int, frame: GrayFrame, done: (GrayFrame) -> Unit = {}) {
        try {
            while (pending.isNotEmpty() && (free.isEmpty() || pending.first().noise.isDone)) next()
            val fg = free.removeFirst()
            pending.addLast(Pending(index, frame, fg, pool.submit<Double> { fg.measure(frame.pixels) }, done))
        } catch (t: Throwable) {
            pool.shutdownNow()
            throw t
        }
    }

    /** Waits for the frames still being measured and returns the track; the pipeline is done then. */
    fun finish(): ShuttleTrack {
        try {
            while (pending.isNotEmpty()) next()
        } finally {
            pool.shutdownNow()
        }
        return tracker.track()
    }

    /** Every track followed, for the rally story; read after [finish]. */
    fun tracks(): List<ShuttleTrack> = tracker.tracks()

    /** Stops the measuring threads without waiting for the frames in hand, after a failure elsewhere. */
    fun cancel() {
        pool.shutdownNow()
    }

    private fun next() {
        val p = pending.removeFirst()
        val noise = try {
            p.noise.get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
        val area = tracker.searchArea(p.index)
        if (area != null) nearFrames++ else fullFrames++
        tracker.add(p.index, detector.near(p.frame, p.fg, noise, area?.u ?: 0.0, area?.v ?: 0.0, area?.radius))
        free.addLast(p.fg)
        p.done(p.frame)
    }
}
