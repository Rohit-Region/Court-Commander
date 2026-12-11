"""Golden corner-refinement cases for the Kotlin port: perturb the true corners,
run camera.refine_corners, and save the inputs and results for the JVM tests.

Usage, from the project folder:
    .venv/bin/python tools/golden_refine.py

Writes android/court/src/test/resources/refine/:
    NAME.gray.gz    grey background, raw row-major bytes
    cases.txt       one case per line:
                    name background width height seconds tapped[8] python[8] truth[8]
                    (corner lists are u0 v0 u1 v1 ... in court.outline_points() order)

Backgrounds: "synth" is the clean render the Python test uses (green channel);
"clip" is lighting.background of a sample clip, with its noise and compression.
Both are seen by synth.default_camera, so the true corners are its projection.
"""
import gzip
import sys
import time
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
from courtcmd import camera, court, detect, lighting, synth  # noqa: E402

OUT = ROOT / "android/court/src/test/resources/refine"
SAMPLES = ROOT / "samples"
SEEDS = [1, 2, 3, 4]
MAX_TAP_ERROR_PX = 6.0  # about 8 cm per axis on the floor at the far baseline

cam = synth.default_camera()
truth = cam.project(np.hstack([np.asarray(court.outline_points()), np.zeros((4, 1))]))
frames, _ = detect.read_frames(str(SAMPLES / "drop_mid_court.mp4"))
backgrounds = {
    "synth": synth.render_background(cam)[:, :, 1],
    "clip": lighting.background(frames),
}

OUT.mkdir(parents=True, exist_ok=True)
lines = []
for bg_name, bg in backgrounds.items():
    (OUT / f"{bg_name}.gray.gz").write_bytes(gzip.compress(np.ascontiguousarray(bg).tobytes(), 9))
    taps = {"fixed": truth + np.array([[6, -4], [-5, 3], [4, 5], [-3, -6]])}
    for seed in SEEDS:
        rng = np.random.default_rng(seed)
        taps[f"seed{seed}"] = truth + rng.uniform(-MAX_TAP_ERROR_PX, MAX_TAP_ERROR_PX, truth.shape)
    for tap_name, tapped in taps.items():
        t0 = time.time()
        refined = np.array(camera.refine_corners(bg, tapped))
        dt = time.time() - t0
        name = f"{bg_name}_{tap_name}"
        h, w = bg.shape
        nums = [f"{x:.9f}" for a in (tapped, refined, truth) for x in a.ravel()]
        lines.append(" ".join([name, bg_name, str(w), str(h), f"{dt:.4f}"] + nums))
        print(name, "tap err", round(float(np.abs(tapped - truth).max()), 2),
              "refined err", round(float(np.abs(refined - truth).max()), 3), f"{dt:.2f}s")
(OUT / "cases.txt").write_text("\n".join(lines) + "\n")
