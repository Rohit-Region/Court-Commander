"""Yellow-shuttle detection and the chain tracker, as the phone runs them.

Mirrors android/court/.../YellowShuttle.kt step for step (half-size colour
mask, look window, chain seeding and gating, the learned flight score), so
labelled clips scored here say how the phone will do. The phone works on the
decoder's limited-range planes; here OpenCV's full-range YCrCb stands in, with
the limits converted.
"""

from dataclasses import dataclass, field

import cv2
import numpy as np

from .detect import LOW_RATE_REST_PX_PER_STILL_PX, LOW_RATE_REST_S
from .detect import rest_index as _rest_index

# Full-range equivalents of the phone's limited-range limits (YellowShuttleDetector).
MIN_LUMA = 150
MAX_BLUE = 98
MIN_RED, MAX_RED = 100, 135
MAX_DARK = 60
# Full-range equivalents of YellowShuttleDetector.BRIGHT_*: a near-white shuttle by the roof lights.
BRIGHT_LUMA = 221
BRIGHT_MAX_BLUE = 120
BRIGHT_YELLOWER = 14
BRIGHT_REACH = 5

# The learned flight score (ShuttleChains.flightScore): log speed, log spot size, straightness,
# log curve misfit, yellow density, dark share, log travel, red (Cr), brightness (Y).
# Refitted with misty 120 fps corner-view clips (tools/tracklab.py train), standardised as before.
MODEL_WEIGHTS = np.array([0.0040, 0.2766, 0.4838, -0.5180, 0.4629, -0.3451, 0.0425, -2.3216, 1.2430])
MODEL_MEAN = np.array([1.7535, 3.6805, 0.7071, 2.0338, 0.2148, 0.0862, 5.8724, 124.8161, 182.6298])
MODEL_SD = np.array([0.7612, 0.8679, 0.2911, 1.0074, 0.1520, 0.1492, 0.5985, 8.8754, 20.9641])
MODEL_BIAS = -4.0402
MIN_TRAVEL = 150.0
# A slow far lob or a net shot through a wide lens: shorter, but long in view (ShuttleChains.flightLike).
MIN_TRAVEL_SLOW = 70.0
SLOW_MIN_S = 0.25
# A real flight is in view for at least this long: of 43 labelled flights only a 0.04 s scrap was
# shorter, while shine on a polished floor makes many hops of a few hundredths of a second.
MIN_FLIGHT_S = 0.1
# In a video filmed at 60 fps or less the shuttle is a blurred streak, bigger and paler than in the 240 fps tripod clips
# the score was fitted on, and it scores near zero. There a flight is judged by plain rules instead:
# in view long enough, crossing enough of the picture, on a smooth curve, fast, and not as red as
# the yellow trim on shoes (red 128 to 130 against 115 to 122 for shuttles in a 30 fps phone clip).
LOW_RATE_FPS = 60.0  # videos filmed at this rate or less are read with streaks=True
LOW_RATE_MIN_S = 0.2
LOW_RATE_MAX_MISFIT = 6.0
LOW_RATE_MIN_SPEED = 300.0
LOW_RATE_MAX_RED = 125.0
MIN_SCORE = 0.25
HIT_TURN_DEG = 60.0  # a turn this sharp in the picture is a racket hit (Turns.at, RallyStory.splitAtHits)
HIT_APART_S = 0.3  # in a low-rate chain, a hit has at least this much path each side of it


def sharp_turns(frames, u, v, turn_deg, k=3, max_window=12, min_apart=6):
    """Indices where a path turns sharply in the picture, each at least min_apart after the last (Turns.at)."""
    n = len(frames); out = []; last = 0; i = k
    while i < n - k:
        if frames[i + k] - frames[i - k] <= max_window:
            a = np.array([u[i] - u[i - k], v[i] - v[i - k]]); b = np.array([u[i + k] - u[i], v[i + k] - v[i]])
            la, lb = np.hypot(*a), np.hypot(*b)
            if la >= 1.5 and lb >= 1.5:
                turn = np.degrees(np.arccos(np.clip(a @ b / (la * lb), -1.0, 1.0)))
                if turn > turn_deg and i - last >= min_apart:
                    out.append(i); last = i; i += k
                    continue
        i += 1
    return out


@dataclass
class Candidate:
    u: float
    v: float
    area: int
    yellow: float
    dark: float
    # The blob's own colour (full-range Y, Cb, Cr means), and how much of a ring round it is warm,
    # yellowish floor or shuttle colour: a shuttle stands alone, a glint sits in a lit stretch of wood.
    luma: float = 0.0
    cb: float = 0.0
    cr: float = 0.0
    ring: float = 0.0


def detect(frame_bgr: np.ndarray) -> list[Candidate]:
    """Yellow blobs in one frame, in full-size pixels, with their look (YellowShuttleDetector.detect)."""
    h, w = frame_bgr.shape[:2]
    ycc = cv2.cvtColor(frame_bgr, cv2.COLOR_BGR2YCrCb)
    y = ycc[0::2, 0::2, 0][: h // 2, : w // 2]
    # The decoder's colour planes are half size; averaging each 2 x 2 block is what they hold.
    small = cv2.resize(ycc, (w // 2, h // 2), interpolation=cv2.INTER_AREA)
    cr, cb = small[..., 1], small[..., 2]
    # A near-white shuttle by the roof lights: very bright, bluer than MAX_BLUE, but plainly yellower
    # than the haze round it (YellowShuttleDetector.bluerAround).
    c16 = cb.astype(np.int16); hh2, ww2 = c16.shape; rr = BRIGHT_REACH
    ys, xs = np.arange(hh2)[:, None], np.arange(ww2)[None, :]
    around = np.minimum.reduce([c16[ys, np.maximum(0, xs - rr)], c16[ys, np.minimum(ww2 - 1, xs + rr)],
                                c16[np.maximum(0, ys - rr), xs], c16[np.minimum(hh2 - 1, ys + rr), xs]])
    bright = (y >= BRIGHT_LUMA) & (cb <= BRIGHT_MAX_BLUE) & (around - c16 >= BRIGHT_YELLOWER)
    mask = ((((y >= MIN_LUMA) & (cb <= MAX_BLUE)) | bright) & (cr >= MIN_RED) & (cr <= MAX_RED)).astype(np.uint8)
    dark = y <= MAX_DARK
    soft = (y >= 120) & (cb <= 110) & (cr >= 100) & (cr <= 150)
    max_area = max(20, int(400 * w * h / (1920 * 1080)))
    look_r = max(1, int(4 * max(w, h) / 1920))
    ring_in, ring_out = max(1, int(5 * max(w, h) / 1920)), max(2, int(12 * max(w, h) / 1920))
    n, lab, st, ce = cv2.connectedComponentsWithStats(mask, connectivity=8)
    out = []
    for k in range(1, n):
        area = 4 * int(st[k, cv2.CC_STAT_AREA])
        if area > max_area:
            continue
        cx, cy = int(ce[k][0]), int(ce[k][1])
        win = (slice(max(0, cy - look_r), cy + look_r + 1), slice(max(0, cx - look_r), cx + look_r + 1))
        hh, ww = mask.shape
        y0, x0 = max(0, cy - ring_out), max(0, cx - ring_out)
        y1, x1 = min(hh, cy + ring_out + 1), min(ww, cx + ring_out + 1)
        box = (slice(y0, y1), slice(x0, x1))
        yy, xx = np.mgrid[y0:y1, x0:x1]
        rr = np.hypot(yy - cy, xx - cx)
        ringsel = (rr >= ring_in) & (rr <= ring_out)
        bx, by, bw, bh = st[k, 0], st[k, 1], st[k, 2], st[k, 3]
        bb = (slice(by, by + bh), slice(bx, bx + bw))
        sel = lab[bb] == k
        out.append(Candidate(
            2 * ce[k][0] + 0.5, 2 * ce[k][1] + 0.5, area, float(mask[win].mean()), float(dark[win].mean()),
            float(y[bb][sel].mean()), float(cb[bb][sel].mean()), float(cr[bb][sel].mean()),
            float(soft[box][ringsel].mean()) if ringsel.any() else 0.0,
        ))
    return out


@dataclass
class Chain:
    frames: list = field(default_factory=list)
    u: list = field(default_factory=list)
    v: list = field(default_factory=list)
    area: list = field(default_factory=list)
    yellow: list = field(default_factory=list)
    dark: list = field(default_factory=list)
    luma: list = field(default_factory=list)
    red: list = field(default_factory=list)
    vu: float = 0.0
    vv: float = 0.0
    # A low-rate chain's watch on where it stopped: (frame, spot) seen there since, or None (Chain.landing).
    landing: list | None = None
    ended: bool = False

    def add(self, f, c: Candidate):
        self.frames.append(f); self.u.append(c.u); self.v.append(c.v)
        self.area.append(c.area); self.yellow.append(c.yellow); self.dark.append(c.dark)
        self.luma.append(c.luma); self.red.append(c.cr)

    def rest_index(self, still_px, fps, steps=4):
        """Where the shuttle came to rest on the floor (Chain.restIndex), or None."""
        return _rest_index(self.frames, self.u, self.v, fps, still_px, steps)

    def head(self, n):
        return self.part(0, n)

    def part(self, a, b):
        """Points a to b (exclusive), as a chain of their own (Chain.part)."""
        c = Chain(vu=self.vu, vv=self.vv)
        for name in ('frames', 'u', 'v', 'area', 'yellow', 'dark', 'luma', 'red'):
            setattr(c, name, list(getattr(self, name)[a:b]))
        return c

    def travelled(self):
        p = np.c_[self.u, self.v]
        return float(np.linalg.norm(np.diff(p, axis=0), axis=1).sum())

    def straightness(self):
        return float(np.hypot(self.u[-1] - self.u[0], self.v[-1] - self.v[0]) / max(self.travelled(), 1e-9))

    def misfit(self, window, cuts=()):
        """RMS distance from a cubic in time fitted over stretches of `window` frames, none crossing a cut (Chain.misfit)."""
        f = np.array(self.frames); total = 0.0; count = 0; s = 0
        while s < len(f):
            stop = min([c for c in cuts if c > s], default=len(f))
            e = s
            while e < stop and f[e] - f[s] <= window:
                e += 1
            if e - s >= 6:
                t = (f[s:e] - f[s]) / window
                for vals in (self.u, self.v):
                    yv = np.array(vals[s:e]); co = np.polyfit(t, yv, 3)
                    total += float(((np.polyval(co, t) - yv) ** 2).sum()); count += len(t)
            s = e
        return float(np.sqrt(total / count)) if count else float('inf')


class ShuttleChains:
    """Python twin of ShuttleChains: seeds from three steady detections, follows predictions."""

    def __init__(self, fps: float, width: int = 1920, max_gap: int = 3, streaks: bool = False):
        # streaks: filmed at 60 fps or less, so flights are judged by the plain low-rate rules (see LOW_RATE_*).
        self.streaks = streaks
        self.fps = fps
        self.scale = width / 1920.0
        self.min_points = max(5, int(8 * fps / 240.0))
        self.max_gap = max_gap
        self.max_step = 200.0 * self.scale * 240.0 / fps
        self.gate = 6.0 + 10.0 * self.scale
        self.curve_window = max(6, int(0.6 * fps))
        self.hit_apart = max(6, int(HIT_APART_S * fps))
        self.stop_min_step = 10.0 * self.scale * 30.0 / fps
        self.rest_reach = LOW_RATE_REST_PX_PER_STILL_PX * max(0.5, self.scale)
        self.rest_frames = max(3, int(LOW_RATE_REST_S * fps))
        self.live: list[Chain] = []
        self.done: list[Chain] = []
        self.recent: list[tuple[int, list[Candidate]]] = []

    def add(self, i: int, cands: list[Candidate]):
        used = [False] * len(cands)
        for c in self.live:
            gap = i - c.frames[-1]
            if gap > self.max_gap:  # still here: watching where it stopped
                continue
            pu, pv = c.u[-1] + c.vu * gap, c.v[-1] + c.vv * gap
            best, bd = -1, self.gate + 0.5 * np.hypot(c.vu, c.vv) * gap
            for j, p in enumerate(cands):
                if used[j]:
                    continue
                d = np.hypot(p.u - pu, p.v - pv)
                if d < bd:
                    best, bd = j, d
            if best >= 0:
                used[best] = True; p = cands[best]
                c.vu, c.vv = (p.u - c.u[-1]) / gap, (p.v - c.v[-1]) / gap
                c.add(i, p); c.landing = None
            elif self.streaks and gap == 1 and c.landing is None and np.hypot(c.vu, c.vv) >= self.stop_min_step:
                c.landing = []
        # A fast low-rate chain with nothing ahead watches the spot by where it stopped (ShuttleChains.add).
        for c in self.live:
            if c.landing is None or c.frames[-1] == i:
                continue
            au, av = (c.landing[0][1].u, c.landing[0][1].v) if c.landing else (c.u[-1], c.v[-1])
            best, bd = -1, (self.rest_reach if c.landing else self.gate + 0.5 * np.hypot(c.vu, c.vv))
            # Watching neither takes a spot nor minds who else has it: after a hit the next shot starts right there.
            for j, p in enumerate(cands):
                if np.hypot(p.u - au, p.v - av) < bd:
                    best, bd = j, np.hypot(p.u - au, p.v - av)
            if best >= 0:
                c.landing.append((i, cands[best]))
            since = i - c.frames[-1]
            if not c.landing and since > self.max_gap:
                c.landing = None
            if since >= self.rest_frames:
                if c.landing is not None and len(c.landing) >= self.rest_frames / 2:
                    for f, p in c.landing:
                        c.vu, c.vv = p.u - c.u[-1], p.v - c.v[-1]
                        c.add(f, p)
                    c.vu = c.vv = 0.0
                c.landing = None; c.ended = True
        still = []
        for c in self.live:
            if c.ended or (c.landing is None and i - c.frames[-1] > self.max_gap):
                if len(c.frames) >= self.min_points:
                    self.done.append(c)
            else:
                still.append(c)
        self.live = still
        for j, p in enumerate(cands):
            if not used[j]:
                c = self._seed(i, p)
                if c:
                    self.live.append(c); used[j] = True
        self.recent.append((i, cands))
        self.recent = self.recent[-4:]

    def _seed(self, i, p):
        rec = dict(self.recent)
        for k1 in (1, 2):
            for q in rec.get(i - k1, []):
                v1u, v1v = (p.u - q.u) / k1, (p.v - q.v) / k1
                s = np.hypot(v1u, v1v)
                if not (1.0 <= s <= self.max_step):
                    continue
                for k2 in (1, 2):
                    for r in rec.get(i - k1 - k2, []):
                        v0u, v0v = (q.u - r.u) / k2, (q.v - r.v) / k2
                        if np.hypot(v1u - v0u, v1v - v0v) <= 0.35 * s + 2.0:
                            c = Chain(vu=v1u, vv=v1v)
                            c.add(i - k1 - k2, r); c.add(i - k1, q); c.add(i, p)
                            return c
        return None

    def features(self, c: Chain) -> np.ndarray:
        span = max(1, c.frames[-1] - c.frames[0])
        speed = c.travelled() / span * (self.fps / 240.0) / self.scale
        return np.array([
            np.log(speed + 0.5),
            np.log(float(np.median(c.area)) / self.scale ** 2 + 1),
            c.straightness(),
            np.log(min(c.misfit(self.curve_window) / self.scale, 50.0) + 0.5),
            float(np.median(c.yellow)),
            float(np.median(c.dark)),
            np.log(c.travelled() / self.scale),
            float(np.median(c.red)),
            float(np.median(c.luma)),
        ])

    def flying(self, c: Chain):
        """The chain up to where the shuttle came to rest (ShuttleChains.flying), or None if too short."""
        rest = c.rest_index(max(0.5, self.scale), self.fps)
        if rest is None:
            return c
        return c.head(rest + 1) if rest + 1 >= self.min_points else None

    def score(self, c: Chain, weights=None) -> float:
        w, mu, sd, b = weights or (MODEL_WEIGHTS, MODEL_MEAN, MODEL_SD, MODEL_BIAS)
        z = b + float(np.sum(w * (self.features(c) - mu) / sd))
        return 1.0 / (1.0 + np.exp(-z))

    def chains(self) -> list[Chain]:
        """Every chain long enough to judge, travelled far enough to be a shot, in start order."""
        all_ = self.done + [c for c in self.live if len(c.frames) >= self.min_points]
        return sorted([c for c in all_ if c.travelled() / self.scale >= MIN_TRAVEL_SLOW], key=lambda c: c.frames[0])

    def flight_like(self, c: Chain, weights=None) -> bool:
        f = self.flying(c)
        if f is None or (f.frames[-1] - f.frames[0]) < MIN_FLIGHT_S * self.fps:
            return False
        travel = f.travelled() / self.scale
        if travel < MIN_TRAVEL:
            slow = (not self.streaks and travel >= MIN_TRAVEL_SLOW
                    and f.frames[-1] - f.frames[0] >= SLOW_MIN_S * self.fps)
            return slow and self.score(f, weights) >= MIN_SCORE
        if self.streaks:
            return self.low_rate_flight(f)
        return self.score(f, weights) >= MIN_SCORE

    def low_rate_flight(self, f: Chain) -> bool:
        dur = (f.frames[-1] - f.frames[0]) / self.fps
        # A chain often follows the shuttle through a hit and on; the corner at the racket is no curve's
        # fault. Only a turn with a shot's worth of path each side counts: shine wiggles turn far oftener.
        hits = sharp_turns(f.frames, f.u, f.v, HIT_TURN_DEG, min_apart=self.hit_apart)
        hits = [h for h in hits if len(f.frames) - h >= self.hit_apart]
        return (dur >= LOW_RATE_MIN_S and f.misfit(self.curve_window, hits) / self.scale <= LOW_RATE_MAX_MISFIT
                and f.travelled() / self.scale / dur >= LOW_RATE_MIN_SPEED and float(np.median(f.red)) <= LOW_RATE_MAX_RED)

    def flights(self, weights=None) -> list[Chain]:
        return [c for c in self.chains() if self.flight_like(c, weights)]

    def track(self):
        """The latest flight that came to rest, else the furthest (ShuttleChains.track)."""
        fl = self.flights()
        rests = [(c, c.rest_index(max(0.5, self.scale), self.fps)) for c in fl]
        landed = [(c, c.frames[r]) for c, r in rests if r is not None]
        if landed:
            return max(landed, key=lambda x: x[1])[0]
        return max(fl, key=lambda c: c.travelled()) if fl else None
