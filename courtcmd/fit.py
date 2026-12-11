"""Fit a 3D drag-and-gravity flight to a 2D pixel track from one camera.

A single image track cannot say how far away the shuttle is. The physics
model removes that ambiguity: only one starting position and velocity make
the projected curve bend and slow down the way the pixels do. The landing
point comes from where the fitted flight meets the floor, which is more
accurate than any single frame because a fast shuttle moves 10+ cm per frame
even at 240 fps.
"""

from dataclasses import dataclass

import cv2
import numpy as np
from scipy.optimize import least_squares

from . import physics
from .camera import Camera
from .detect import Track


@dataclass
class Flight:
    p0: np.ndarray            # position at the first observation (m)
    v0: np.ndarray            # velocity at the first observation (m/s)
    landing: np.ndarray       # floor contact (x, y)
    landing_cov: np.ndarray   # 2x2 floor covariance of the landing (m^2)
    landing_speed: float      # m/s at floor contact
    rms_px: float             # reprojection error
    t_first: float            # time of first observation, seconds from clip start

    @property
    def landing_sigma_m(self) -> float:
        """Worst-direction 1-sigma, for sanity gating."""
        return float(np.sqrt(np.max(np.linalg.eigvalsh(self.landing_cov))))

    @property
    def first_speed_kmh(self) -> float:
        return float(np.linalg.norm(self.v0) * 3.6)


# Physical search box: the shuttle starts above the floor, within a few metres
# of the court, no faster than about 1.3x the world-record smash.
_V_MAX = 200.0
_LOWER = np.array([-3.0, -3.0, 0.2, -_V_MAX, -_V_MAX, -_V_MAX])
_UPPER = np.array([9.1, 16.4, 5.0, _V_MAX, _V_MAX, _V_MAX])


def _ray(cam: Camera, uv) -> tuple[np.ndarray, np.ndarray]:
    R, _ = cv2.Rodrigues(cam.rvec)
    d_cam = np.linalg.inv(cam.K) @ np.array([uv[0], uv[1], 1.0])
    d = R.T @ d_cam
    return cam.centre(), d / np.linalg.norm(d)


def _point_at_height(cam: Camera, uv, z: float) -> np.ndarray | None:
    c, d = _ray(cam, uv)
    if abs(d[2]) < 1e-9:
        return None
    s = (z - c[2]) / d[2]
    return c + s * d if s > 0 else None


def _point_at_depth(cam: Camera, uv, y: float) -> np.ndarray | None:
    c, d = _ray(cam, uv)
    if abs(d[1]) < 1e-9:
        return None
    s = (y - c[1]) / d[1]
    return c + s * d if s > 0 else None


_OUTLIER_PX = 5.0
# Shot starts aim down the court rather than up: a shuttle near camera height is seen along an
# almost level line of sight, where a few metres of height is tens of metres of distance.
_SHOT_END_DEPTHS = (4.0, 7.0, 10.0, 13.0)
# Drag slows every shot, so it left the racket faster than its average.
_SHOT_SPEED_MULT = 1.5


def _model_uv(params, cam: Camera, times, vt):
    pts, _ = physics.simulate(params[:3], params[3:], times, vt, substeps=2)
    pts[:, 2] = np.maximum(pts[:, 2], 0.0)
    return cam.project(pts)


def fit_flight(tr: Track, cam: Camera, vt: float = physics.DEFAULT_VT, exposure_s: float = 0.0,
               pixel_sigma: float = 0.5, model_sigma_m: float = 0.01, shot_starts: bool = False) -> Flight:
    """exposure_s shifts each observation to the middle of its motion streak.

    shot_starts also starts from flights towards points along the last sighting's line of sight,
    for a shot followed off the racket and lost high (FlightFit.fit's shotStarts).
    """
    if len(tr.frames) < 6:
        raise ValueError("Need at least 6 tracked frames to fit a flight")
    t_first = tr.frames[0] / tr.fps
    times = (tr.frames - tr.frames[0]) / tr.fps + exposure_s / 2
    obs = tr.uv
    duration = times[-1] - times[0]
    end_guess = cam.image_to_floor(obs[-1])[0]

    def resid(params):
        return (_model_uv(params, cam, times, vt) - obs).ravel()

    best = None
    for z0 in (1.0, 1.8, 2.6, 3.4):
        p0 = _point_at_height(cam, obs[0], z0)
        if p0 is None:
            continue
        horiz = np.array([end_guess[0] - p0[0], end_guess[1] - p0[1]])
        dist = np.linalg.norm(horiz)
        for speed_mult in (1.5, 4.0):
            speed = max(5.0, speed_mult * dist / max(duration, 1e-3))
            dirn = np.array([*horiz / max(dist, 1e-6), -z0 / max(dist, 1e-6)])
            v0 = speed * dirn / np.linalg.norm(dirn)
            x0 = np.clip(np.concatenate([p0, v0]), _LOWER + 1e-6, _UPPER - 1e-6)
            sol = least_squares(resid, x0, loss="soft_l1", f_scale=2.0, bounds=(_LOWER, _UPPER),
                                x_scale=np.array([1, 1, 1, 10, 10, 10.0]), max_nfev=400)
            if best is None or sol.cost < best.cost:
                best = sol
        if not shot_starts:
            continue
        for y_end in _SHOT_END_DEPTHS:
            end = _point_at_depth(cam, obs[-1], y_end)
            if end is None:
                continue
            v0 = (end - p0) * (_SHOT_SPEED_MULT / max(duration, 1e-3))
            x0 = np.clip(np.concatenate([p0, v0]), _LOWER + 1e-6, _UPPER - 1e-6)
            sol = least_squares(resid, x0, loss="soft_l1", f_scale=2.0, bounds=(_LOWER, _UPPER),
                                x_scale=np.array([1, 1, 1, 10, 10, 10.0]), max_nfev=400)
            if sol.cost < best.cost:
                best = sol

    if best is None:
        raise ValueError("First observation is not below any plausible hit height; check calibration")

    # Stray detections (noise, a flicker band) that the tracker accepted: drop
    # points far off the fitted flight and refit, so they can't fail the
    # reprojection check or bend the landing.
    err = np.linalg.norm(best.fun.reshape(-1, 2), axis=1)
    keep = err <= max(_OUTLIER_PX, 4 * float(np.median(err)))
    if not keep.all() and keep.sum() >= 6:
        times, obs = times[keep], obs[keep]
        best = least_squares(resid, best.x, loss="soft_l1", f_scale=2.0, bounds=(_LOWER, _UPPER),
                             x_scale=np.array([1, 1, 1, 10, 10, 10.0]), max_nfev=400)
    params = best.x
    contact = physics.floor_contact(params[:3], params[3:], vt)
    if contact is None:
        raise ValueError("Fitted flight never reaches the floor")
    _, _, v_land = contact
    landing = _landing_on_floor(params, cam, vt)
    rms = float(np.sqrt(np.mean(best.fun**2)))

    cov_fit = _landing_cov(best, params, cam, vt, len(obs), landing)
    uv_land = cam.project(np.array([[landing[0], landing[1], 0.0]]))[0]
    sigma_px = pixel_sigma * cam.floor_metres_per_pixel(uv_land)
    cov = cov_fit + (sigma_px**2 + model_sigma_m**2) * np.eye(2)
    return Flight(params[:3], params[3:], landing, cov, float(np.linalg.norm(v_land)), rms, t_first)


def _landing_on_floor(params, cam: Camera, vt) -> np.ndarray | None:
    """Floor contact taken through the homography, not the 3D pose.

    The fit pins down where in the image the flight meets the floor very
    well, but its 3D position inherits any focal-length error. The refined
    homography maps that pixel to the floor without needing the focal length.
    """
    contact = physics.floor_contact(params[:3], params[3:], vt)
    if contact is None:
        return None
    uv = cam.project(contact[1].reshape(1, 3))[0]
    return cam.image_to_floor(uv)[0]


def _landing_cov(sol, params, cam: Camera, vt, n_obs, base) -> np.ndarray:
    """Propagate the fit covariance to the landing point by finite differences."""
    J = sol.jac
    dof = max(1, 2 * n_obs - len(params))
    s2 = 2 * sol.cost / dof
    try:
        cov = s2 * np.linalg.inv(J.T @ J)
    except np.linalg.LinAlgError:
        return np.full((2, 2), np.inf)
    G = np.zeros((2, len(params)))
    for i in range(len(params)):
        h = 1e-4 * max(1.0, abs(params[i]))
        p = params.copy()
        p[i] += h
        moved = _landing_on_floor(p, cam, vt)
        if moved is None:
            return np.full((2, 2), np.inf)
        G[:, i] = (moved - base) / h
    return G @ cov @ G.T
