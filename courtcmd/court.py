"""Court geometry and in/out classification.

Court frame (metres): origin at the outer corner of the doubles sideline and
the near baseline. x runs across the court (0..6.10 for badminton), y runs
along it (0..13.40), z is up. Dimensions are measured to the outer edges of
the lines, and a line belongs to the area it bounds, so a shuttle whose base
touches any part of a boundary line is IN. The numbers live in sport.py; the
module constants are the badminton ones.
"""

from dataclasses import dataclass
from enum import Enum

import numpy as np

from .sport import BADMINTON, Mode, Sport

LENGTH = BADMINTON.length
DOUBLES_WIDTH = BADMINTON.width
SINGLES_INSET = BADMINTON.bounds(Mode.SINGLES)[0]  # outer doubles sideline edge to outer singles sideline edge
LINE_WIDTH = BADMINTON.line_width
NET_Y = BADMINTON.net_y
NET_POST_HEIGHT = BADMINTON.net_height_at_posts_m


class Verdict(Enum):
    IN = "IN"
    OUT = "OUT"
    TOO_CLOSE = "TOO CLOSE TO CALL"
    NO_CALL = "NO CALL (unreliable track)"


@dataclass(frozen=True)
class Call:
    verdict: Verdict
    margin_m: float  # signed distance to the nearest boundary; positive = inside
    sigma_m: float


def rally_bounds(mode: Mode, sport: Sport = BADMINTON) -> tuple[float, float, float, float]:
    """(x_min, x_max, y_min, y_max) of the rally playing area, line edges included."""
    return sport.bounds(mode)


def nearest_boundary(x: float, y: float, mode: Mode,
                     sport: Sport = BADMINTON) -> tuple[float, tuple[float, float]]:
    """Signed distance to the nearest boundary edge (positive = inside) and that edge's normal."""
    x0, x1, y0, y1 = rally_bounds(mode, sport)
    options = [(x - x0, (1.0, 0.0)), (x1 - x, (1.0, 0.0)), (y - y0, (0.0, 1.0)), (y1 - y, (0.0, 1.0))]
    return min(options, key=lambda o: o[0])


def signed_margin(x: float, y: float, mode: Mode, sport: Sport = BADMINTON) -> float:
    return nearest_boundary(x, y, mode, sport)[0]


def classify(x: float, y: float, mode: Mode, cov, k_sigma: float = 2.0, sport: Sport = BADMINTON) -> Call:
    """Call IN/OUT, refusing to decide when the landing is within k_sigma of a line edge.

    cov is the 2x2 landing covariance; only its component across the nearest
    line matters, because sliding along a sideline cannot change the call.
    Refusing is deliberate: a wrong confident call is worse than no call.
    """
    margin, normal = nearest_boundary(x, y, mode, sport)
    n = np.asarray(normal)
    sigma = float(np.sqrt(n @ np.asarray(cov) @ n))
    if abs(margin) < k_sigma * sigma:
        verdict = Verdict.TOO_CLOSE
    else:
        verdict = Verdict.IN if margin >= 0 else Verdict.OUT
    return Call(verdict, margin, sigma)


def outline_points(sport: Sport = BADMINTON) -> list[tuple[float, float]]:
    """Outer court corners on the floor, in the order calibration expects:
    near-left, near-right, far-right, far-left (as seen from behind the near baseline)."""
    return sport.outline


def line_rects(sport: Sport = BADMINTON) -> list[tuple[float, float, float, float]]:
    """Every court line as (x0, y0, x1, y1) floor rectangles, used for rendering."""
    return list(sport.lines)
