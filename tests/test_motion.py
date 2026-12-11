"""Moving-spot detection on a synthetic hand-held clip: a panning camera and a small white shuttle."""

import cv2
import numpy as np

from courtcmd import motion
from courtcmd.yellow import ShuttleChains


def _clip(n=40, w=360, h=640):
    rng = np.random.default_rng(3)
    # A textured hall bigger than the picture, so the camera can pan across it.
    # Sharp-edged blocks, like windows, chairs and floor lines, for the camera move to be matched on.
    hall = np.full((h + 200, w + 200, 3), 90, np.uint8)
    for _ in range(400):
        x, y = rng.integers(0, w + 200), rng.integers(0, h + 200)
        cv2.rectangle(hall, (int(x), int(y)), (int(x + rng.integers(4, 30)), int(y + rng.integers(4, 30))), rng.integers(30, 170, 3).tolist(), -1)
    frames, truth = [], []
    for i in range(n):
        dx, dy = int(60 + 2 * i), int(80 + i)   # the camera pans
        f = hall[dy:dy + h, dx:dx + w].copy()
        # A lob in hall coordinates, drawn where the panned camera sees it.
        hx, hy = 120 + 5 * i, 520 - 22 * i + 0.55 * i * i
        u, v = hx - dx + 100, hy - dy + 100
        cv2.circle(f, (int(round(u)), int(round(v))), 2, (235, 235, 235), -1)
        frames.append(f)
        truth.append((u, v))
    return frames, truth


def test_a_small_white_shuttle_is_followed_while_the_camera_pans():
    frames, truth = _clip()
    cands = motion.detect_frames(frames)
    hits = sum(any(np.hypot(c.u - u, c.v - v) < 3 for c in cs) for cs, (u, v) in zip(cands[1:-1], truth[1:-1]))
    assert hits >= 0.9 * (len(frames) - 2)
    # Hardly anything else: the hall's texture is cancelled with the camera's pan.
    assert np.mean([len(cs) for cs in cands[1:-1]]) < 3
    sc = ShuttleChains(30.0, 640)
    for i, cs in enumerate(cands):
        sc.add(i, cs)
    assert len(motion.flights(sc)) == 1
