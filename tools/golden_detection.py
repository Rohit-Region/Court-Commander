"""Golden detection cases for the Kotlin port: run the Python lighting, detector,
tracker and pipeline, and save compact fixtures for the JVM tests.

Usage, from the project folder:
    .venv/bin/python tools/golden_detection.py

Writes android/court/src/test/resources/detect/:
    detect.json          per-frame candidates, tracks, noise, analyse results
    NAME.bg.gz           Python background, raw row-major bytes
    NAME.frames.gz       stored frames, each the byte-wise difference (mod 256)
                         from the previous stored one, so static scenes compress

Clips cannot be committed as frames, so only one sample clip is stored in full
(for the end-to-end test); the others keep their background and two frames,
plus every frame's candidates for the tracker test.
"""
import gzip
import json
import sys
import tempfile
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
from courtcmd import court, detect, lighting, pipeline, synth  # noqa: E402

OUT = ROOT / "android/court/src/test/resources/detect"
SAMPLES = ROOT / "samples"
FULL = "smash_on_sideline"
EXPOSURE = 1 / 1000


def save_frames(name, frames):
    a = np.stack(frames)
    d = np.concatenate([a[:1], (a[1:].astype(np.int16) - a[:-1]).astype(np.uint8)])
    (OUT / f"{name}.frames.gz").write_bytes(gzip.compress(d.tobytes(), 9))


def save_bg(name, bg):
    (OUT / f"{name}.bg.gz").write_bytes(gzip.compress(bg.tobytes(), 9))


def candidates(frames, bg):
    return [[[float(u), float(v), int(a)] for u, v, a in lighting.detect_candidates(f, bg)] for f in frames]


def track_dict(tr):
    return dict(frames=[int(f) for f in tr.frames], u=[float(x) for x in tr.uv[:, 0]],
                v=[float(x) for x in tr.uv[:, 1]])


def as_y(frames):
    """What a phone decoder's Y plane would hold for these frames: the decoder
    expanded limited-range BT.601 luma to full-range RGB, so undo that."""
    lut = np.round(16 + np.arange(256) * 219 / 255).astype(np.uint8)
    return [lut[f] for f in frames]


def clip_case(name, frames, fps, stored, video=None):
    bg = lighting.background(frames)
    if stored:
        save_bg(name, bg)
        save_frames(name, [frames[i] for i in stored])
    tr = detect.track(frames, fps)
    case = dict(name=name, width=int(frames[0].shape[1]), height=int(frames[0].shape[0]), fps=float(fps),
                frame_count=len(frames), stored=stored,
                noise=[float(lighting.foreground(frames[i], bg)[2]) for i in stored],
                row_gain=[[float(g) for g in lighting.row_gain(frames[i], bg)] for i in stored[:1]],
                candidates=candidates(frames, bg), track=track_dict(tr))
    if video is not None:
        rep = pipeline.analyse(video, str(SAMPLES / "calibration.json"), exposure_s=EXPOSURE,
                               refine_calibration=False)
        assert list(rep.track.frames) == case["track"]["frames"]
        case["analyse"] = dict(rep.as_dict(), margin_m=float(rep.call.margin_m), sigma_m=float(rep.call.sigma_m),
                               landing_xy=[float(v) for v in rep.landing_xy])
        ytr = detect.track(as_y(frames), fps)
        case["y_track"] = track_dict(ytr)
    lr = lighting.measure(frames, bg)
    case["measure"] = dict(flicker_depth=lr.flicker_depth, dark_frame_share=lr.dark_frame_share,
                           noise=lr.noise, advice=lr.advice)
    print(name, len(frames), "track", len(tr.frames), "cands", sum(len(c) for c in case["candidates"]),
          "measure", round(lr.flicker_depth, 3), round(lr.noise, 3), case.get("analyse", {}).get("call"))
    return case


def busiest(cands, k=2):
    """Frames with the most candidates, preferring the middle of the clip on ties."""
    mid = len(cands) / 2
    order = sorted(range(len(cands)), key=lambda i: (-len(cands[i]), abs(i - mid)))
    return sorted(order[:k])


def tiny_case():
    """A small synthetic clip with deep flicker, nearly dark rows and two
    moving blobs, so every branch of the lighting maths runs on cheap frames."""
    rng = np.random.default_rng(7)
    h, w, n = 120, 160, 30
    base = np.full((h, w), 70.0)
    base[:15] = 10.0  # dark surround above the floor, under the b > 20 cut
    base[:, 40:43] = 230.0
    base[60:62] = 225.0
    frames = []
    for i in range(n):
        gain = 1 + 0.8 * np.cos(2 * np.pi * (np.arange(h) / 70.0 + i * 0.37))
        img = base * gain[:, None]
        for (u0, v0, du, dv, r) in ((20, 30, 3.5, 2.0, 1.6), (150, 100, -2.5, -1.5, 2.2)):
            u, v = u0 + du * i, v0 + dv * i
            yy, xx = np.mgrid[:h, :w]
            img += 120 * np.exp(-((xx - u) ** 2 + (yy - v) ** 2) / (2 * r * r)) * gain[:, None]
        img += rng.normal(0, 3, img.shape)
        frames.append(np.clip(img, 0, 255).astype(np.uint8))
    return clip_case("tiny", frames, 240.0, list(range(n)))


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    cases = []
    for name in ["clear_near_baseline", "drop_mid_court", "smash_just_wide", FULL]:
        video = str(SAMPLES / f"{name}.mp4")
        frames, fps = detect.read_frames(video)
        if name == FULL:
            cases.append(clip_case(name, frames, fps, list(range(len(frames))), video))
        else:
            bg = lighting.background(frames)
            stored = busiest(candidates(frames, bg)) if name == "drop_mid_court" else []
            cases.append(clip_case(name, frames, fps, stored))
    with tempfile.TemporaryDirectory() as tmp:
        cam = synth.default_camera()
        shot = synth.Shot("drop", (2.0, 10.5, 2.5), 90, (3.8, 5.0))
        video = str(Path(tmp) / "flicker.mp4")
        synth.render_shot(shot, cam, video, exposure_s=EXPOSURE, light=0.1, flicker=0.6)
        frames, fps = detect.read_frames(video)
        bg = lighting.background(frames)
        cases.append(clip_case("flicker_dim_drop", frames, fps, busiest(candidates(frames, bg))))
    cases.append(tiny_case())
    with open(OUT / "detect.json", "w") as fh:
        json.dump(dict(cases=cases, calibration=json.load(open(SAMPLES / "calibration.json")),
                       exposure=EXPOSURE, mode=court.Mode.DOUBLES.name), fh)
    for p in sorted(OUT.iterdir()):
        print(p.name, p.stat().st_size)


if __name__ == "__main__":
    main()
