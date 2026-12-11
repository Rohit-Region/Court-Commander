"""Placement coach: where is the phone, how good is the view, and where should it go.

The court is a known-size object, so its four corners give the camera's
position in court metres (camera.centre()). From that position the coach
predicts what any other position would see, using the same lens, and
suggests the move that most improves the lines.

Quality is measured in floor centimetres per image pixel across each
boundary line, because that is what limits a line call. The coach minimises
roughly how often it would have to say TOO CLOSE, treating both sidelines as
the worse of the two so neither side of the net is favoured. A view is only
acceptable if the whole court, a strip of floor outside it (to see OUT
landings) and both net-post tops (for the focal length) are in frame.

The coach is meant to run live on the preview: move, re-check, repeat. So
suggestions are rounded to STEP_M. With refined corners the position estimate
is good to 10 to 20 cm (95%), which makes centimetre-level advice meaningless.
"""

from dataclasses import dataclass

import cv2
import numpy as np

from . import camera
from .sport import BADMINTON

FRAME_MARGIN = 0.03  # fraction of the frame kept clear at every edge
OUT_ZONE_M = 0.2  # floor beyond the lines that must be visible (the line edge plus blur)
STEP_M = 0.25
CLEARANCE_M = 1.5  # players run this far outside the lines
GOOD_ENOUGH = 0.9  # a move must cut the score by 10% to be worth suggesting
MAX_ROLL_DEG = 1.5
NEAR_TIE = 0.05

_W, _L, _Z = BADMINTON.width, BADMINTON.length, OUT_ZONE_M
REQUIRED = {
    "near-left corner": (-_Z, -_Z, 0.0),
    "near-right corner": (_W + _Z, -_Z, 0.0),
    "far-right corner": (_W + _Z, _L + _Z, 0.0),
    "far-left corner": (-_Z, _L + _Z, 0.0),
    "left net-post top": tuple(camera.NET_POST_TOPS[0]),
    "right net-post top": tuple(camera.NET_POST_TOPS[1]),
}

# (name, start, end, normal) for each doubles boundary line.
LINES = [
    ("near baseline", (0, 0), (_W, 0), (0, 1)),
    ("far baseline", (0, _L), (_W, _L), (0, 1)),
    ("left sideline", (0, 0), (0, _L), (1, 0)),
    ("right sideline", (_W, 0), (_W, _L), (1, 0)),
]


@dataclass
class Limits:
    max_height_m: float = 2.0  # tallest the tripod or stand goes
    min_height_m: float = 1.0
    max_move_m: float = 3.0  # largest move to consider in one suggestion


@dataclass
class Assessment:
    position: np.ndarray
    roll_deg: float
    pitch_deg: float  # negative = looking down
    missing: list[str]
    cm_per_px: dict[str, float]

    @property
    def worst_cm_per_px(self) -> float:
        return max(self.cm_per_px.values())

    @property
    def framed(self) -> bool:
        return not self.missing


@dataclass
class Advice:
    now: Assessment
    steps: list[str]
    predicted: Assessment | None  # view after the suggested move and re-aim


def assess(cam: camera.Camera) -> Assessment:
    R = _rotation(cam)
    right, fwd = R[0], R[2]
    return Assessment(
        position=cam.centre(),
        roll_deg=float(np.degrees(np.arcsin(np.clip(right[2], -1, 1)))),
        pitch_deg=float(np.degrees(np.arcsin(np.clip(fwd[2], -1, 1)))),
        missing=_missing(cam),
        cm_per_px={name: 100 * _across_line(cam, a, b, n) for name, a, b, n in LINES},
    )


def advise(cam: camera.Camera, limits: Limits = Limits()) -> Advice:
    now = assess(cam)
    steps = []
    if abs(now.roll_deg) > MAX_ROLL_DEG:
        side = "left" if now.roll_deg > 0 else "right"
        steps.append(f"Level the phone: it leans {abs(now.roll_deg):.0f}° to the {side}.")

    hfov = 2 * np.degrees(np.arctan(cam.size[0] / 2 / cam.K[0, 0]))
    here = _best_aim(now.position, cam.size, hfov)
    best = _best_position(now.position, cam.size, hfov, limits)

    if best is None:
        steps.append("No position within reach frames the whole court with this lens. "
                      "Move further back or higher than the limits allow, or use a wider lens.")
        return Advice(now, steps, None)

    best_pos, best_cam, best_score = best
    stay = here is not None and _score(here[1]) * GOOD_ENOUGH <= best_score
    target_cam = here[1] if stay else best_cam
    if not stay:
        steps += _move_words(now.position, best_pos, cam)

    # Re-aiming only matters when the current aim misses part of the court.
    tilt = _pitch(target_cam) - now.pitch_deg
    if (not stay or not now.framed) and abs(tilt) >= 2:
        steps.append(f"Tilt {'up' if tilt > 0 else 'down'} about {abs(tilt):.0f}°, "
                     "so the court sits centred in the frame.")
    if stay and not now.framed and abs(tilt) < 2:
        steps.append("Turn the phone to face the middle of the court.")
    if not steps:
        steps.append("Placement is good. Lock the tripod.")
    return Advice(now, steps, assess(cam) if stay and now.framed else assess(target_cam))



@dataclass
class OrientationAdvice:
    now: str  # "landscape" or "portrait"
    suggest: str | None  # the way to turn the phone, or None to keep it
    text: str


def orientation(cam: camera.Camera, limits: Limits = Limits()) -> OrientationAdvice:
    """Whether the phone should be held the other way round from where it stands.

    Turning the phone keeps the lens, so a line costs the same centimetres per
    pixel either way wherever both framings fit; what changes is the field of
    view. Portrait is narrower, so it only fits the court from further back or
    higher up, where it can gain a little on the far lines.
    """
    w, h = cam.size
    now, other = ("landscape", "portrait") if w >= h else ("portrait", "landscape")
    f = cam.K[0, 0]
    position = assess(cam).position

    def reach(size):
        hfov = 2 * np.degrees(np.arctan(size[0] / 2 / f))
        here = _best_aim(position, size, hfov)
        best = _best_position(position, size, hfov, limits)
        return (None if here is None else _score(here[1])), (None if best is None else best[2])

    here_now, best_now = reach((w, h))
    here_other, best_other = reach((h, w))
    if here_now is None and here_other is not None:
        return OrientationAdvice(now, other, f"Turn the phone to {other}: from this spot only {other} fits the whole court.")
    if best_other is not None and (best_now is None or best_other < best_now * GOOD_ENOUGH):
        gain = 0 if best_now is None else round(100 * (1 - best_other / best_now))
        why = "it fits the court within reach" if best_now is None else f"lines come out about {gain}% sharper within reach"
        return OrientationAdvice(now, other, f"Turn the phone to {other}: {why}.")
    if best_now is None:
        return OrientationAdvice(now, None, "Neither way round fits the court from here.")
    if here_other is None:
        return OrientationAdvice(now, None, f"Keep it {now}: {other} would not fit the court from here.")
    return OrientationAdvice(now, None, f"{now.capitalize()} is right here; {other} calls the lines just as well.")

# --- geometry ---------------------------------------------------------------

def _rotation(cam):
    return cv2.Rodrigues(cam.rvec)[0]


def _pitch(cam) -> float:
    return float(np.degrees(np.arcsin(np.clip(_rotation(cam)[2][2], -1, 1))))


def _missing(cam) -> list[str]:
    R = _rotation(cam)
    w, h = cam.size
    mx, my = FRAME_MARGIN * w, FRAME_MARGIN * h
    out = []
    for name, p in REQUIRED.items():
        depth = (R @ np.asarray(p) + cam.tvec.ravel())[2]
        u, v = cam.project(np.asarray([p]))[0]
        if depth <= 0 or not (mx <= u <= w - mx and my <= v <= h - my):
            out.append(name)
    return out


def _across_line(cam, a, b, normal, samples=9) -> float:
    """Worst floor metres moved across the line by a one-pixel image error, along the line."""
    n = np.asarray(normal, float)
    floor = np.linspace(a, b, samples)
    uv = cam.project(np.hstack([floor, np.zeros((samples, 1))]))
    worst = 0.0
    for u, v in uv:
        base = cam.image_to_floor([u, v])[0]
        J = (cam.image_to_floor([[u + 1, v], [u, v + 1]]) - base).T  # columns: d/du, d/dv
        worst = max(worst, float(np.linalg.norm(J.T @ n)))
    return worst


def _score(cam) -> float:
    if _missing(cam):
        return np.inf
    # Roughly how often the app will refuse to call: a line's share of TOO
    # CLOSE results grows with its cm/px. Both sidelines count as the worse
    # one, so a view that favours one side of the court never wins.
    near, far, left, right = (_across_line(cam, a, b, n) for _, a, b, n in LINES)
    return near + far + 2 * max(left, right)


def _best_aim(position, size, hfov):
    """Aim at the court's centre line, at the depth that frames the court with the most slack."""
    best = None
    for y in np.arange(0.0, _L + 0.01, 1.0):
        cam = camera.look_at(position, [_W / 2, y, 0.0], size, hfov)
        if _missing(cam):
            continue
        slack = _slack(cam)
        if best is None or slack > best[0]:
            best = (slack, cam)
    return best


def _slack(cam) -> float:
    w, h = cam.size
    uv = cam.project(np.asarray(list(REQUIRED.values())))
    return float(min(uv[:, 0].min() / w, 1 - uv[:, 0].max() / w,
                     uv[:, 1].min() / h, 1 - uv[:, 1].max() / h))


def _off_court(p) -> bool:
    x, y, _ = p
    c = CLEARANCE_M
    return not (-c < x < _W + c and -c < y < _L + c)


def _best_position(start, size, hfov, limits: Limits):
    span = np.arange(-limits.max_move_m, limits.max_move_m + 1e-9, 2 * STEP_M)
    lift = np.arange(-limits.max_move_m, limits.max_move_m + 1e-9, STEP_M)
    # A phone already above the stated limit is evidently allowed to stay there.
    top = max(limits.max_height_m, start[2]) + 1e-6
    options = []
    for dx in span:
        for dy in span:
            for dz in lift:
                p = start + [dx, dy, dz]
                if not (limits.min_height_m - 1e-6 <= p[2] <= top) or not _off_court(p):
                    continue
                aimed = _best_aim(p, size, hfov)
                if aimed is not None:
                    options.append((p, aimed[1], _score(aimed[1])))
    if not options:
        return None
    # Scores within NEAR_TIE are the same in practice (the position estimate
    # and the model are not that precise), so pick the smallest move among them.
    best_score = min(o[2] for o in options)
    near = [o for o in options if o[2] <= best_score * (1 + NEAR_TIE)]
    return min(near, key=lambda o: np.linalg.norm(o[0] - start))


def _move_words(start, target, cam) -> list[str]:
    """Express the move from the phone's point of view: forward/back, left/right, up/down."""
    R = _rotation(cam)
    fwd = R[2].copy()
    fwd[2] = 0
    fwd /= np.linalg.norm(fwd)
    right = np.array([fwd[1], -fwd[0], 0.0])
    d = np.asarray(target) - np.asarray(start)
    words = []
    for amount, pos, neg in ((-d @ fwd, "back (away from the court)", "forward (towards the court)"),
                             (d @ right, "right", "left"),
                             (d[2], "higher", "lower")):
        r = round(abs(amount) / STEP_M) * STEP_M
        if r >= STEP_M:
            direction = pos if amount > 0 else neg
            if direction == "higher":
                words.append(f"Raise the phone {r:g} m.")
            elif direction == "lower":
                words.append(f"Lower the phone {r:g} m.")
            else:
                words.append(f"Move the tripod {direction} {r:g} m.")
    return words
