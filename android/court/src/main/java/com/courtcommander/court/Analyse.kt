package com.courtcommander.court

/**
 * Everything one clip's analysis produced. track is the whole shuttle track,
 * flightTrack the part before the shuttle came to rest, which the flight was
 * fitted to. trusted is false when the call was refused (NO_CALL) because the
 * fit or the approach coverage cannot be trusted; the speeds are null then.
 */
class ClipAnalysis(
    val track: ShuttleTrack,
    val flightTrack: ShuttleTrack,
    val landingFrame: Int?,
    val flight: Flight,
    val call: Call,
    val trusted: Boolean,
    val background: GrayFrame,
) {
    val framesTracked: Int get() = track.size
    val firstSpeedKmh: Double? get() = if (trusted) flight.firstSpeedKmh else null
    val landingSpeedKmh: Double? get() = if (trusted) flight.landingSpeed * 3.6 else null
}

/**
 * Analyses one clip in two passes over the decoder, never holding more than
 * the background samples in memory.
 *
 * backgroundSamples: the frames at [Lighting.backgroundSampleIndices] of the
 * clip's frame count. frames: every frame (index, grey image) in increasing
 * index order, each a new array (a few are held at once); a frame left out
 * counts as one with no shuttle in it. fps is
 * the true capture rate. The corners in cam are used as given. threads: how
 * many threads share the background and the detection; the answer does not
 * depend on it.
 *
 * Throws IllegalArgumentException, as [FlightFit.fit] does, when the track is
 * too short to fit or the fitted flight never reaches the floor.
 *
 * Mirrors courtcmd/pipeline.py (analyse), without the ECC corner refinement.
 */
fun analyse(
    backgroundSamples: List<GrayFrame>,
    frames: Sequence<Pair<Int, GrayFrame>>,
    fps: Double,
    cam: CameraPose,
    mode: Mode = Mode.DOUBLES,
    vt: Double = Physics.DEFAULT_VT,
    exposureS: Double = 0.0,
    threads: Int = 1,
): ClipAnalysis {
    val background = Lighting.background(backgroundSamples, threads)
    val pipeline = FollowPipeline(background, fps, threads)
    for ((index, frame) in frames) pipeline.add(index, frame)
    val track = pipeline.finish()
    val (flightTrack, landingFrame) = FlightFit.splitAtLanding(track)
    val flight = FlightFit.fit(flightTrack, cam, vt, exposureS)
    val trusted = FlightFit.isTrustworthy(flight) &&
        FlightFit.approachCoverage(flightTrack) >= FlightFit.MIN_APPROACH_COVERAGE
    val call = FlightFit.call(flight, flightTrack, mode)
    return ClipAnalysis(track, flightTrack, landingFrame, flight, call, trusted, background)
}
