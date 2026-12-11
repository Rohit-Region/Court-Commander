"""Drop self-check: one shuttle dropped in view at the start of a session.

Usage:
    python -m courtcmd.selfcheck CLIP.mp4 CALIBRATION.json [--capture-fps 240]

A dropped shuttle must start falling at g. If the video's timestamps are
wrong (phones often save 240 fps slow motion with a 30 fps header) the fall
looks 64x too gentle, which gives the true rate away. The end of the fall
measures this tube's terminal velocity vt, which the flight fit needs.

One camera gives no depth, but the drop is vertical and ends on the floor:
the resting point fixes (x, y) on the court, and every earlier pixel then
gives a height on that vertical line. The heights are fitted with the
closed-form vertical fall, z(t) = z0 - (vt^2 / g) ln cosh(g (t - t0) / vt),
first with g free (to check the clock), then with g fixed (for vt).

A clip whose timestamps run s times too slowly looks exactly like a fall
with g / s^2 and vt / s, so the g-free fit reads the clock error straight off.
"""

import argparse
import json
from dataclasses import asdict, dataclass

import cv2
import numpy as np
from scipy.optimize import least_squares

from . import camera, detect, lighting, physics, pipeline


@dataclass
class DropReport:
    fps_used: float              # rate the frames were timed with
    g_measured: float            # m/s^2, from the g-free fit at fps_used
    fps_suggested: float | None  # the true rate, when g is off by a clean factor
    vt: float                    # terminal velocity, m/s, at the true rate
    vt_sigma: float
    rms_m: float                 # height residual of the drag fit
    ok: bool
    message: str


G_TOLERANCE = 0.10       # relative; a wrong rate is off by 44% or more (25 vs 30 fps)
MIN_DROP_M = 0.9         # shorter falls stay far below vt, so vt is poorly fixed
MIN_FALL_POINTS = 8
MAX_RMS_M = 0.03
MAX_VT_SIGMA = 0.3
FIT_SCALE_M = 0.03       # soft_l1 scale: residuals beyond a few cm are treated as outliers
FEATHER_VT = (6.3, 7.1)
STANDARD_FPS = (24, 25, 30, 48, 50, 60, 90, 100, 120, 180, 200, 240, 360, 480, 960)
_CLOCK_GUESSES = (1 / 8, 1 / 4, 1 / 2, 1, 2, 4, 8)


def drop_check(video: str, calibration: str, capture_fps: float | None = None) -> DropReport:
    frames, file_fps = detect.read_frames(video)
    logged = pipeline.frame_log(video)
    fps = capture_fps or (logged and logged[0]) or file_fps
    bg = lighting.background(frames)
    cam = camera.load(calibration, bg)
    tr = detect.track(frames, fps)
    flight = until_rest(tr)
    if flight is None:
        return _fail(fps, "The shuttle was not seen lying still on the floor. Drop it where the "
                          "camera can see it land, and let it settle for a moment.")
    return fit_drop(flight.frames, flight.uv, fps, cam)


def until_rest(tr: detect.Track, still_px: float = 1.0, still_frames: int = 4) -> detect.Track | None:
    """The track up to the first frame of the shuttle lying on the floor, or None.

    detect.split_at_landing stops at the first still stretch, which here is
    the shuttle held before release, so the rest is found from the end.
    """
    if len(tr.frames) < still_frames + 2:
        return None
    step = np.linalg.norm(np.diff(tr.uv, axis=0), axis=1)
    i = len(step)
    while i > 0 and step[i - 1] < still_px:
        i -= 1
    if len(step) - i < still_frames:
        return None
    return detect.Track(tr.frames[:i + 1], tr.uv[:i + 1], tr.fps)


def heights(uv: np.ndarray, cam: camera.Camera) -> tuple[np.ndarray, np.ndarray]:
    """Floor point under the drop (the last pixel, where the shuttle lies) and the
    height of every pixel on the vertical line above it.

    Each height is the point of that vertical line closest to the pixel's ray.
    """
    uv = np.asarray(uv, dtype=float).reshape(-1, 2)
    xy = cam.image_to_floor(uv[-1])[0]
    R, _ = cv2.Rodrigues(cam.rvec)
    rays = (R.T @ np.linalg.inv(cam.K) @ np.column_stack([uv, np.ones(len(uv))]).T).T
    rays /= np.linalg.norm(rays, axis=1, keepdims=True)
    w = cam.centre() - np.array([xy[0], xy[1], 0.0])
    dz = rays[:, 2]
    return xy, (w[2] - dz * (rays @ w)) / (1 - dz**2)


def fit_drop(frames, uv, fps: float, cam: camera.Camera) -> DropReport:
    """frames, uv: the shuttle's track from before release until it lies on the floor
    (the last point must be the resting one)."""
    frames = np.asarray(frames)
    if len(frames) < MIN_FALL_POINTS + 2:
        return _fail(fps, "The shuttle was tracked in too few frames. Drop it in clear view of the camera.")
    _, z = heights(uv, cam)
    t = (frames[:-1] - frames[0]) / fps
    z = z[:-1]
    # The last airborne frames can already be touching the floor.
    keep = z > 0.02
    t, z = t[keep], z[keep]
    if len(t) < MIN_FALL_POINTS:
        return _fail(fps, "The shuttle was tracked in too few frames. Drop it in clear view of the camera.")

    free = _best_fit(t, z, None)
    g_measured = free.x[3]
    clock = np.sqrt(physics.G / g_measured)  # true fps / fps_used
    fps_suggested = None
    true_fps = fps
    clock_ok = abs(g_measured / physics.G - 1) < G_TOLERANCE
    if not clock_ok:
        fps_suggested = _standard_rate(fps * clock)
        true_fps = fps_suggested or fps
    # g fixed at its true value: the clock is now known, so only z0, t0 and vt remain.
    scale = fps / true_fps
    fixed = _best_fit(t * scale, z, physics.G)
    vt = float(fixed.x[2])
    vt_sigma = _sigma(fixed, 2)
    rms = float(np.sqrt(np.mean((fixed.fun) ** 2)))
    z0, t0 = fixed.x[0], fixed.x[1]
    n_fall = int(np.sum(t * scale > t0))
    drop = z0 - float(np.min(z))
    return _verdict(fps, float(g_measured), fps_suggested, clock_ok, vt, vt_sigma, rms, n_fall, drop)


def _model(p, t, g):
    z0, t0, vt = p[:3]
    g = p[3] if g is None else g
    return z0 - physics.fall_distance(np.maximum(t - t0, 0.0), vt, g)


def _best_fit(t, z, g):
    """Least squares over (z0, t0, vt[, g]), started from every plausible clock error,
    because a 64x error in g is far outside the reach of a local fit."""
    span = t[-1] - t[0]
    z0 = float(np.median(z[:3]))
    # Release: the last frame still within 2 cm of the hold height.
    t0 = float(t[np.nonzero(z > z0 - 0.02)[0][-1]])
    lower = [0.2, t[0] - span, 0.05]
    upper = [5.0, t[-1], 200.0]
    best = None
    for s in ([1.0] if g is not None else _CLOCK_GUESSES):
        x0 = [z0, t0, physics.DEFAULT_VT / s]
        lo, hi, xs = list(lower), list(upper), [0.1, span / 10, x0[2]]
        if g is None:
            x0.append(physics.G / s**2)
            lo.append(0.01)
            hi.append(10_000.0)
            xs.append(x0[3])
        x0 = np.clip(x0, lo, hi)
        sol = least_squares(lambda p: _model(p, t, g) - z, x0, bounds=(lo, hi), x_scale=xs,
                            loss="soft_l1", f_scale=FIT_SCALE_M, ftol=1e-12, xtol=1e-12, gtol=1e-12)
        if best is None or sol.cost < best.cost:
            best = sol
    return best


def _sigma(sol, i) -> float:
    m, n = sol.jac.shape
    if m <= n:
        return float("inf")
    try:
        cov = np.linalg.inv(sol.jac.T @ sol.jac) * (2 * sol.cost / (m - n))
    except np.linalg.LinAlgError:
        return float("inf")
    return float(np.sqrt(max(cov[i, i], 0.0)))


def _standard_rate(fps: float) -> float | None:
    best = min(STANDARD_FPS, key=lambda r: abs(r / fps - 1))
    return float(best) if abs(best / fps - 1) < 0.04 else None


def _verdict(fps, g, fps_suggested, clock_ok, vt, vt_sigma, rms, n_fall, drop) -> DropReport:
    def report(ok, msg):
        return DropReport(fps, g, fps_suggested, vt, vt_sigma, rms, ok, msg)

    if n_fall < MIN_FALL_POINTS or drop < MIN_DROP_M:
        return report(False, f"The fall was too short to measure ({drop:.1f} m seen). Drop the shuttle "
                             f"from about 2 m, held at arm's length above your head.")
    if rms > MAX_RMS_M:
        return report(False, f"The fall does not fit a falling shuttle ({rms * 100:.0f} cm off). Drop it "
                             "straight down from rest, away from players and other movement.")
    vt_text = f"Shuttle terminal speed {vt:.1f} m/s"
    if FEATHER_VT[0] <= vt <= FEATHER_VT[1]:
        vt_text += " (feather)"
    if not clock_ok:
        if fps_suggested is None:
            return report(False, f"The shuttle fell at {g:.1f} m/s^2 instead of {physics.G}. Check the court "
                                 "corners in the calibration and repeat the drop.")
        return report(False, f"Frame rate wrong: the video says {fps:g} fps but the shuttle fell as if filmed "
                             f"at {fps_suggested:g} fps. Use {fps_suggested:g} fps for this phone. "
                             f"{vt_text} at {fps_suggested:g} fps.")
    if vt_sigma > MAX_VT_SIGMA:
        return report(False, f"Frame rate confirmed: {fps:g} fps. Terminal speed uncertain "
                             f"({vt:.1f} +/- {vt_sigma:.1f} m/s); drop from higher, nearer the camera.")
    return report(True, f"Frame rate confirmed: {fps:g} fps. {vt_text}.")


def _fail(fps, msg) -> DropReport:
    nan = float("nan")
    return DropReport(float(fps), nan, None, nan, nan, nan, False, msg)


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("video")
    ap.add_argument("calibration")
    ap.add_argument("--capture-fps", type=float, help="override the frame rate from the file or frame log")
    args = ap.parse_args(argv)
    rep = drop_check(args.video, args.calibration, args.capture_fps)
    print(json.dumps(asdict(rep), indent=2))


if __name__ == "__main__":
    main()
