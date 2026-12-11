"""Shuttle flight model: gravity plus quadratic drag.

    dv/dt = -g z_hat - k |v| v,   k = g / vt^2

vt is the terminal velocity (about 6.5 to 6.9 m/s for feather shuttles), so k
is measurable per shuttle tube with a drop test. Spin and the flip after
impact are ignored; they matter little once the shuttle is stable in flight.
"""

import numpy as np

from .sport import BADMINTON

G = 9.81
DEFAULT_VT = BADMINTON.terminal_velocity


def drag_k(vt: float = DEFAULT_VT) -> float:
    return G / vt**2


def _accel(v: np.ndarray, k: float) -> np.ndarray:
    a = -k * np.linalg.norm(v) * v
    a[2] -= G
    return a


def simulate(p0, v0, times, vt: float = DEFAULT_VT, substeps: int = 8) -> tuple[np.ndarray, np.ndarray]:
    """Positions and velocities at each requested time (seconds from p0/v0), via RK4.

    Times must be non-decreasing and start at or after 0. The flight continues
    below the floor; callers clip at z = 0 themselves.
    """
    k = drag_k(vt)
    p = np.asarray(p0, dtype=float).copy()
    v = np.asarray(v0, dtype=float).copy()
    times = np.asarray(times, dtype=float)
    out_p = np.empty((len(times), 3))
    out_v = np.empty((len(times), 3))
    t = 0.0
    for i, target in enumerate(times):
        span = target - t
        if span > 0:
            n = max(1, int(np.ceil(span * 240 * substeps)))
            h = span / n
            for _ in range(n):
                k1v = _accel(v, k); k1p = v
                k2v = _accel(v + 0.5 * h * k1v, k); k2p = v + 0.5 * h * k1v
                k3v = _accel(v + 0.5 * h * k2v, k); k3p = v + 0.5 * h * k2v
                k4v = _accel(v + h * k3v, k); k4p = v + h * k3v
                p = p + h / 6 * (k1p + 2 * k2p + 2 * k3p + k4p)
                v = v + h / 6 * (k1v + 2 * k2v + 2 * k3v + k4v)
            t = target
        out_p[i] = p
        out_v[i] = v
    return out_p, out_v


def floor_contact(p0, v0, vt: float = DEFAULT_VT, dt: float = 1 / 2400, t_max: float = 5.0):
    """(time, position, velocity) where the trajectory first reaches z = 0, or None."""
    k = drag_k(vt)
    p = np.asarray(p0, dtype=float).copy()
    v = np.asarray(v0, dtype=float).copy()
    if p[2] <= 0:
        return 0.0, p, v
    t = 0.0
    while t < t_max:
        k1v = _accel(v, k); k1p = v
        k2v = _accel(v + 0.5 * dt * k1v, k); k2p = v + 0.5 * dt * k1v
        k3v = _accel(v + 0.5 * dt * k2v, k); k3p = v + 0.5 * dt * k2v
        k4v = _accel(v + dt * k3v, k); k4p = v + dt * k3v
        p_new = p + dt / 6 * (k1p + 2 * k2p + 2 * k3p + k4p)
        v_new = v + dt / 6 * (k1v + 2 * k2v + 2 * k3v + k4v)
        if p_new[2] <= 0:
            frac = p[2] / (p[2] - p_new[2])
            return t + frac * dt, p + frac * (p_new - p), v + frac * (v_new - v)
        p, v, t = p_new, v_new, t + dt
    return None


def flight_path(p0, v0, vt: float = DEFAULT_VT, n: int = 40) -> np.ndarray | None:
    """n points (rows of x, y, z) along the flight from p0 to floor contact, for the 3D replay.

    Starts at the first observation, not the racket: the fit says nothing reliable
    about the part the camera never saw. The last point is the floor contact itself,
    so the arc ends exactly on the call. Mirrors Replay3D.flightPath in the app.
    """
    if n < 2:
        raise ValueError("a path needs at least two points")
    contact = floor_contact(p0, v0, vt)
    if contact is None:
        return None
    t_land, p_land, _ = contact
    pos, _ = simulate(p0, v0, np.linspace(0.0, t_land, n), vt)
    pos[-1] = (p_land[0], p_land[1], 0.0)
    return pos


def speed_at_racket(speed: float, distance_from_racket: float, vt: float = DEFAULT_VT) -> float:
    """Back-extrapolate along a near-straight fast segment, where drag dominates gravity:
    v(x) = v0 * exp(-k x)."""
    return speed * np.exp(drag_k(vt) * distance_from_racket)


def fall_distance(t, vt: float = DEFAULT_VT, g: float = G):
    """Distance fallen after time t from rest, straight down: (vt^2 / g) ln cosh(g t / vt).

    The closed form of the vertical case of the model above. ln cosh is taken
    as logaddexp(x, -x) - ln 2 so long falls (large x) do not overflow.
    """
    x = g * np.asarray(t, dtype=float) / vt
    return vt**2 / g * (np.logaddexp(x, -x) - np.log(2.0))
