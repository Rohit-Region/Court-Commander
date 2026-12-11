"""Score the pipeline against synthetic clips that carry ground truth.

Usage: python -m courtcmd.evaluate samples/
"""

import glob
import json
import os
import sys
import time

import numpy as np

from . import court, pipeline, physics


def main(sample_dir: str = "samples") -> int:
    calib = os.path.join(sample_dir, "calibration.json")
    rows = []
    for truth_path in sorted(glob.glob(os.path.join(sample_dir, "*.truth.json"))):
        with open(truth_path) as fh:
            truth = json.load(fh)
        video = truth_path.replace(".truth.json", ".mp4")
        t0 = time.time()
        rep = pipeline.analyse(video, calib, exposure_s=1 / 1000)
        elapsed = time.time() - t0
        tx, ty = truth["landing"][:2]
        err_cm = 100 * float(np.hypot(rep.landing_xy[0] - tx, rep.landing_xy[1] - ty))
        true_call = "IN" if court.signed_margin(tx, ty, court.Mode.DOUBLES) >= 0 else "OUT"
        # The pipeline's speed is at the first tracked frame; the true flight there:
        _, vs = physics.simulate(truth["hit"], truth["v0"], [0.0])
        rows.append({
            "clip": truth["name"],
            "true_call": true_call,
            "call": rep.call.verdict.value,
            "true_margin_cm": round(100 * court.signed_margin(tx, ty, court.Mode.DOUBLES), 1),
            "landing_err_cm": round(err_cm, 1),
            "sigma_cm": round(rep.call.sigma_m * 100, 1),
            "true_speed_kmh": round(float(np.linalg.norm(vs[0])) * 3.6, 1),
            "est_speed_kmh": round(rep.first_speed_kmh, 1),
            "rms_px": round(rep.rms_px, 2),
            "tracked": rep.frames_tracked,
            "secs": round(elapsed, 1),
        })
        print(json.dumps(rows[-1]))
    wrong = [r for r in rows if r["call"] not in (r["true_call"], court.Verdict.TOO_CLOSE.value)]
    print(f"\n{len(rows)} clips, {len(wrong)} wrong calls")
    return 1 if wrong else 0


if __name__ == "__main__":
    sys.exit(main(*sys.argv[1:]))
