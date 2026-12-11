"""Analyse one clip: track the shuttle, fit its flight, call the landing.

Usage:
    python -m courtcmd.pipeline CLIP.mp4 CALIBRATION.json [--mode singles|doubles]
        [--capture-fps 240] [--vt 6.8] [--exposure 0.001]

--capture-fps matters for phone slow-motion files: many are saved with a
30 fps playback rate even though they were captured at 240 fps, and every
speed would come out 8x too slow.
"""

import argparse
import json
from dataclasses import dataclass, field

import numpy as np

from . import camera, court, detect, fit, lighting, physics


@dataclass
class Report:
    frames_tracked: int
    landing_frame: int | None
    landing_xy: tuple[float, float]
    call: court.Call
    first_speed_kmh: float | None
    landing_speed_kmh: float | None
    rms_px: float
    speed_label: str | None = None  # how first_speed_kmh relates to the speed off the racket
    flight_xyz: np.ndarray | None = None  # points along the fitted flight, for the app's 3D replay
    # What the call was made from, for review pages; left out of as_dict.
    track: detect.Track | None = field(default=None, repr=False)
    cam: camera.Camera | None = field(default=None, repr=False)
    background: np.ndarray | None = field(default=None, repr=False)

    def as_dict(self) -> dict:
        return {
            "frames_tracked": self.frames_tracked,
            "landing_frame": self.landing_frame,
            "landing_xy_m": [round(v, 4) for v in self.landing_xy],
            "call": self.call.verdict.value,
            "margin_cm": round(self.call.margin_m * 100, 1),
            "sigma_cm": round(self.call.sigma_m * 100, 1),
            "first_speed_kmh": _r(self.first_speed_kmh),
            "speed_label": self.speed_label,
            "landing_speed_kmh": _r(self.landing_speed_kmh),
            "reprojection_rms_px": round(self.rms_px, 2),
            "flight_xyz_m": None if self.flight_xyz is None else [round(float(v), 3) for v in self.flight_xyz.ravel()],
        }


def analyse(video: str, calibration: str, mode: court.Mode = court.Mode.DOUBLES,
            capture_fps: float | None = None, vt: float = physics.DEFAULT_VT,
            exposure_s: float = 0.0, refine_calibration: bool = True,
            correct_lighting: bool = True) -> Report:
    frames, file_fps = detect.read_frames(video)
    logged = frame_log(video)
    fps = capture_fps or (logged and logged[0]) or file_fps
    if not exposure_s and logged:
        exposure_s = logged[1]
    bg = lighting.background(frames) if correct_lighting else detect.background(frames)
    cam = camera.load(calibration, bg if refine_calibration else None)
    tr = detect.track(frames, fps, correct_lighting=correct_lighting)
    flight_tr, landing_frame = detect.split_at_landing(tr)
    flight = fit.fit_flight(flight_tr, cam, vt=vt, exposure_s=exposure_s)
    x, y = (float(v) for v in flight.landing)
    if _trustworthy(flight) and _approach_coverage(flight_tr) >= MIN_APPROACH_COVERAGE:
        call = court.classify(x, y, mode, flight.landing_cov)
        first, landing = flight.first_speed_kmh, flight.landing_speed * 3.6
        label = speed_label(flight, flight_tr, cam.size, vt)
    else:
        call = court.Call(court.Verdict.NO_CALL, court.signed_margin(x, y, mode), flight.landing_sigma_m)
        first = landing = label = None
    return Report(len(tr.frames), landing_frame, (x, y), call, first, landing, flight.rms_px, label,
                  physics.flight_path(flight.p0, flight.v0, vt), track=tr, cam=cam, background=bg)


def frame_log(video: str) -> tuple[float, float] | None:
    """(true fps, shutter seconds) from the Android app's NAME.frames.csv beside NAME.mp4.

    Sensor timestamps give the real capture rate even when the file header
    says 30 fps, and the logged exposure is what the camera actually used.
    """
    import csv
    import os

    path = os.path.splitext(video)[0] + ".frames.csv"
    if not os.path.exists(path):
        return None
    with open(path) as fh:
        rows = [r for r in csv.DictReader(fh) if r["sensor_timestamp_ns"]]
    if len(rows) < 3:
        return None
    # Slow-motion results arrive in batches and can be logged slightly out of order.
    ts = np.sort(np.array([int(r["sensor_timestamp_ns"]) for r in rows], dtype=np.int64))
    # Some drivers report each slow-motion frame twice, a few microseconds apart.
    ts = ts[np.concatenate(([True], np.diff(ts) > 1_000_000))]
    if len(ts) < 3:
        return None
    exposures = [int(r["exposure_ns"]) for r in rows if r["exposure_ns"]]
    fps = 1e9 / float(np.median(np.diff(ts)))
    return fps, (float(np.median(exposures)) / 1e9 if exposures else 0.0)


def _r(v):
    return None if v is None else round(v, 1)


MIN_APPROACH_COVERAGE = 0.85
APPROACH_FRAMES = 30


def _approach_coverage(tr: detect.Track) -> float:
    """Share of the last frames before landing that hold a detection.

    The approach decides the call. Gaps there mean the shuttle was lost
    (lights fully off each cycle, say), and the fit's error bar then
    understates the real error, so the call is refused.
    """
    last = tr.frames[-1]
    return float(np.sum(tr.frames > last - APPROACH_FRAMES)) / APPROACH_FRAMES


def _trustworthy(flight: fit.Flight) -> bool:
    # A good fit reprojects within a pixel or two, lands with a finite error bar,
    # and starts no faster than the world-record smash (565 km/h).
    return (flight.rms_px < 3.0 and np.all(np.isfinite(flight.landing_cov))
            and flight.landing_sigma_m < 0.25 and flight.first_speed_kmh < 600)


# Speed labels. The reported speed is the fitted speed at the first tracked
# frame, not at the racket. Drag (dv/dt = -k v^2 once v is well above terminal
# velocity) only ever slows a fast shuttle, so the racket speed is the reported
# one plus whatever was lost between contact and the first frame:
#   - Hit in view: the shuttle was not seen before its first frame although
#     the camera was rolling and that spot was on screen, so contact happened
#     at most one frame interval earlier. The worst-case loss over that interval
#     is exp(k v / fps) - 1 (physics.speed_at_racket over v / fps metres).
#     Within EXACT_MAX_LOSS, and with a fit that follows the pixels to detector
#     noise, the number is the racket speed: "exact". A coarser frame rate or
#     a ragged fit leaves it close but not exact: "approx".
#   - Hit out of view: the clip started with the shuttle already flying, or it
#     first appeared at the image edge. Time since contact is unknown, so no
#     correction can be bounded, but since the shuttle only slowed down the
#     racket speed was at least the reported one: "at_least". That needs the
#     first speed above terminal velocity; below it gravity can speed the
#     shuttle up, so the bound fails and the label falls back to "approx".
EXACT_MAX_LOSS = 0.10
EXACT_MAX_RMS_PX = 1.5
# A track starting this close to the clip start may have begun before it.
START_GUARD_FRAMES = 3
# A first point this many frames of travel from the image edge may have come in from outside.
EDGE_GUARD_FRAMES = 2.0


def speed_label(flight: fit.Flight, tr: detect.Track, image_size, vt: float = physics.DEFAULT_VT) -> str:
    """"exact", "approx" or "at_least" for flight.first_speed_kmh; tr is the fitted track."""
    speed = float(np.linalg.norm(flight.v0))
    if _hit_out_of_view(tr, image_size):
        return "at_least" if speed > vt else "approx"
    loss = physics.speed_at_racket(speed, speed / tr.fps, vt) / speed - 1
    return "exact" if loss <= EXACT_MAX_LOSS and flight.rms_px <= EXACT_MAX_RMS_PX else "approx"


def _hit_out_of_view(tr: detect.Track, image_size) -> bool:
    if tr.frames[0] < START_GUARD_FRAMES:
        return True
    u, v = tr.uv[0]
    w, h = image_size
    edge_px = min(u, v, w - u, h - v)
    step_px = np.linalg.norm(tr.uv[1] - tr.uv[0]) / (tr.frames[1] - tr.frames[0])
    return edge_px < EDGE_GUARD_FRAMES * step_px


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("video")
    ap.add_argument("calibration")
    ap.add_argument("--mode", choices=[m.value for m in court.Mode], default="doubles")
    ap.add_argument("--capture-fps", type=float)
    ap.add_argument("--vt", type=float, default=physics.DEFAULT_VT, help="shuttle terminal velocity, m/s")
    ap.add_argument("--exposure", type=float, default=0.0, help="shutter time in seconds, if known")
    ap.add_argument("--no-refine", action="store_true", help="use the tapped corners as-is")
    ap.add_argument("--no-lighting-fix", action="store_true", help="skip flicker and noise correction")
    args = ap.parse_args(argv)
    rep = analyse(args.video, args.calibration, court.Mode(args.mode), args.capture_fps, args.vt,
                  args.exposure, refine_calibration=not args.no_refine,
                  correct_lighting=not args.no_lighting_fix)
    print(json.dumps(rep.as_dict(), indent=2))


if __name__ == "__main__":
    main()
