"""The story of a rally from its shuttle tracks: every shot fitted in 3D, and how the rally ended.

A line call used to need the shuttle seen lying on the floor. Most rallies end
with it lost just before: behind a player, in floor glare, or between frames
of a 30 fps video. Reading the whole rally instead, each shot gets its speed
off the racket, launch angle, highest point and height over the net from the
3D flight fit, and the last shot says how the rally ended:

- landed: the shuttle seen at rest, called from the fitted landing, or from
  where it lies on the floor when too little flight was seen to fit (a racket
  touch that drops it dead);
- own side: down inside the half of the player who touched it last;
- into the net: the fitted path meets the net plane below the tape;
- landed unseen: the fitted path carried on to the floor, when it was lost
  low, falling, and soon before the floor, with the error bar widened for the
  unseen part (a TOO CLOSE comes out rather than a guess);
- unseen: none of those can be said.
"""

from dataclasses import dataclass, field

import numpy as np

from . import camera, court, detect, fit, physics
from .sport import BADMINTON

# Image turn that marks a hit inside one track, in degrees (HiddenLanding.HIT_TURN_DEG).
HIT_TURN_DEG = 60.0
# A shuttle lost higher than this could still be hit again before it lands.
MAX_LAST_HEIGHT_M = 2.0
# Longest unseen stretch before the floor that is still worth carrying on to it.
MAX_HIDDEN_S = 0.5
# A fitted floor contact this far before the last sighting still means it was seen down to the floor.
MAX_SEEN_PAST_FLOOR_S = 0.1
# A landing less certain than this is not a call, close or otherwise: the shot is too short or too
# far away to say where it came down.
MAX_CALL_SIGMA_M = 0.5
# Spin and turnover the flight model leaves out, as landing drift per second unseen.
DRIFT_M_PER_S = 0.10
# Height of the net tape at the centre; it rises to 1.55 m at the posts.
NET_TAPE_M = 1.524
# A flight fit worse than this does not describe the shot.
MAX_RMS_PX = 4.0
# Slower than any shot, and lower than any racket reaches: a fit with either has gone wrong.
MIN_SPEED_KMH = 10.0
MIN_HIT_HEIGHT_M = 0.25
# Half the view across of a typical phone main camera, when the lens is not known.
TYPICAL_HALF_FOV_DEG = 35.0


# Shot names (ShotKind.kt): contact heights, speeds, angles and landing depths that separate them.
OVERHEAD_M, UNDERARM_M = 1.9, 1.3
SMASH_KMH, DRIVE_KMH = 110.0, 70.0
UP_DEG, DOWN_DEG, FLAT_DEG = 15.0, -5.0, 12.0
SHORT_M, DEEP_M, FRONT_M, DRIVE_APEX_M = 2.5, 4.5, 2.2, 2.6


def shot_kind(hit, landing, speed_kmh, launch_deg, apex_m, net_y=BADMINTON.net_y):
    """The shot's name, for one hit from the near half towards the far half; else None (ShotKind.of)."""
    if hit[1] >= net_y or landing[1] <= net_y:
        return None
    from_net, past = net_y - hit[1], landing[1] - net_y
    z = hit[2]
    if z >= OVERHEAD_M and launch_deg <= DOWN_DEG and speed_kmh >= SMASH_KMH:
        return 'smash'
    if z >= OVERHEAD_M and from_net > FRONT_M and past <= SHORT_M and launch_deg < UP_DEG:
        return 'drop'
    if z >= OVERHEAD_M and launch_deg > DOWN_DEG and past >= DEEP_M:
        return 'clear'
    if z <= UNDERARM_M and from_net <= FRONT_M and past <= SHORT_M and apex_m < DRIVE_APEX_M:
        return 'net shot'
    if z <= UNDERARM_M and launch_deg >= UP_DEG and past >= DEEP_M:
        return 'lift'
    if abs(launch_deg) <= FLAT_DEG and apex_m < DRIVE_APEX_M and speed_kmh >= DRIVE_KMH:
        return 'drive'
    return None


@dataclass
class Shot2D:
    frames: list
    u: list
    v: list


@dataclass
class ShotFit:
    start: int
    end: int
    speed_kmh: float | None = None
    launch_deg: float | None = None     # above level, at the first sighting
    apex_m: float | None = None
    net_clearance_m: float | None = None  # height over the tape where it crosses the net plane
    landing: tuple | None = None
    hit: tuple | None = None            # where it was first seen, court metres
    kind: str | None = None             # its name, for a near-half shot that fits one
    flight: fit.Flight | None = field(default=None, repr=False)


# Pixels of rest jitter a shuttle lying on the floor is placed within (RallyStory.REST_PX).
REST_PX = 2.0


@dataclass
class Story:
    shots: list
    ending: str | None    # 'in', 'out', 'close', 'net', 'own side', or None when it cannot be said
    how: str              # 'seen', 'predicted', 'net' or 'unseen'
    call: court.Call | None = None
    landing: tuple | None = None        # where it ended on the floor, court metres
    last_touch_y: float | None = None   # court y of the last player to touch it

    def winner(self, near_team='A'):
        """The team that won the rally, with near_team at the near end; None when it cannot be said."""
        return winner(self.ending, self.landing[1] if self.landing else None, self.last_touch_y, near_team)


def winner(ending, landing_y, last_touch_y, near_team='A', net_y=BADMINTON.net_y):
    """Who won the rally (RallyWinner.winner): down in a team's half, or touched out or into the net by them, loses it."""
    other = {'A': 'B', 'B': 'A'}

    def team_at(y):
        return near_team if y < net_y else other[near_team]
    if ending in ('in', 'own side') and landing_y is not None:
        return other[team_at(landing_y)]
    if ending == 'out':
        if last_touch_y is not None:
            return other[team_at(last_touch_y)]
        return team_at(landing_y) if landing_y is not None else None
    if ending == 'net' and last_touch_y is not None:
        return other[team_at(last_touch_y)]
    return None


def _last_touch_y(fits):
    """Court y of whoever touched it last: the last fitted shot's hit, or, after it, its landing half."""
    k = max((i for i, s in enumerate(fits) if s.hit is not None), default=None)
    if k is None:
        return None
    return fits[k].hit[1] if k == len(fits) - 1 else (fits[k].landing[1] if fits[k].landing else None)


def _resting_call(tr, landing_frame, cam, mode):
    """The call for a shuttle lying still, from where it lies on the floor (RallyStory.restingCall)."""
    i = int(np.nonzero(np.asarray(tr.frames) == landing_frame)[0][0])
    uv = np.asarray(tr.uv[i], float)
    at = cam.image_to_floor(uv)[0]
    if not np.all(np.isfinite(at)):
        return None
    du = cam.image_to_floor(uv + [REST_PX, 0])[0] - at
    dv = cam.image_to_floor(uv + [0, REST_PX])[0] - at
    sx = max(abs(du[0]), abs(dv[0]))
    sy = max(abs(du[1]), abs(dv[1]))
    return court.classify(float(at[0]), float(at[1]), mode, np.diag([sx * sx, sy * sy])), (float(at[0]), float(at[1]))


def split_at_hits(frames, u, v, k=3, max_window=12):
    """Index ranges of one track between sharp turns (hits), each long enough to fit."""
    n = len(frames)
    cuts = [0]
    i = k
    while i < n - k:
        if frames[i + k] - frames[i - k] <= max_window:
            a = np.array([u[i] - u[i - k], v[i] - v[i - k]])
            b = np.array([u[i + k] - u[i], v[i + k] - v[i]])
            la, lb = np.linalg.norm(a), np.linalg.norm(b)
            if la >= 1.5 and lb >= 1.5:
                ang = np.degrees(np.arccos(np.clip(a @ b / (la * lb), -1, 1)))
                if ang > HIT_TURN_DEG and i - cuts[-1] >= 6:
                    cuts.append(i)
                    i += k
                    continue
        i += 1
    cuts.append(n)
    return [(a, b) for a, b in zip(cuts, cuts[1:]) if b - a >= 6]


def _fit_segment(frames, u, v, cam, fps, vt, still_px):
    tr = detect.Track(np.asarray(frames), np.c_[u, v].astype(float), fps)
    # Fitted up to where it came to rest: lying on the floor is not part of the flight.
    flying, _ = detect.split_at_landing(tr, still_px=still_px)
    if len(flying.frames) < 6:
        return tr, None
    try:
        fl = fit.fit_flight(flying, cam, vt=vt, shot_starts=True)
    except ValueError:
        return tr, None
    # Slower than a hand toss, or started on the floor where the fit's search stops: a pick-up or a
    # fit bounced off its limits (RallyStory.fitOrNull).
    ok = fl.rms_px < MAX_RMS_PX and MIN_SPEED_KMH <= fl.first_speed_kmh <= 500 and fl.p0[2] > MIN_HIT_HEIGHT_M
    return tr, (fl if ok else None)


def _describe(s: ShotFit, fl: fit.Flight, vt):
    s.flight = fl
    s.speed_kmh = fl.first_speed_kmh
    s.launch_deg = float(np.degrees(np.arctan2(fl.v0[2], np.hypot(fl.v0[0], fl.v0[1]))))
    path = physics.flight_path(fl.p0, fl.v0, vt, n=80)
    if path is not None:
        s.apex_m = float(path[:, 2].max())
        ny = BADMINTON.net_y
        side = np.sign(path[:, 1] - ny)
        cross = np.nonzero(side[:-1] * side[1:] < 0)[0]
        if len(cross):
            j = cross[0]
            t = (ny - path[j, 1]) / (path[j + 1, 1] - path[j, 1])
            s.net_clearance_m = float(path[j, 2] + t * (path[j + 1, 2] - path[j, 2]) - NET_TAPE_M)
    s.landing = (float(fl.landing[0]), float(fl.landing[1]))
    s.hit = tuple(float(c) for c in fl.p0)
    if s.apex_m is not None:
        s.kind = shot_kind(s.hit, s.landing, s.speed_kmh, s.launch_deg, s.apex_m)


def story(shots: list[Shot2D], corners_px, size, fps, vt=physics.DEFAULT_VT, mode=court.Mode.DOUBLES,
          focal_px=None) -> Story:
    f = focal_px or max(size) / 2 / np.tan(np.radians(TYPICAL_HALF_FOV_DEG))
    cam = camera.from_corners(corners_px, size, focal_px=f)
    still_px = max(0.5, max(size) / 1920)
    fits = []
    last_tr = last_fit = None
    for sh in sorted(shots, key=lambda s: s.frames[-1]):
        for a, b in split_at_hits(sh.frames, sh.u, sh.v):
            s = ShotFit(sh.frames[a], sh.frames[b - 1])
            tr, fl = _fit_segment(sh.frames[a:b], sh.u[a:b], sh.v[a:b], cam, fps, vt, still_px)
            if fl is not None:
                _describe(s, fl, vt)
            fits.append(s)
            last_tr, last_fit = tr, fl
    if last_tr is None:
        return Story(fits, None, 'unseen')
    touch_y = _last_touch_y(fits)

    def ended(call, landing, how):
        return Story(fits, _ending(call, landing, touch_y), how, call, landing, touch_y)

    # Seen at rest on the floor: the flight up to there is fitted on its own.
    flying, landing_frame = detect.split_at_landing(last_tr, still_px=still_px)
    if landing_frame is not None:
        if len(flying.frames) >= 6:
            try:
                fl = fit.fit_flight(flying, cam, vt=vt)
                if fl.rms_px < MAX_RMS_PX:
                    land = (float(fl.landing[0]), float(fl.landing[1]))
                    return ended(court.classify(*fl.landing, mode, fl.landing_cov), land, 'seen')
            except ValueError:
                pass
        rest = _resting_call(last_tr, landing_frame, cam, mode)
        if rest is not None:
            return ended(rest[0], rest[1], 'seen')
    if last_fit is None:
        return Story(fits, None, 'unseen', last_touch_y=touch_y)

    fl = last_fit
    t_last = (last_tr.frames[-1] - last_tr.frames[0]) / fps
    pos, vel = physics.simulate(fl.p0, fl.v0, np.array([t_last]), vt)
    seen_pos, seen_vel = pos[-1], vel[-1]
    contact = physics.floor_contact(fl.p0, fl.v0, vt)

    # Into the net: the path reaches the net plane below the tape, after the last sighting.
    ny = BADMINTON.net_y
    if contact is not None and np.sign(seen_pos[1] - ny) != np.sign(contact[1][1] - ny) and seen_pos[1] != ny:
        ts = np.linspace(t_last, contact[0], 60)
        p, _ = physics.simulate(fl.p0, fl.v0, ts, vt)
        side = np.sign(p[:, 1] - ny)
        j = np.nonzero(side[:-1] * side[1:] < 0)[0]
        if len(j):
            j = j[0]
            z = p[j, 2]
            if z < NET_TAPE_M and -0.5 <= p[j, 0] <= BADMINTON.width + 0.5:
                return Story(fits, 'net', 'net', last_touch_y=touch_y)

    # Carried on to the floor when it was lost low, falling, and soon before landing.
    if contact is not None:
        hidden = contact[0] - t_last
        if seen_vel[2] < 0 and seen_pos[2] <= MAX_LAST_HEIGHT_M and -MAX_SEEN_PAST_FLOOR_S <= hidden <= MAX_HIDDEN_S:
            drift = DRIFT_M_PER_S * max(hidden, 0.0)
            cov = np.asarray(fl.landing_cov) + drift ** 2 * np.eye(2)
            if np.sqrt(np.linalg.eigvalsh(cov).max()) <= MAX_CALL_SIGMA_M:
                call = court.classify(*fl.landing, mode, cov)
                return ended(call, (float(fl.landing[0]), float(fl.landing[1])), 'predicted')
    return Story(fits, None, 'unseen', last_touch_y=touch_y)


def _ending(call: court.Call, landing, touch_y) -> str:
    if call.verdict == court.Verdict.IN and touch_y is not None and (touch_y < BADMINTON.net_y) == (landing[1] < BADMINTON.net_y):
        return 'own side'
    return {court.Verdict.IN: 'in', court.Verdict.OUT: 'out', court.Verdict.TOO_CLOSE: 'close'}.get(call.verdict, None)
