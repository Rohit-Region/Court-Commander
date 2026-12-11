"""Small moving objects in a hand-held video, whatever their colour.

The yellow detector needs the shuttle's colour, and in a shrunk, shared video
a white feather shuttle, or a yellow one washed out by compression, has none.
What it still has is motion: a small light spot that is somewhere new every
frame. Each frame is compared with the frames either side after cancelling the
camera's own pan (a plane-to-plane map fitted to the background), so the
walls, floor lines and windows drop out and only what moved remains. A spot
must be lighter than where the neighbouring frames put the background (a
shuttle against floor or curtain), small, and away from the big moving
patches that are players.

A shuttle lying still on the floor does not move, so this finds flights only;
rest is read from the track ending.
"""

import cv2
import numpy as np

from .yellow import Candidate, ShuttleChains

# Brightening over the background in both neighbouring frames, grey levels.
MIN_BRIGHTER = 25
# Any change this big belongs to something moving, used to find the players.
MOVED = 15
# Moving patches bigger than this, per 640 pixels of picture, are players or rackets.
PLAYER_AREA_640 = 60
# Spots bigger than this, per 640 pixels of picture, are not a shuttle.
MAX_SPOT_AREA_640 = 30
MAX_SPOT_SIDE_640 = 8
# Background matches needed to trust a camera move.
MIN_MATCHES = 20

# A colourless flight: followed for this long, this smoothly. Not straightness: a lob seen from the
# side goes up and comes back down.
MIN_FLIGHT_S = 0.6
MAX_MISFIT_640 = 1.5
# A far player is too small to mask as a player, and their shirt against a dark wall gives smooth
# little chains; a flight crosses a good part of the picture.
MIN_TRAVEL_640 = 120.0


def _gray(f):
    return cv2.GaussianBlur(cv2.cvtColor(f, cv2.COLOR_BGR2GRAY), (3, 3), 0)


class _Mover:
    """Puts one frame's picture onto another's camera, from background features matched between them."""

    def __init__(self, grays):
        self.grays = grays
        orb = cv2.ORB_create(1500)
        self.feats = [orb.detectAndCompute(g, None) for g in grays]
        self.bf = cv2.BFMatcher(cv2.NORM_HAMMING, crossCheck=True)

    def onto(self, i, j):
        (ka, da), (kb, db) = self.feats[i], self.feats[j]
        if da is None or db is None:
            return None
        m = self.bf.match(da, db)
        if len(m) < MIN_MATCHES:
            return None
        a = np.float32([ka[x.queryIdx].pt for x in m])
        b = np.float32([kb[x.trainIdx].pt for x in m])
        h, _ = cv2.findHomography(b, a, cv2.RANSAC, 2.0)
        if h is None:
            return None
        g = self.grays[i]
        return cv2.warpPerspective(self.grays[j], h, (g.shape[1], g.shape[0]), borderValue=0)


def detect_frames(frames: list[np.ndarray]) -> list[list[Candidate]]:
    """Small light movers in every frame, in pixels; the first and last frames have none."""
    grays = [_gray(f) for f in frames]
    mover = _Mover(grays)
    h, w = grays[0].shape
    k = max(h, w) / 640
    player_area, max_area, max_side = PLAYER_AREA_640 * k * k, MAX_SPOT_AREA_640 * k * k, MAX_SPOT_SIDE_640 * k
    grow = np.ones((int(9 * k) | 1, int(9 * k) | 1), np.uint8)
    out = [[]]
    for i in range(1, len(grays) - 1):
        p, n = mover.onto(i, i - 1), mover.onto(i, i + 1)
        if p is None or n is None:
            out.append([])
            continue
        g = grays[i].astype(np.int16)
        d1, d2 = g - p, g - n
        d = np.minimum(d1, d2)
        # Outside either neighbour's picture there is nothing to compare with.
        d[(p == 0) | (n == 0)] = 0
        moved = (np.minimum(np.abs(d1), np.abs(d2)) >= MOVED).astype(np.uint8)
        nb, lb, sb, _ = cv2.connectedComponentsWithStats(moved, 8)
        big = [c for c in range(1, nb) if sb[c, cv2.CC_STAT_AREA] > player_area]
        players = cv2.dilate(np.isin(lb, big).astype(np.uint8), grow)
        num, _, st, ce = cv2.connectedComponentsWithStats((d >= MIN_BRIGHTER).astype(np.uint8), 8)
        spots = []
        for c in range(1, num):
            area = int(st[c, cv2.CC_STAT_AREA])
            cx, cy = ce[c]
            if area <= max_area and max(st[c, 2], st[c, 3]) <= max_side and not players[int(cy), int(cx)]:
                spots.append(Candidate(float(cx), float(cy), area, 0.0, 0.0, float(grays[i][int(cy), int(cx)])))
        out.append(spots)
    out.append([])
    return out


def flight_like(sc: ShuttleChains, c) -> bool:
    """A chain of colourless spots that moves like a shuttle: long, smooth and going somewhere.

    The colour-trained flight score cannot judge spots with no colour, so this asks only what any
    flight must do. Players' arms and rackets give short, jerky chains; they fail on time or misfit.
    """
    k = sc.scale * 1920 / 640
    if c.frames[-1] - c.frames[0] < MIN_FLIGHT_S * sc.fps:
        return False
    return c.travelled() >= MIN_TRAVEL_640 * k and c.misfit(sc.curve_window) <= MAX_MISFIT_640 * k


def flights(sc: ShuttleChains) -> list:
    return [c for c in sc.chains() if flight_like(sc, c)]
