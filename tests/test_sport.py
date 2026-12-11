import hashlib
import re
from pathlib import Path

import numpy as np
import pytest

from courtcmd import camera, court, physics, synth
from courtcmd.scoring import BADMINTON_SCORING, GameScore, MatchState, PickleballScoring, Team
from courtcmd.sport import BADMINTON, PICKLEBALL, LandingStyle, Mode

FT = 0.3048
INCH = 0.0254
pb = PICKLEBALL

SPORT_KT = (Path(__file__).resolve().parents[1]
            / "android/court/src/main/java/com/courtcommander/court/Sport.kt")


# --- badminton is unchanged --------------------------------------------------

def test_badminton_keeps_the_court_constants():
    b = BADMINTON
    assert (court.LENGTH, court.DOUBLES_WIDTH, court.LINE_WIDTH) == (13.40, 6.10, 0.04)
    assert court.SINGLES_INSET == 0.46
    assert court.NET_Y == 6.7 and court.NET_POST_HEIGHT == 1.55
    assert court.outline_points() == b.outline == [(0.0, 0.0), (6.10, 0.0), (6.10, 13.40), (0.0, 13.40)]
    assert court.rally_bounds(Mode.SINGLES) == (0.46, 6.10 - 0.46, 0.0, 13.40)
    assert camera.NET_POST_TOPS.tolist() == [[0.0, 6.7, 1.55], [6.10, 6.7, 1.55]]
    assert len(b.lines) == 12
    assert physics.DEFAULT_VT == b.terminal_velocity == 6.8
    assert b.landing is LandingStyle.STOPS
    assert b.supported
    assert b.scoring(Mode.SINGLES) is BADMINTON_SCORING


def test_badminton_refinement_template_is_pixel_identical():
    # Hash of the template before the court numbers moved into sport.py. Any
    # change here shifts every refined calibration and the golden fixtures.
    tmpl, S = camera._top_down_template()
    assert tmpl.shape == (1440, 710)
    assert S.tolist() == [[100.0, 0.0, 50.0], [0.0, 100.0, 50.0], [0.0, 0.0, 1.0]]
    assert hashlib.sha256(tmpl.tobytes()).hexdigest() == \
        "5ad6b64126338dbabb843e55c801ff284d52c0311e817281342c1131684340e6"


# --- pickleball, mirroring SportTest.kt --------------------------------------

def test_pickleball_court_is_20_by_44_feet_with_2_inch_lines():
    assert pb.width == pytest.approx(20 * FT, abs=1e-12)
    assert pb.width == pytest.approx(6.096, abs=1e-9)
    assert pb.length == pytest.approx(13.4112, abs=1e-9)
    assert pb.line_width == pytest.approx(0.0508, abs=1e-9)
    assert pb.net_y == pytest.approx(6.7056, abs=1e-9)


def test_pickleball_net_is_36_inches_at_the_sidelines_and_34_in_the_middle():
    assert pb.net_height_at_posts_m == pytest.approx(0.9144, abs=1e-9)
    assert pb.net_height_at_centre_m == pytest.approx(0.8636, abs=1e-9)
    left, right = pb.net_post_tops
    assert right[0] - left[0] == pytest.approx(22 * FT, abs=1e-9)
    assert left[0] == pytest.approx(-12 * INCH, abs=1e-9)
    assert left[1] == pb.net_y


def test_kitchen_lines_sit_7_feet_from_the_net_and_belong_to_the_kitchen():
    across = [r for r in pb.lines if r[0] == 0.0 and r[2] == pb.width and r[1] > 1.0 and r[3] < pb.length - 1.0]
    assert len(across) == 2
    near, far = sorted(across, key=lambda r: r[1])
    assert pb.net_y - near[1] == pytest.approx(7 * FT, abs=1e-9)  # outer edge, away from the net
    assert near[3] - near[1] == pytest.approx(pb.line_width, abs=1e-9)
    assert far[3] - pb.net_y == pytest.approx(7 * FT, abs=1e-9)


def test_pickleball_has_no_singles_sidelines_or_long_service_line_and_centre_lines_stop_at_the_kitchen():
    assert len(pb.lines) == 8  # 2 baselines, 2 sidelines, 2 kitchen lines, 2 centre lines
    centre = [r for r in pb.lines if r[0] > 1.0 and r[2] < pb.width - 1.0]
    assert len(centre) == 2
    kitchen = 7 * FT
    assert not any(min(r[1], r[3]) < pb.net_y + kitchen and max(r[1], r[3]) > pb.net_y - kitchen for r in centre)
    assert (centre[0][0] + centre[0][2]) / 2 == pytest.approx(pb.width / 2, abs=1e-12)
    for x0, y0, x1, y1 in pb.lines:
        assert x0 >= 0 and x1 <= pb.width and y0 >= 0 and y1 <= pb.length + 1e-12


def test_singles_and_doubles_share_the_whole_pickleball_court():
    full = (0.0, pb.width, 0.0, pb.length)
    assert court.rally_bounds(Mode.SINGLES, pb) == full
    assert court.rally_bounds(Mode.DOUBLES, pb) == full
    zero = np.zeros((2, 2))
    # Outside the badminton singles line but inside a pickleball singles court.
    assert court.classify(0.30, 3.0, Mode.SINGLES, zero).verdict is court.Verdict.OUT
    assert court.classify(0.30, 3.0, Mode.SINGLES, zero, sport=pb).verdict is court.Verdict.IN
    assert court.classify(3.0, 13.42, Mode.DOUBLES, zero, sport=pb).verdict is court.Verdict.OUT


def test_pickleball_is_marked_not_yet_supported():
    assert not pb.supported
    assert pb.landing is LandingStyle.BOUNCES
    assert pb.terminal_velocity > 2 * BADMINTON.terminal_velocity
    assert isinstance(pb.scoring(Mode.DOUBLES), PickleballScoring) and pb.scoring(Mode.DOUBLES).doubles
    assert not pb.scoring(Mode.SINGLES).doubles
    assert MatchState((), GameScore(0, 0), Team.A, True, None, None).server_number is None


# --- parity with Kotlin ------------------------------------------------------

def _kotlin_sports() -> dict[str, dict]:
    """Evaluate the Sport definitions in Sport.kt as written.

    Each definition is a `run { val ...; Sport(...) }` block of plain numeric
    expressions, which is valid Python once comments, lambdas and `val` are
    dropped. Evaluating the source, rather than keeping a copied fixture,
    catches a change made on either side. Anything outside that subset (a new
    helper, `if`, `?:`) raises here, which is the cue to extend this reader.
    """
    src = SPORT_KT.read_text()
    out = {}
    for name in ("BADMINTON", "PICKLEBALL"):
        m = re.search(rf"val {name}: Sport = run \{{", src)
        assert m, f"{name} definition not found in {SPORT_KT.name}"
        body = _braced(src, m.end() - 1)
        body = re.sub(r"/\*.*?\*/", "", body, flags=re.S)
        body = re.sub(r"//[^\n]*", "", body)
        # Lambdas (scoringFor) are behaviour, not numbers; the Python tests cover them.
        while (i := body.find("{")) >= 0:
            body = body[:i] + "None" + body[i + len(_braced(body, i)) + 2:]
        body = re.sub(r"\bval\s+", "", body)
        body = re.sub(r"^\s*Sport\(", "_result = Sport(", body, flags=re.M)
        body = "\n".join(line.strip() for line in body.splitlines())
        body = re.sub(r"\btrue\b", "True", body)
        body = re.sub(r"\bfalse\b", "False", body)
        env = {
            "__builtins__": {},
            "Sport": lambda **kw: kw,
            "LineRect": lambda *a: tuple(float(v) for v in a),
            "Bounds": lambda *a: tuple(float(v) for v in a),
            "listOf": lambda *a: list(a),
            "LandingStyle": type("LandingStyle", (), {s.name: s.name for s in LandingStyle}),
        }
        exec(body, env)
        out[name] = env["_result"]
    return out


def _braced(text: str, open_at: int) -> str:
    """Text between the brace at open_at and its matching close."""
    depth = 0
    for i in range(open_at, len(text)):
        depth += {"{": 1, "}": -1}.get(text[i], 0)
        if depth == 0:
            return text[open_at + 1:i]
    raise ValueError("unbalanced braces")


@pytest.mark.skipif(not SPORT_KT.exists(), reason="Kotlin sources not checked out")
@pytest.mark.parametrize("py", [BADMINTON, PICKLEBALL], ids=str)
def test_python_and_kotlin_sports_agree(py):
    kt = _kotlin_sports()[py.name.upper()]
    near = lambda v: pytest.approx(v, abs=1e-12)  # noqa: E731
    assert kt["name"] == py.name
    assert kt["length"] == near(py.length)
    assert kt["width"] == near(py.width)
    assert kt["lineWidth"] == near(py.line_width)
    assert len(kt["lines"]) == len(py.lines)
    for k, p in zip(kt["lines"], py.lines):
        assert k == near(p)
    assert kt["singlesBounds"] == near(py.singles_bounds)
    assert kt["doublesBounds"] == near(py.doubles_bounds)
    assert kt["netHeightAtPostsM"] == near(py.net_height_at_posts_m)
    assert kt["netHeightAtCentreM"] == near(py.net_height_at_centre_m)
    assert kt["netPostX"] == near(list(py.net_post_x))
    assert kt["terminalVelocity"] == near(py.terminal_velocity)
    assert kt["landing"] == py.landing.name
    assert kt["supported"] == py.supported
    # A new field in Sport.kt must get a Python counterpart and a line above.
    assert set(kt) == {"name", "length", "width", "lineWidth", "lines", "singlesBounds", "doublesBounds",
                       "netHeightAtPostsM", "netHeightAtCentreM", "netPostX", "terminalVelocity",
                       "landing", "scoringFor", "supported"}


# --- pickleball renders -------------------------------------------------------

def test_pickleball_background_renders_and_refinement_converges_on_it():
    cam = synth.default_camera(sport=pb)
    bg = synth.render_background(cam, sport=pb)
    assert bg.shape == (1080, 1920, 3)
    green = bg[:, :, 1]  # lines bright, floor mid
    assert not np.array_equal(green, synth.render_background(cam)[:, :, 1])
    corners = cam.project(np.hstack([np.asarray(pb.outline), np.zeros((4, 1))]))
    tapped = corners + np.array([[6, -4], [-5, 3], [4, 5], [-3, -6]])
    refined = np.array(camera.refine_corners(green, tapped, sport=pb))
    # Looser than badminton's 0.75 px: the template is drawn on a 1 cm grid
    # without antialiasing, and pickleball's inch-based lines fall between grid
    # lines, so the template itself is off by up to half a centimetre.
    assert np.abs(refined - corners).max() < 1.5
