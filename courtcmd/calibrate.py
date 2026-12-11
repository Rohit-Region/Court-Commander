"""Tap the court corners (and net-post tops) on a real clip.

Usage: python -m courtcmd.calibrate CLIP.mp4 OUT.json [--focal-px F]

Click, in order:
  1 near-left corner, 2 near-right, 3 far-right, 4 far-left
    (outer corners of the doubles court, seen from the camera)
  5 top of the left net post, 6 top of the right net post (optional)
Keys: u = undo, Enter = save, Esc = quit without saving.

A few pixels of error is fine: the pipeline snaps the corners onto the
painted lines. The post tops are what fix the focal length, so tap them
carefully, or pass --focal-px from the phone's camera metadata instead.
"""

import argparse
import json

import cv2
import numpy as np

from . import detect

LABELS = ["near-left corner", "near-right corner", "far-right corner", "far-left corner",
          "left net-post top", "right net-post top"]
MAX_VIEW_W = 1600


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("video")
    ap.add_argument("out")
    ap.add_argument("--focal-px", type=float)
    args = ap.parse_args(argv)

    frames, _ = detect.read_frames(args.video)
    still = cv2.cvtColor(detect.background(frames), cv2.COLOR_GRAY2BGR)  # players and shuttle removed
    h, w = still.shape[:2]
    scale = min(1.0, MAX_VIEW_W / w)
    points: list[tuple[float, float]] = []

    def on_mouse(event, x, y, *_):
        if event == cv2.EVENT_LBUTTONDOWN and len(points) < len(LABELS):
            points.append((x / scale, y / scale))

    win = "Court Commander calibration"
    cv2.namedWindow(win)
    cv2.setMouseCallback(win, on_mouse)
    while True:
        view = cv2.resize(still, (int(w * scale), int(h * scale)))
        for i, (u, v) in enumerate(points):
            p = (int(u * scale), int(v * scale))
            cv2.circle(view, p, 5, (0, 0, 255), -1)
            cv2.putText(view, str(i + 1), (p[0] + 8, p[1] - 8), cv2.FONT_HERSHEY_SIMPLEX, 0.7, (0, 0, 255), 2)
        prompt = f"Click {len(points) + 1}: {LABELS[len(points)]}" if len(points) < len(LABELS) else "Enter to save"
        if len(points) == 4:
            prompt += "   (or Enter to skip posts)"
        cv2.putText(view, prompt, (12, 32), cv2.FONT_HERSHEY_SIMPLEX, 0.9, (0, 255, 255), 2)
        cv2.imshow(win, view)
        key = cv2.waitKey(30) & 0xFF
        if key == 27:
            cv2.destroyAllWindows()
            return 1
        if key == ord("u") and points:
            points.pop()
        if key in (13, 10) and len(points) in (4, 6):
            break
    cv2.destroyAllWindows()

    cfg = {"size": [w, h], "corners": np.round(points[:4], 2).tolist()}
    if len(points) == 6:
        cfg["net_post_tops"] = np.round(points[4:], 2).tolist()
    if args.focal_px:
        cfg["focal_px"] = args.focal_px
    if "net_post_tops" not in cfg and "focal_px" not in cfg:
        print("Warning: no post tops or focal length; speed estimates will be unreliable.")
    with open(args.out, "w") as fh:
        json.dump(cfg, fh, indent=2)
    print(f"Saved {args.out}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
