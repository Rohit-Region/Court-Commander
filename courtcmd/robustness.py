"""Monte Carlo check: how often does hand-tap calibration error flip a call?

Usage: python -m courtcmd.robustness samples/ [tap_sigma_px] [trials]
"""

import copy
import glob
import json
import os
import sys
import tempfile

import numpy as np

from . import court, pipeline


def main(sample_dir="samples", tap_sigma=3.0, trials=3) -> int:
    tap_sigma, trials = float(tap_sigma), int(trials)
    with open(os.path.join(sample_dir, "calibration.json")) as fh:
        cal = json.load(fh)
    rng = np.random.default_rng(0)
    wrong = total = 0
    for truth_path in sorted(glob.glob(os.path.join(sample_dir, "*.truth.json"))):
        with open(truth_path) as fh:
            truth = json.load(fh)
        tx, ty = truth["landing"][:2]
        true_call = "IN" if court.signed_margin(tx, ty, court.Mode.DOUBLES) >= 0 else "OUT"
        for _ in range(trials):
            noisy = copy.deepcopy(cal)
            for key in ("corners", "net_post_tops"):
                noisy[key] = (np.array(cal[key]) + rng.normal(0, tap_sigma, np.shape(cal[key]))).tolist()
            with tempfile.NamedTemporaryFile("w", suffix=".json", delete=False) as fh:
                json.dump(noisy, fh)
            rep = pipeline.analyse(truth_path.replace(".truth.json", ".mp4"), fh.name, exposure_s=1 / 1000)
            os.unlink(fh.name)
            true_margin = court.signed_margin(tx, ty, court.Mode.DOUBLES)
            err = 100 * (rep.call.margin_m - true_margin)  # error across the line that decides the call
            call = rep.call.verdict.value
            bad = call in ("IN", "OUT") and call != true_call
            wrong += bad
            total += 1
            print(f"{truth['name']:22s} true={true_call:3s} call={call:26s} line_err={err:+6.1f}cm "
                  f"sigma={rep.call.sigma_m * 100:5.1f}cm speed={_fmt(rep.first_speed_kmh)} (true {truth['speed_kmh']})"
                  + ("  <-- WRONG" if bad else ""))
    print(f"\n{total} runs at tap sigma {tap_sigma}px: {wrong} wrong calls")
    return 1 if wrong else 0


def _fmt(v):
    return "n/a" if v is None else f"{v:.0f}km/h"


if __name__ == "__main__":
    sys.exit(main(*sys.argv[1:]))
