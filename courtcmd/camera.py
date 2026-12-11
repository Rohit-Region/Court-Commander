"""Camera model recovered from the four court corners.

The homography alone is enough for line calls: the landing point is on the
floor. Speed needs a full pinhole camera (intrinsics + pose) so a 3D flight
can be projected and fitted. With principal point at the image centre and
square pixels, the focal length falls out of the same homography, so the
user only has to mark four corners.
"""

import json
from dataclasses import dataclass

import cv2
import numpy as np

from . import court
from .sport import BADMINTON, Sport


@dataclass
class Camera:
    K: np.ndarray       # 3x3 intrinsics
    rvec: np.ndarray    # world -> camera rotation (Rodrigues)
    tvec: np.ndarray    # world -> camera translation
    H_img_to_floor: np.ndarray
    size: tuple[int, int]  # (width, height)

    def project(self, pts3d: np.ndarray) -> np.ndarray:
        pts, _ = cv2.projectPoints(np.asarray(pts3d, dtype=np.float64).reshape(-1, 3),
                                   self.rvec, self.tvec, self.K, None)
        return pts.reshape(-1, 2)

    def image_to_floor(self, uv) -> np.ndarray:
        pts = np.asarray(uv, dtype=np.float64).reshape(-1, 1, 2)
        return cv2.perspectiveTransform(pts, self.H_img_to_floor).reshape(-1, 2)

    def floor_metres_per_pixel(self, uv) -> float:
        """Worst-case floor distance moved by a one-pixel image error at uv."""
        u, v = uv
        base = self.image_to_floor([u, v])[0]
        steps = self.image_to_floor([[u + 1, v], [u, v + 1]])
        return float(max(np.linalg.norm(s - base) for s in steps))

    def centre(self) -> np.ndarray:
        R, _ = cv2.Rodrigues(self.rvec)
        return (-R.T @ self.tvec).ravel()


def focal_from_homography(H_floor_to_img: np.ndarray, size: tuple[int, int]) -> float:
    """Zhang's orthonormality constraints with a known principal point and zero skew."""
    w, h = size
    T = np.array([[1, 0, -w / 2], [0, 1, -h / 2], [0, 0, 1]], dtype=float)
    Hc = T @ H_floor_to_img
    (a1, b1, c1), (a2, b2, c2) = Hc[:, 0], Hc[:, 1]
    estimates = []
    if abs(c1 * c2) > 1e-12:
        estimates.append(-(a1 * a2 + b1 * b2) / (c1 * c2))
    if abs(c1**2 - c2**2) > 1e-12:
        estimates.append(-(a1**2 + b1**2 - a2**2 - b2**2) / (c1**2 - c2**2))
    estimates = [e for e in estimates if e > 0]
    if not estimates:
        raise ValueError("Cannot recover focal length from this view; pass focal_px explicitly.")
    return float(np.sqrt(np.median(estimates)))


NET_POST_TOPS = np.array(BADMINTON.net_post_tops)


def from_corners(corners_px, size: tuple[int, int], focal_px: float | None = None,
                 post_tops_px=None, sport: Sport = BADMINTON) -> Camera:
    """corners_px: image points of the outer court corners in court.outline_points() order.

    Focal length, best source first: focal_px from the phone's camera
    metadata; else the two net-post tops, whose height breaks the flat-floor
    ambiguity; else the homography alone, which is fragile (a fraction of a
    pixel of corner error can shift it by 20%).
    """
    img = np.asarray(corners_px, dtype=np.float64)
    floor = np.asarray(court.outline_points(sport), dtype=np.float64)
    H_floor_to_img, _ = cv2.findHomography(floor, img)
    obj = np.hstack([floor, np.zeros((4, 1))])
    if focal_px:
        f = focal_px
    elif post_tops_px is not None:
        f = _focal_from_posts(obj, img, np.asarray(post_tops_px, float), size, np.array(sport.net_post_tops))
    else:
        f = focal_from_homography(H_floor_to_img, size)
    K = _intrinsics(f, size)
    ok, rvec, tvec = cv2.solvePnP(obj, img, K, None, flags=cv2.SOLVEPNP_IPPE)
    if not ok:
        raise ValueError("solvePnP failed for these corners")
    return Camera(K, rvec, tvec, np.linalg.inv(H_floor_to_img), size)


def _intrinsics(f: float, size) -> np.ndarray:
    w, h = size
    return np.array([[f, 0, w / 2], [0, f, h / 2], [0, 0, 1]])


def _focal_from_posts(obj, img, posts_px, size, post_tops=NET_POST_TOPS) -> float:
    """Pick the focal length whose floor-only pose best predicts the tapped post tops."""
    from scipy.optimize import minimize_scalar

    def err(f):
        K = _intrinsics(f, size)
        ok, rvec, tvec = cv2.solvePnP(obj, img, K, None, flags=cv2.SOLVEPNP_IPPE)
        if not ok:
            return 1e9
        proj, _ = cv2.projectPoints(post_tops, rvec, tvec, K, None)
        return float(np.sum((proj.reshape(-1, 2) - posts_px) ** 2))

    w = size[0]
    res = minimize_scalar(err, bounds=(0.3 * w, 3.0 * w), method="bounded", options={"xatol": 0.5})
    return float(res.x)


def load(path: str, frame_gray: np.ndarray | None = None) -> Camera:
    """Calibration JSON:
        {"size": [w, h], "corners": [[u, v] x4],
         "focal_px": optional, "net_post_tops": optional [[u, v] left, [u, v] right]}

    With a frame of the empty court, the tapped corners are refined against
    the painted lines first; hand taps are only good to a few pixels, which
    is several centimetres at the far end of the court.
    """
    with open(path) as fh:
        cfg = json.load(fh)
    corners = cfg["corners"]
    if frame_gray is not None:
        corners = refine_corners(frame_gray, corners)
    return from_corners(corners, tuple(cfg["size"]), cfg.get("focal_px"), cfg.get("net_post_tops"))


_TOP_PX_PER_M = 100
_TOP_MARGIN_M = 0.5


def _top_down_template(sport: Sport = BADMINTON) -> tuple[np.ndarray, np.ndarray]:
    """Ideal court lines as a top-down image, and the floor-metres -> template-pixel map."""
    s, m = _TOP_PX_PER_M, _TOP_MARGIN_M
    S = np.array([[s, 0, s * m], [0, s, s * m], [0, 0, 1.0]])
    w = int(round((sport.width + 2 * m) * s))
    h = int(round((sport.length + 2 * m) * s))
    tmpl = np.zeros((h, w), np.uint8)
    for x0, y0, x1, y1 in court.line_rects(sport):
        p0 = S @ [x0, y0, 1]
        p1 = S @ [x1, y1, 1]
        cv2.rectangle(tmpl, (int(round(p0[0])), int(round(p0[1]))),
                      (int(round(p1[0])), int(round(p1[1]))), 255, -1)
    return tmpl, S


def refine_corners(frame_gray: np.ndarray, corners_px, sport: Sport = BADMINTON) -> list[list[float]]:
    """Align every painted line, not just four corners, with an ECC homography fit.

    The frame is warped to a top-down view with the tapped homography, then
    ECC finds the small correction that best overlays the ideal court lines.
    Coarse-to-fine blurring widens the capture range to roughly 10 cm.
    """
    floor = np.asarray(court.outline_points(sport), dtype=np.float64)
    H_floor_to_img, _ = cv2.findHomography(floor, np.asarray(corners_px, dtype=np.float64))
    tmpl, S = _top_down_template(sport)
    M = S @ np.linalg.inv(H_floor_to_img)  # image -> template pixels
    warped = cv2.warpPerspective(frame_gray, M, (tmpl.shape[1], tmpl.shape[0]))
    W = np.eye(3, dtype=np.float32)
    criteria = (cv2.TERM_CRITERIA_EPS | cv2.TERM_CRITERIA_COUNT, 200, 1e-6)
    for blur in (15, 7, 3):
        t = cv2.GaussianBlur(tmpl, (blur, blur), 0)
        i = cv2.GaussianBlur(warped, (blur, blur), 0)
        try:
            _, W = cv2.findTransformECC(t, i, W, cv2.MOTION_HOMOGRAPHY, criteria, None, 1)
        except cv2.error:
            return [list(map(float, c)) for c in corners_px]  # keep the taps rather than fail
    # template x  <->  warped W x  <->  image M^-1 W x, and template x = S floor.
    H_new = np.linalg.inv(M) @ W.astype(np.float64) @ S
    pts = cv2.perspectiveTransform(floor.reshape(-1, 1, 2), H_new).reshape(-1, 2)
    return pts.tolist()


def look_at(position, target, size: tuple[int, int], hfov_deg: float) -> Camera:
    """A synthetic camera, used to render test footage with known geometry."""
    w, h = size
    f = (w / 2) / np.tan(np.radians(hfov_deg) / 2)
    K = np.array([[f, 0, w / 2], [0, f, h / 2], [0, 0, 1]])
    c = np.asarray(position, dtype=float)
    fwd = np.asarray(target, dtype=float) - c
    fwd /= np.linalg.norm(fwd)
    right = np.cross(fwd, [0, 0, 1.0])
    right /= np.linalg.norm(right)
    down = np.cross(fwd, right)
    R = np.vstack([right, down, fwd])
    rvec, _ = cv2.Rodrigues(R)
    tvec = (-R @ c).reshape(3, 1)
    cam = Camera(K, rvec, tvec, np.eye(3), size)
    corners = cam.project(np.hstack([np.asarray(court.outline_points()), np.zeros((4, 1))]))
    H_floor_to_img, _ = cv2.findHomography(np.asarray(court.outline_points()), corners)
    cam.H_img_to_floor = np.linalg.inv(H_floor_to_img)
    return cam
