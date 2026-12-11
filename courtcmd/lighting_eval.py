"""Line calls and speed under flicker and dim light, on synthetic clips.

Usage: python -m courtcmd.lighting_eval OUT_DIR [--old]

Renders every scenario under each lighting condition, then runs the pipeline.
--old runs the detector without lighting correction, for comparison.
"""

import json
import os
import sys

import numpy as np

from . import court, physics, pipeline, synth

CONDITIONS = [
    # (label, light, flicker)
    ("bright, steady", 1.0, 0.0),
    ("tube lights, 30% flicker", 1.0, 0.3),
    ("cheap LEDs, 60% flicker", 1.0, 0.6),
    ("worst LEDs, 100% flicker", 1.0, 1.0),
    ("dim (10% light)", 0.1, 0.0),
    ("very dim (3% light)", 0.03, 0.0),
    ("dim + 60% flicker", 0.1, 0.6),
]


def main(out_dir: str, *flags: str) -> int:
    fix = "--old" not in flags
    os.makedirs(out_dir, exist_ok=True)
    cam = synth.default_camera()
    calib = os.path.join(out_dir, "calibration.json")
    if not os.path.exists(calib):
        synth.write_scenarios(out_dir)  # also writes the calibration
    wrong = 0
    for label, light, flicker in CONDITIONS:
        print(f"== {label}")
        for i, shot in enumerate(synth.SCENARIOS):
            video = os.path.join(out_dir, f"{shot.name}_L{light}_F{flicker}.mp4")
            truth = synth.render_shot(shot, cam, video, seed=i, light=light, flicker=flicker)
            tx, ty = truth.landing[:2]
            true_call = "IN" if court.signed_margin(tx, ty, court.Mode.DOUBLES) >= 0 else "OUT"
            _, vs = physics.simulate(truth.hit, truth.v0, [0.0])
            try:
                rep = pipeline.analyse(video, calib, exposure_s=1 / 1000, correct_lighting=fix)
                call = rep.call.verdict.value
                err = 100 * float(np.hypot(rep.landing_xy[0] - tx, rep.landing_xy[1] - ty))
                speed = rep.first_speed_kmh
                tracked = rep.frames_tracked
            except Exception as exc:  # a failed fit is a NO CALL, not a crash
                call, err, speed, tracked = f"NO CALL ({type(exc).__name__})", float("nan"), None, 0
            bad = call in ("IN", "OUT") and call != true_call
            wrong += bad
            print(f"  {shot.name:20s} true={true_call:3s} call={call:28s} err={err:6.1f}cm "
                  f"speed={'n/a' if speed is None else round(speed)} (true {round(np.linalg.norm(vs[0]) * 3.6)}) "
                  f"tracked={tracked}{'  WRONG' if bad else ''}")
            os.remove(video)
    print(f"\n{'with' if fix else 'without'} lighting correction: {wrong} wrong calls")
    return 1 if wrong else 0


if __name__ == "__main__":
    sys.exit(main(*sys.argv[1:]))
