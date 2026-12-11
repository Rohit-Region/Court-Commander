"""Render synthetic high-speed footage with exact ground truth.

Real clips have no ground truth for landing position or speed, so the
pipeline is first measured against renders of the same physics model. This
proves the geometry and fitting maths, not detection robustness: there are
no players and no clutter. Mains-light flicker and dim halls can be switched
on (render_shot's light and flicker arguments).
"""

import json
from dataclasses import asdict, dataclass

import cv2
import numpy as np
from scipy.optimize import least_squares

from . import court, physics
from .camera import NET_POST_TOPS, Camera, look_at
from .sport import BADMINTON, Sport

FLOOR_BGR = (60, 120, 40)
SURROUND_BGR = (40, 40, 45)
LINE_BGR = (235, 235, 235)
SHUTTLE_RADIUS_M = 0.035


@dataclass
class Shot:
    name: str
    hit: tuple[float, float, float]
    speed_kmh: float
    target: tuple[float, float]  # intended floor landing (x, y)


@dataclass
class Truth:
    name: str
    hit: list[float]
    v0: list[float]
    speed_kmh: float
    landing: list[float]
    landing_time_s: float
    hit_frame: int


def aim(hit, speed_ms: float, target, vt: float = physics.DEFAULT_VT) -> np.ndarray:
    """Velocity vector of the given speed whose flight lands on target."""
    hit = np.asarray(hit, float)
    d = np.asarray([target[0] - hit[0], target[1] - hit[1]])
    yaw0 = np.arctan2(d[1], d[0])

    def vel(angles):
        yaw, pitch = angles
        return speed_ms * np.array([np.cos(pitch) * np.cos(yaw), np.cos(pitch) * np.sin(yaw), np.sin(pitch)])

    def resid(angles):
        hitp = physics.floor_contact(hit, vel(angles), vt, dt=1 / 1200)
        if hitp is None:
            return [10.0, 10.0]
        return hitp[1][:2] - np.asarray(target)

    best = None
    for pitch0 in (-0.5, -0.2, 0.1, 0.5, 0.9):
        sol = least_squares(resid, [yaw0, pitch0], diff_step=1e-4)
        if best is None or sol.cost < best.cost:
            best = sol
    return vel(best.x)


def default_camera(size=(1920, 1080), sport: Sport = BADMINTON) -> Camera:
    # Tripod 4 m high (e.g. on a balcony or tall stand), 5 m behind the near baseline, centred.
    x = sport.width / 2
    return look_at([x, -5.0, 4.0], [x, 5.5, 0.0], size, hfov_deg=70)


def render_background(cam: Camera, sport: Sport = BADMINTON) -> np.ndarray:
    w, h = cam.size
    img = np.full((h, w, 3), SURROUND_BGR, np.uint8)
    margin = 2.0
    W, L = sport.width, sport.length
    floor = [(-margin, -margin), (W + margin, -margin), (W + margin, L + margin), (-margin, L + margin)]
    _fill_floor_poly(img, cam, floor, FLOOR_BGR)
    for x0, y0, x1, y1 in court.line_rects(sport):
        _fill_floor_poly(img, cam, [(x0, y0), (x1, y0), (x1, y1), (x0, y1)], LINE_BGR)
    (xl, y, z), (xr, _, _) = sport.net_post_tops
    posts = cam.project(np.array([[xl, y, 0], [xl, y, z], [xr, y, 0], [xr, y, z]]))
    p = posts.astype(int)
    cv2.line(img, tuple(p[0]), tuple(p[1]), (200, 200, 200), 3, cv2.LINE_AA)
    cv2.line(img, tuple(p[2]), tuple(p[3]), (200, 200, 200), 3, cv2.LINE_AA)
    cv2.line(img, tuple(p[1]), tuple(p[3]), (220, 220, 220), 2, cv2.LINE_AA)
    return img


def _fill_floor_poly(img, cam: Camera, pts2d, colour):
    pts3 = np.hstack([np.asarray(pts2d, float), np.zeros((len(pts2d), 1))])
    poly = cam.project(pts3)
    cv2.fillPoly(img, [np.round(poly * 16).astype(np.int32)], colour, cv2.LINE_AA, shift=4)


def render_shot(shot: Shot, cam: Camera, out_path: str, fps: int = 240, exposure_s: float = 1 / 1000,
                lead_frames: int = 12, tail_frames: int = 24, noise_sigma: float = 3.0,
                seed: int = 0, vt: float = physics.DEFAULT_VT, light: float = 1.0,
                flicker: float = 0.0, mains_hz: float = 50.0, readout_s: float = 0.003) -> Truth:
    """light: hall brightness relative to a well-lit court. The camera's gain
    makes up the level, so dimmer means noisier, not darker.
    flicker: depth of the light's ripple at twice the mains frequency (0 = steady,
    1 = goes fully dark each cycle). Rows are exposed readout_s apart (rolling
    shutter), so flicker shows as horizontal bands that change every frame."""
    rng = np.random.default_rng(seed)
    noise_sigma = noise_sigma / np.sqrt(light)
    flicker_phase = rng.uniform(0, 1 / (2 * mains_hz))
    speed = shot.speed_kmh / 3.6
    v0 = aim(shot.hit, speed, shot.target, vt)
    t_land, p_land, _ = physics.floor_contact(shot.hit, v0, vt)
    bg = render_background(cam)
    w, h = cam.size
    writer = cv2.VideoWriter(out_path, cv2.VideoWriter_fourcc(*"mp4v"), fps, (w, h))
    n_flight = int(np.ceil(t_land * fps))
    f = cam.K[0, 0]
    centre = cam.centre()
    for i in range(lead_frames + n_flight + tail_frames):
        frame = bg.copy()
        t = (i - lead_frames) / fps
        if t >= 0:
            sub_t = np.clip(np.linspace(t, t + exposure_s, 6), 0, t_land)
            pts, _ = physics.simulate(shot.hit, v0, sub_t, vt, substeps=2)
            pts[:, 2] = np.maximum(pts[:, 2], 0.0)
            uv = cam.project(pts)
            depth = np.linalg.norm(pts[0] - centre)
            r = max(1.5, SHUTTLE_RADIUS_M * f / depth)
            for a, b in zip(uv[:-1], uv[1:]):
                cv2.line(frame, _i(a), _i(b), (250, 250, 250), max(1, int(round(2 * r))), cv2.LINE_AA)
            cv2.circle(frame, _i(uv[-1]), int(round(r)), (250, 250, 250), -1, cv2.LINE_AA)
        lit = frame.astype(np.float32)
        if flicker:
            row_t = i / fps + flicker_phase + np.arange(h) / h * readout_s
            lit *= _flicker_gain(row_t, exposure_s, flicker, mains_hz)[:, None, None]
        noisy = lit + rng.normal(0, noise_sigma, frame.shape)
        writer.write(np.clip(noisy, 0, 255).astype(np.uint8))
    writer.release()
    return Truth(shot.name, list(shot.hit), v0.tolist(), shot.speed_kmh, p_land.tolist(),
                 float(t_land), lead_frames)


def _flicker_gain(t, exposure_s, depth, mains_hz):
    """Light collected over [t, t + exposure], relative to the mean, for 1 + depth*cos(2*pi*2*mains*t)."""
    w = 2 * np.pi * 2 * mains_hz
    if exposure_s <= 0:
        return 1 + depth * np.cos(w * t)
    return 1 + depth * (np.sin(w * (t + exposure_s)) - np.sin(w * t)) / (w * exposure_s)


def _i(p):
    return int(round(p[0])), int(round(p[1]))


SCENARIOS = [
    # Far-court player smashes cross-court onto the near doubles sideline (line edge at x = 0).
    Shot("smash_on_sideline", (4.6, 11.2, 2.7), 300, (0.02, 3.0)),
    # Same smash, 6 cm wide: clearly out at the line-call level.
    Shot("smash_just_wide", (4.6, 11.2, 2.7), 300, (-0.06, 3.0)),
    # Clear dropping near the near baseline, inside by 10 cm.
    Shot("clear_near_baseline", (3.0, 12.0, 2.4), 160, (2.5, 0.10)),
    # Net-area drop, comfortably in.
    Shot("drop_mid_court", (2.0, 10.5, 2.5), 90, (3.8, 5.0)),
]


def write_scenarios(out_dir: str, fps: int = 240) -> list[str]:
    import os
    os.makedirs(out_dir, exist_ok=True)
    cam = default_camera()
    corners = cam.project(np.hstack([np.asarray(court.outline_points()), np.zeros((4, 1))]))
    calib = {"size": list(cam.size), "corners": corners.round(2).tolist(),
             "net_post_tops": cam.project(NET_POST_TOPS).round(2).tolist()}
    with open(os.path.join(out_dir, "calibration.json"), "w") as fh:
        json.dump(calib, fh, indent=2)
    paths = []
    for i, shot in enumerate(SCENARIOS):
        path = os.path.join(out_dir, f"{shot.name}.mp4")
        truth = render_shot(shot, cam, path, fps=fps, seed=i)
        with open(os.path.join(out_dir, f"{shot.name}.truth.json"), "w") as fh:
            json.dump(asdict(truth), fh, indent=2)
        paths.append(path)
    return paths


@dataclass
class DropTruth:
    xy: list[float]
    height_m: float
    vt: float
    fps: float           # true capture rate
    label_fps: float     # rate written into the file's header
    release_frame: int
    landing_time_s: float


def render_drop(cam: Camera, out_path: str, xy=(3.05, 1.0), height_m: float = 2.0,
                vt: float = physics.DEFAULT_VT, fps: float = 240, label_fps: float | None = None,
                hold_s: float = 0.1, rest_s: float = 0.25, exposure_s: float = 1 / 1000,
                noise_sigma: float = 3.0, seed: int = 0) -> DropTruth:
    """A shuttle held still at height_m above floor point xy, released from rest, falling
    straight down and lying where it lands.

    label_fps is the rate written into the file: set it lower than fps to mimic a
    phone that saves 240 fps slow motion as a 30 fps video. The hand is not drawn.
    """
    rng = np.random.default_rng(seed)
    label_fps = label_fps or fps
    t_land = _fall_time(height_m, vt)
    hold = int(round(hold_s * fps))
    n = hold + int(np.ceil(t_land * fps)) + int(round(rest_s * fps))
    bg = render_background(cam)
    w, h = cam.size
    writer = cv2.VideoWriter(out_path, cv2.VideoWriter_fourcc(*"mp4v"), label_fps, (w, h))
    f = cam.K[0, 0]
    for i in range(n):
        frame = bg.copy()
        t = np.linspace(i / fps, i / fps + exposure_s, 6) - hold / fps
        z = np.maximum(height_m - physics.fall_distance(np.maximum(t, 0.0), vt), 0.0)
        pts = np.column_stack([np.full(6, xy[0]), np.full(6, xy[1]), z])
        uv = cam.project(pts)
        r = max(1.5, SHUTTLE_RADIUS_M * f / np.linalg.norm(pts[0] - cam.centre()))
        for a, b in zip(uv[:-1], uv[1:]):
            cv2.line(frame, _i(a), _i(b), (250, 250, 250), max(1, int(round(2 * r))), cv2.LINE_AA)
        cv2.circle(frame, _i(uv[-1]), int(round(r)), (250, 250, 250), -1, cv2.LINE_AA)
        noisy = frame.astype(np.float32) + rng.normal(0, noise_sigma, frame.shape)
        writer.write(np.clip(noisy, 0, 255).astype(np.uint8))
    writer.release()
    return DropTruth(list(xy), height_m, vt, float(fps), float(label_fps), hold, float(t_land))


def _fall_time(height_m: float, vt: float, g: float = physics.G) -> float:
    # Inverse of physics.fall_distance.
    return vt / g * np.arccosh(np.exp(height_m * g / vt**2))
