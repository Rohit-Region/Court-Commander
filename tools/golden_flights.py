"""Golden flight cases for the Kotlin port: run the Python fit on the sample clips and dump tracks and results.

Usage, from the project folder:
    .venv/bin/python tools/golden_flights.py golden.json
    .venv/bin/python tools/emit_golden_kotlin.py golden.json android/court/src/test/java/com/courtcommander/court/GoldenFlights.kt
"""
import json, sys, time
from pathlib import Path
import numpy as np
ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
from courtcmd import camera, court, detect, fit, lighting, physics, pipeline

S = str(ROOT / "samples") + "/"
names = ["clear_near_baseline", "drop_mid_court", "smash_just_wide", "smash_on_sideline"]
cal = json.load(open(S + "calibration.json"))
cases = []

def run(name, tr, cam, corners, exposure, vt=physics.DEFAULT_VT):
    t0 = time.time()
    fl = fit.fit_flight(tr, cam, vt=vt, exposure_s=exposure)
    dt = time.time() - t0
    x, y = (float(v) for v in fl.landing)
    cov = fl.landing_cov
    cov2 = (float(cov[0, 0]), float(cov[0, 1]), float(cov[1, 1]))
    c = court.classify(x, y, court.Mode.DOUBLES, cov)
    R, _ = __import__("cv2").Rodrigues(cam.rvec)
    return dict(name=name, fps=float(tr.fps), frames=[int(f) for f in tr.frames],
                u=[float(a) for a in tr.uv[:, 0]], v=[float(a) for a in tr.uv[:, 1]],
                width=cam.size[0], height=cam.size[1], focal=float(cam.K[0, 0]),
                corners=[[float(a) for a in p] for p in corners], vt=vt, exposure=exposure,
                landing=[x, y], cov=cov2, sigma_line=float(c.sigma_m), sigma_max=fl.landing_sigma_m,
                first_kmh=fl.first_speed_kmh, landing_speed=fl.landing_speed, rms=fl.rms_px,
                p0=fl.p0.tolist(), v0=fl.v0.tolist(), position=cam.centre().tolist(),
                verdict=c.verdict.name, trusted=bool(pipeline._trustworthy(fl)), seconds=dt)

for n in names:
    video = S + n + ".mp4"
    frames, fps = detect.read_frames(video)
    bg = lighting.background(frames)
    corners = camera.refine_corners(bg, cal["corners"])
    cam = camera.from_corners(corners, tuple(cal["size"]), None, cal["net_post_tops"])
    tr = detect.track(frames, fps, correct_lighting=True)
    ftr, _ = detect.split_at_landing(tr)
    cases.append(run(n, ftr, cam, corners, 1 / 1000))
    if n == "drop_mid_court":
        # No exposure shift, slower shuttle model.
        cases.append(run(n + "_vt65_noexp", ftr, cam, corners, 0.0, vt=6.5))
        # Stray detections far off the flight, to exercise outlier removal and refit.
        uv = ftr.uv.copy()
        for i, d in ((5, (25.0, -18.0)), (17, (-30.0, 22.0)), (30, (40.0, 10.0))):
            uv[i] += d
        cases.append(run(n + "_outliers", detect.Track(ftr.frames, uv, ftr.fps), cam, corners, 1 / 1000))
    if n == "smash_on_sideline":
        # Tapped corners straight from calibration.json, no refinement.
        cam2 = camera.from_corners(cal["corners"], tuple(cal["size"]), None, cal["net_post_tops"])
        cases.append(run(n + "_unrefined", ftr, cam2, cal["corners"], 1 / 1000))

for c in cases:
    print(c["name"], len(c["frames"]), c["landing"], c["first_kmh"], c["sigma_line"], c["rms"], c["verdict"], c["trusted"], round(c["seconds"], 2))

# Physics references.
phys = []
for p0, v0, vt in [([3, 10, 2.5], [0, -30, -5], 6.8), ([1, 2, 1.2], [5, 20, 15], 6.8), ([4, 12, 3.0], [-10, -80, -20], 6.5), ([2, 1, 0.8], [1, 8, 12], 6.9)]:
    times = [0.0, 0.004, 0.01, 0.1, 0.37, 0.8]
    pp, vv = physics.simulate(p0, v0, times, vt)
    pp2, vv2 = physics.simulate(p0, v0, times, vt, substeps=2)
    t, pc, vc = physics.floor_contact(p0, v0, vt)
    phys.append(dict(p0=p0, v0=v0, vt=vt, times=times, p=pp.tolist(), v=vv.tolist(), p2=pp2.tolist(),
                     t=t, pc=pc.tolist(), vc=vc.tolist()))
json.dump(dict(cases=cases, physics=phys), open(sys.argv[1], "w"))
