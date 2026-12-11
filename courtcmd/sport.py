"""Everything the line-call pipeline needs to know about one sport's court,
object and scoring.

Mirrors android/court/.../Sport.kt number for number; tests/test_sport.py
evaluates the Kotlin definitions and fails if the two drift apart.

Court frame (metres): origin at the outer corner of the near-left sideline and
baseline, x across, y along, z up. Dimensions run to the outer edges of the
lines, so every line lies inside 0..width by 0..length and belongs to the area
it bounds.
"""

from dataclasses import dataclass, field
from enum import Enum
from typing import Callable

from .scoring import BADMINTON_SCORING, PickleballScoring, ScoringRules

LineRect = tuple[float, float, float, float]  # (x0, y0, x1, y1); corners may come in either order
Bounds = tuple[float, float, float, float]  # (x_min, x_max, y_min, y_max)


class Mode(Enum):
    SINGLES = "singles"
    DOUBLES = "doubles"


class LandingStyle(Enum):
    STOPS = "stops"  # a shuttle drops dead, so landing is where the track stops moving
    BOUNCES = "bounces"  # a ball carries on, so landing is the kink in the track; not implemented


@dataclass(frozen=True)
class Sport:
    name: str
    length: float
    width: float
    line_width: float
    lines: tuple[LineRect, ...]  # every painted line; the refinement template and court drawings come from this
    singles_bounds: Bounds
    doubles_bounds: Bounds
    net_height_at_posts_m: float
    net_height_at_centre_m: float
    net_post_x: tuple[float, float]  # left, right; posts may stand outside the sidelines
    terminal_velocity: float  # default for the shuttle or ball, m/s; a drop test measures the real one
    landing: LandingStyle
    # False while some part of the pipeline still assumes another sport; such a
    # sport is a reference definition only and must not be offered to the user.
    supported: bool
    scoring_for: Callable[[Mode], ScoringRules] = field(compare=False, repr=False)

    @property
    def net_y(self) -> float:
        return self.length / 2

    @property
    def outline(self) -> list[tuple[float, float]]:
        """Outer corners in the order calibration expects: near-left, near-right, far-right, far-left."""
        return [(0.0, 0.0), (self.width, 0.0), (self.width, self.length), (0.0, self.length)]

    @property
    def net_post_tops(self) -> list[tuple[float, float, float]]:
        return [(x, self.net_y, self.net_height_at_posts_m) for x in self.net_post_x]

    def bounds(self, mode: Mode) -> Bounds:
        """The area a rally shot must land in, line edges included."""
        return self.singles_bounds if mode is Mode.SINGLES else self.doubles_bounds

    def scoring(self, mode: Mode) -> ScoringRules:
        return self.scoring_for(mode)

    def __str__(self) -> str:
        return self.name


def _badminton() -> Sport:
    """BWF Laws of Badminton, Law 1 and Appendix."""
    l = 13.40
    wd = 6.10
    lw = 0.04
    s = 0.46  # outer doubles sideline edge to outer singles sideline edge
    net_y = l / 2
    short_service = 1.98  # from the net
    long_service_doubles = 0.76  # from the baseline
    return Sport(
        name="Badminton",
        length=l,
        width=wd,
        line_width=lw,
        lines=(
            (0.0, 0.0, wd, lw), (0.0, l - lw, wd, l),  # baselines
            (0.0, 0.0, lw, l), (wd - lw, 0.0, wd, l),  # doubles sidelines
            (s, 0.0, s + lw, l), (wd - s - lw, 0.0, wd - s, l),  # singles sidelines
            (0.0, long_service_doubles - lw, wd, long_service_doubles),
            (0.0, l - long_service_doubles, wd, l - long_service_doubles + lw),
            (0.0, net_y - short_service - lw, wd, net_y - short_service),
            (0.0, net_y + short_service, wd, net_y + short_service + lw),
            (wd / 2 - lw / 2, 0.0, wd / 2 + lw / 2, net_y - short_service),  # centre lines
            (wd / 2 - lw / 2, net_y + short_service, wd / 2 + lw / 2, l),
        ),
        singles_bounds=(s, wd - s, 0.0, l),
        doubles_bounds=(0.0, wd, 0.0, l),
        net_height_at_posts_m=1.55,
        net_height_at_centre_m=1.524,
        net_post_x=(0.0, wd),  # posts stand on the doubles sidelines
        terminal_velocity=6.8,  # feather shuttles measure about 6.5 to 6.9 m/s
        landing=LandingStyle.STOPS,
        supported=True,
        scoring_for=lambda mode: BADMINTON_SCORING,
    )


def _pickleball() -> Sport:
    """USA Pickleball rulebook, section 2. Singles and doubles share one court
    with no singles sidelines and no long service line; the centre lines only
    run from each non-volley line to the baseline.

    Not supported end to end: landing detection assumes a shuttle that stops,
    the detector is tuned for a shuttle, and nothing calls a serve into the kitchen.
    """
    ft = 0.3048
    inch = 0.0254
    l = 44 * ft
    wd = 20 * ft
    lw = 2 * inch
    net_y = l / 2
    kitchen = 7 * ft  # net to the outer edge of the non-volley line
    court = (0.0, wd, 0.0, l)
    return Sport(
        name="Pickleball",
        length=l,
        width=wd,
        line_width=lw,
        lines=(
            (0.0, 0.0, wd, lw), (0.0, l - lw, wd, l),  # baselines
            (0.0, 0.0, lw, l), (wd - lw, 0.0, wd, l),  # sidelines
            # The non-volley line is part of the kitchen, so it lies on the net side of the 7 ft mark.
            (0.0, net_y - kitchen, wd, net_y - kitchen + lw),
            (0.0, net_y + kitchen - lw, wd, net_y + kitchen),
            (wd / 2 - lw / 2, 0.0, wd / 2 + lw / 2, net_y - kitchen),  # centre lines
            (wd / 2 - lw / 2, net_y + kitchen, wd / 2 + lw / 2, l),
        ),
        singles_bounds=court,
        doubles_bounds=court,
        net_height_at_posts_m=36 * inch,  # the rule sets it at the sidelines; the posts carry it on
        net_height_at_centre_m=34 * inch,
        net_post_x=(-12 * inch, wd + 12 * inch),  # posts are 22 ft apart, 12 in outside each sideline
        # Rough: 26 g, 74 mm, drag coefficient about 0.4. Holes and spin make
        # the real value uncertain; measure it before trusting a fit.
        terminal_velocity=16.0,
        landing=LandingStyle.BOUNCES,
        supported=False,
        scoring_for=lambda mode: PickleballScoring(doubles=mode is Mode.DOUBLES),
    )


BADMINTON = _badminton()
PICKLEBALL = _pickleball()
SPORTS = (BADMINTON, PICKLEBALL)
