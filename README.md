# Court Commander: shuttle tracking pipeline (prototype)

Line calls and shuttle speed from **one phone on a tripod**. This is the
algorithm prototype in Python. It gets proven on recorded clips first, then
ported to the Android app.

## How it works

1. **Calibrate:** tap the 4 doubles-court corners and the 2 net-post tops once.
   The corners are then snapped onto the painted lines automatically (ECC
   homography alignment), so a hand tap 10 px off comes back to about 0.2 px.
2. **Detect:** background subtraction finds the shuttle in each frame, with a
   constant-velocity gate to keep the track. This is a baseline that only works
   on an empty court; see the limitations below.
3. **Fit:** a 3D flight with gravity and quadratic drag is fitted to the 2D
   pixel track. The physics resolves the depth that one camera can't see.
4. **Land:** the fitted flight's floor-contact pixel is mapped to the court
   through the refined homography. This doesn't depend on the focal length, so
   it stays accurate even when the 3D pose is slightly off.
5. **Call:** the result is IN, OUT, or TOO CLOSE TO CALL. Uncertainty is
   directional: only the error *across* the nearest line counts, because
   sliding along a sideline can't change the call.

## Results on synthetic 240 fps clips (ground truth known)

Tap noise is 3 px on all six calibration points, 3 trials per clip:

| Clip                | True margin | Across-line error | σ      | Calls               | Speed est. (true) |
| ------------------- | ----------- | ----------------- | ------ | ------------------- | ----------------- |
| Clear near baseline | +10 cm      | ≤1.9 cm           | 1.1 cm | IN ×3               | 155 to 165 (160)  |
| Drop, mid court     | +230 cm     | 0.0 cm            | 1.5 cm | IN ×3               | 88 to 93 (90)     |
| Smash, 6 cm wide    | −6 cm       | ≤0.9 cm           | 1.3 cm | OUT ×3              | 290 to 318 (300)  |
| Smash on sideline   | +2 cm       | ≤0.6 cm           | 1.3 cm | IN ×1, TOO CLOSE ×2 | 299 to 312 (300)  |

**0 wrong calls in 12 runs.** These clips prove the geometry and the fitting
maths. They don't prove detection: the renders have no players and no clutter.
Flicker and dim light are simulated separately (see limitation 6).

## Run it

```bash
python3 -m venv .venv && .venv/bin/pip install -r requirements.txt
.venv/bin/python -m pytest -q tests                       # unit + end-to-end tests
.venv/bin/python -c "from courtcmd import synth; synth.write_scenarios('samples')"
.venv/bin/python -m courtcmd.evaluate samples             # clean calibration
.venv/bin/python -m courtcmd.robustness samples 3 3       # 3 px tap noise, 3 trials
```

On a real clip:

```bash
.venv/bin/python -m courtcmd.calibrate clip.mp4 clip.cal.json
.venv/bin/python -m courtcmd clip.mp4 clip.cal.json --capture-fps 240 --mode singles
```

## Filming real clips (Motorola Razr 50 Ultra)

- **Mount high and behind the baseline**, centred if you can: about 4 m up and
  4 to 5 m back. The synthetic camera uses that setup. The whole court
  outline, both net posts and the floor around the lines must be in frame.
- **Use the highest frame rate the slow-motion mode offers at 1080p.** Check
  what the phone actually records; the Android app will read the real list
  from Camera2's `getHighSpeedVideoSizes()`.
- **Pass `--capture-fps`.** Slow-motion files are often saved with a 30 fps
  playback rate, which would make every speed come out 8× too slow.
- **Hold the phone completely still** for the whole clip. The background model
  assumes it.
- For the first real tests, keep the court empty apart from the shuttle (hand
  feeds or a feeder), so detection isn't the bottleneck yet.
- **Measure the shuttle's terminal velocity once per tube:** drop one from
  about 4 m on camera and pass it as `--vt`. Feather shuttles range from about
  6.5 to 6.9 m/s, which shifts speed estimates by up to about 6%.

## Known limitations (in priority order)

1. **Detection is a baseline.** Players and rackets will break it. Next step:
   a TrackNetV2/V3-style model trained on phone-angle footage, which replaces
   `detect.detect_candidates()` with the rest of the pipeline unchanged.
2. **Speed is measured at the first tracked frame**, not at racket contact.
   Racket occlusion usually hides the first few frames; use
   `physics.speed_at_racket()` once the hit point is known (from pose or racket
   detection).
3. **Floor contact is the cork tip, modelled as the blob centroid.** On real
   footage the centroid of a 7 cm shuttle sits a little behind the cork. This
   needs measuring on real clips against shuttles placed by hand on the lines.
4. **One camera sees the near half best.** Far-court calls have larger σ. They
   will show more TOO CLOSE results rather than wrong calls, but two phones (one
   per end) is the real fix.
5. **Calibration is per clip.** A moved tripod needs new taps.
6. **Lights that go fully dark every cycle** (100% flicker) give NO CALL.
   Flicker up to 60% and light down to 3% of normal are handled
   (`python -m courtcmd.lighting_eval OUT_DIR`).

## Layout

| File                                    | Purpose                                                                          |
| --------------------------------------- | -------------------------------------------------------------------------------- |
| `courtcmd/court.py`                     | BWF geometry, singles/doubles bounds, directional IN/OUT                         |
| `courtcmd/physics.py`                   | drag + gravity flight model, floor contact, back-extrapolation                   |
| `courtcmd/camera.py`                    | homography, focal length (metadata, posts, or homography), ECC corner refinement |
| `courtcmd/detect.py`                    | baseline shuttle detector and tracker                                            |
| `courtcmd/lighting.py`                  | flicker correction, noise-adaptive detection, lighting check                     |
| `courtcmd/coach.py`                     | placement coach: camera position, view quality, suggested move                   |
| `courtcmd/fit.py`                       | monocular 3D flight fit, landing covariance                                      |
| `courtcmd/pipeline.py`                  | CLI: clip + calibration → call and speed                                         |
| `courtcmd/server.py`                    | server for the working prototype: the phone sends rallies, gets calls            |
| `courtcmd/review.py`                    | review page: each recorded rally's call drawn over a frame of its clip           |
| `courtcmd/calibrate.py`                 | click tool for real clips                                                        |
| `courtcmd/synth.py`                     | synthetic 240 fps renders with ground truth                                      |
| `courtcmd/evaluate.py`, `robustness.py` | accuracy and tap-noise Monte Carlo                                               |
| `courtcmd/lighting_eval.py`             | calls under flicker and dim light (`--old` for the uncorrected detector)         |
