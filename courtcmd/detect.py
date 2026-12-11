"""Baseline shuttle detector: static-camera background subtraction plus a
constant-velocity gate.

Good enough on a fixed tripod with an empty court. Players, rackets and
other moving bright objects will defeat it; a learned detector (TrackNet
family) replaces detect_candidates() for real match footage, and the rest of
the pipeline stays the same.
"""

from dataclasses import dataclass

import cv2
import numpy as np

from . import lighting


@dataclass
class Track:
    frames: np.ndarray  # frame indices with a detection
    uv: np.ndarray      # (n, 2) pixel centroids
    fps: float


def read_frames(path: str) -> tuple[list[np.ndarray], float]:
    cap = cv2.VideoCapture(path)
    # Clips filmed with the phone upright carry a rotation tag for playback. Calibration and every
    # pixel position are in the sensor's own layout, so frames must not be turned on reading.
    cap.set(cv2.CAP_PROP_ORIENTATION_AUTO, 0)
    if not cap.isOpened():
        raise FileNotFoundError(path)
    fps = cap.get(cv2.CAP_PROP_FPS)
    frames = []
    while True:
        ok, frame = cap.read()
        if not ok:
            break
        frames.append(cv2.cvtColor(frame, cv2.COLOR_BGR2GRAY))
    cap.release()
    return frames, fps


def background(frames: list[np.ndarray], samples: int = 25) -> np.ndarray:
    idx = np.linspace(0, len(frames) - 1, min(samples, len(frames))).astype(int)
    return np.median(np.stack([frames[i] for i in idx]), axis=0).astype(np.uint8)


def detect_candidates(frame: np.ndarray, bg: np.ndarray, thresh: int = 30,
                      min_area: int = 2, max_area: int = 4000) -> list[tuple[float, float, float]]:
    """(u, v, area) of bright foreground blobs; the shuttle is brighter than the floor."""
    diff = cv2.subtract(frame, bg)
    _, mask = cv2.threshold(diff, thresh, 255, cv2.THRESH_BINARY)
    n, _, stats, cents = cv2.connectedComponentsWithStats(mask, connectivity=8)
    out = []
    for i in range(1, n):
        area = stats[i, cv2.CC_STAT_AREA]
        if min_area <= area <= max_area:
            out.append((cents[i, 0], cents[i, 1], float(area)))
    return out


def track(frames: list[np.ndarray], fps: float, gate_px: float = 120.0, max_gap: int = 6,
          established: int = 12, correct_lighting: bool = True) -> Track:
    """Follow the shuttle with a constant-velocity gate.

    A track still shorter than `established` that finds nothing for max_gap
    frames is dropped and a new one starts, so a false blob before the shot
    can't hold the tracker. An established track keeps bridging gaps, because
    a high clear leaves the top of the frame for a while.
    """
    if correct_lighting:
        bg, find = lighting.background(frames), lighting.detect_candidates
    else:
        bg, find = background(frames), detect_candidates
    segments: list[tuple[list[int], list[np.ndarray]]] = []
    found_f: list[int] = []
    found_uv: list[np.ndarray] = []
    prev = vel = None
    for i, frame in enumerate(frames):
        if found_f and len(found_f) < established and i - found_f[-1] > max_gap:
            segments.append((found_f, found_uv))
            found_f, found_uv, prev, vel = [], [], None, None
        cands = find(frame, bg)
        if not cands:
            continue
        pts = np.array([c[:2] for c in cands])
        if prev is None:
            choice = pts[int(np.argmax([c[2] for c in cands]))]
        else:
            gap = i - found_f[-1]
            pred = prev + (vel if vel is not None else 0) * gap
            d = np.linalg.norm(pts - pred, axis=1)
            j = int(np.argmin(d))
            if d[j] > gate_px * gap:
                continue
            choice = pts[j]
            vel = (choice - prev) / gap
        found_f.append(i)
        found_uv.append(choice)
        prev = choice
    segments.append((found_f, found_uv))
    best_f, best_uv = max(segments, key=lambda s: len(s[0]))
    return Track(np.array(best_f, dtype=int), np.array(best_uv, dtype=float).reshape(-1, 2), fps)


SETTLE_S = 0.25
# A rest needs watching at least this long; the pause at the top of a lob that ends a track is shorter.
WATCH_S = 0.08
SETTLE_PX_PER_STILL_PX = 3.0


def rest_index(frames, u, v, fps, still_px, still_frames=4):
    """Where the shuttle came to rest, or None (FlightFit.restIndex): still_frames steps under
    still_px, then staying within 3 x still_px of that point for SETTLE_S. The pause
    at the top of a lob seen from behind the court moves off again; a shuttle on the floor does not."""
    if fps <= LOW_RATE_FPS:
        return low_rate_rest_index(frames, u, v, fps, still_px)
    n = len(frames)
    if n < still_frames + 2:
        return None
    settle, window, run = SETTLE_PX_PER_STILL_PX * still_px, SETTLE_S * fps, 0
    for k in range(1, n):
        run = run + 1 if np.hypot(u[k] - u[k - 1], v[k] - v[k - 1]) < still_px else 0
        if run < still_frames:
            continue
        i = k - still_frames
        # Watched long enough: a track that ends during the pause at the top of a lob would
        # otherwise pass for a landing.
        if frames[-1] - frames[i] < WATCH_S * fps:
            return None
        j = i + 1
        while j < n and frames[j] - frames[i] <= window:
            if np.hypot(u[j] - u[i], v[j] - v[i]) > settle:
                break
            j += 1
        else:
            return i
    return None


# Filmed at this rate or less, a shuttle on the floor is a blurred spot that wanders and often rolls a
# little: at rest it stays within LOW_RATE_REST_PX_PER_STILL_PX x still_px of where it stopped, to the
# end of the path, for at least LOW_RATE_REST_S (FlightFit.lowRateRestIndex).
LOW_RATE_FPS = 60.0
LOW_RATE_REST_PX_PER_STILL_PX = 40.0
LOW_RATE_REST_S = 0.4


def low_rate_rest_index(frames, u, v, fps, still_px):
    """Rest at a low frame rate: the first point the path stays near to its end (FlightFit.lowRateRestIndex)."""
    n = len(frames); reach = LOW_RATE_REST_PX_PER_STILL_PX * still_px; best = None
    for i in range(n - 2, -1, -1):
        if any(np.hypot(u[j] - u[i], v[j] - v[i]) > reach for j in range(i + 1, n)):
            break
        span = frames[-1] - frames[i]
        if span >= LOW_RATE_REST_S * fps and n - 1 - i >= span / 2:
            best = i
    return best


def split_at_landing(tr: Track, still_px: float = 1.0, still_frames: int = 4) -> tuple[Track, int | None]:
    """Cut the track where the shuttle came to rest; returns (flight, first still frame)."""
    i = rest_index(tr.frames, tr.uv[:, 0], tr.uv[:, 1], tr.fps, still_px, still_frames)
    if i is None:
        return tr, None
    return Track(tr.frames[:i + 1], tr.uv[:i + 1], tr.fps), int(tr.frames[i])
