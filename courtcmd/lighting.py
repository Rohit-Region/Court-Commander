"""Shuttle detection that survives flickering and dim lights.

Hall lights on 50 Hz mains ripple at 100 Hz. A 1/1000 s shutter samples a
different point of that ripple in every frame, and a rolling shutter samples
it row by row, so the whole picture pulses and carries moving horizontal
bands. Against a fixed background, those bands look like huge foreground
blobs. The fix: estimate each row's brightness relative to the background
(a robust median along the row, so the shuttle and players don't skew it) and
compare the frame against the background scaled by that gain.

A long shutter that averages the ripple away (10 ms) would smear a smash
across 1.5 m, so flicker has to be removed in software, not avoided.

Dim halls force a high camera gain, which means more noise. A fixed
threshold then either misses the shuttle or fires on noise, so the threshold
follows the measured noise of each frame, after a small blur that matches
the shuttle's size and averages the noise down.
"""

from dataclasses import dataclass

import cv2
import numpy as np

MIN_GAIN = 0.25  # rows darker than this (lights nearly off) carry no usable signal
NOISE_K = 6.0  # detection threshold in noise standard deviations
MIN_THRESH = 12.0  # grey levels; the floor under the noise-based threshold
GAIN_SLACK = 0.06  # the row-gain estimate is good to a few percent, so bright paint needs headroom
BLUR_SIGMA_PX = 1.0  # about the size of a distant shuttle


def row_gain(frame: np.ndarray, bg: np.ndarray) -> np.ndarray:
    """Brightness of each image row relative to the background, smoothed down the frame."""
    f = frame[:, ::2].astype(np.float32)
    b = bg[:, ::2].astype(np.float32)
    ratio = np.where(b > 20, f / np.maximum(b, 1), np.nan)
    with np.errstate(all="ignore"):
        g = np.nanmedian(ratio, axis=1)
    g = np.where(np.isfinite(g), g, np.nanmedian(g) if np.isfinite(g).any() else 1.0)
    # Light enough to remove noise, but narrow enough to follow the sharp
    # trough of a light that switches fully off each cycle.
    sigma = max(3.0, len(g) / 100)
    return cv2.GaussianBlur(g.reshape(-1, 1).astype(np.float32), (1, 0), sigmaX=0, sigmaY=sigma).ravel()


def background(frames: list[np.ndarray], samples: int = 25) -> np.ndarray:
    """Median background of flicker-corrected frames."""
    idx = np.linspace(0, len(frames) - 1, min(samples, len(frames))).astype(int)
    rough = np.median(np.stack([frames[i] for i in idx]), axis=0).astype(np.float32)
    flat = []
    for i in idx:
        g = row_gain(frames[i], rough)
        flat.append(frames[i].astype(np.float32) / np.maximum(g, MIN_GAIN)[:, None])
    return np.clip(np.median(np.stack(flat), axis=0), 0, 255).astype(np.uint8)


def foreground(frame: np.ndarray, bg: np.ndarray) -> tuple[np.ndarray, np.ndarray, float]:
    """Blurred brightening over the gain-matched background, a per-pixel
    threshold for it, and the measured noise (grey levels, after the blur)."""
    g = row_gain(frame, bg)
    expected = g[:, None] * bg.astype(np.float32)
    diff = frame.astype(np.float32) - expected
    diff[g < MIN_GAIN] = 0
    diff = cv2.GaussianBlur(diff, (0, 0), BLUR_SIGMA_PX)
    sample = diff[::4, ::4]
    noise = 1.4826 * float(np.median(np.abs(sample - np.median(sample))))
    # A gain error leaves a residual in proportion to the background, largest on
    # the bright painted lines, so the threshold grows with the background.
    slack = GAIN_SLACK * bg.astype(np.float32) * np.maximum(g, 1.0)[:, None]
    thresh = max(MIN_THRESH, NOISE_K * noise) + slack
    return diff, thresh, noise


def detect_candidates(frame: np.ndarray, bg: np.ndarray, min_area: int = 2,
                      max_area: int = 4000) -> list[tuple[float, float, float]]:
    """(u, v, area) of bright foreground blobs, robust to flicker and noise."""
    diff, thresh, _ = foreground(frame, bg)
    mask = (diff > thresh).astype(np.uint8)
    n, labels, stats, _ = cv2.connectedComponentsWithStats(mask, connectivity=8)
    out = []
    for i in range(1, n):
        area = stats[i, cv2.CC_STAT_AREA]
        if not min_area <= area <= max_area:
            continue
        # Brightness-weighted centre: the blur widens the blob, and its faint
        # fringe would pull a plain centroid off the shuttle.
        x, y, w, h = stats[i, :4]
        win = (labels[y:y + h, x:x + w] == i) * diff[y:y + h, x:x + w]
        total = float(win.sum())
        vs, us = np.mgrid[y:y + h, x:x + w]
        out.append((float((win * us).sum() / total), float((win * vs).sum() / total), float(area)))
    return out


@dataclass
class LightReport:
    flicker_depth: float  # half the peak-to-peak frame brightness swing, relative to the mean
    dark_frame_share: float  # frames with rows too dark to use
    noise: float  # grey levels, after the detection blur
    advice: list[str]


def measure(frames: list[np.ndarray], bg: np.ndarray) -> LightReport:
    """Lighting check for the placement coach, from a second of empty-court video."""
    gains = [row_gain(f, bg) for f in frames]
    means = np.array([g.mean() for g in gains])
    depth = float((np.percentile(means, 98) - np.percentile(means, 2)) / 2 / means.mean())
    dark = float(np.mean([g.min() < MIN_GAIN for g in gains]))
    noise = float(np.median([foreground(f, bg)[2] for f in frames[:: max(1, len(frames) // 10)]]))
    advice = []
    if depth > 0.1:
        advice.append(f"Lights flicker about {depth:.0%}. The app corrects this.")
    if dark > 0.05:
        advice.append(f"In {dark:.0%} of frames the lights are almost off. Calls still work but tracks "
                      "have gaps; switch to steadier lights if you can.")
    if noise > 3:
        advice.append("The court is dim, so the picture is noisy. Turn on more lights, or expect "
                      "more NO CALL results on fast shots.")
    return LightReport(depth, dark, noise, advice or ["Lighting is good."])
