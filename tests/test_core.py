import dataclasses
import json
from pathlib import Path

import cv2
import numpy as np
import pytest

from courtcmd import camera, coach, court, detect, fit, lighting, physics, pipeline, synth


# --- court rules -----------------------------------------------------------

def test_shuttle_on_the_line_is_in():
    # Base touching the outer edge of the doubles sideline is IN.
    assert court.classify(0.0, 3.0, court.Mode.DOUBLES, np.zeros((2, 2))).verdict is court.Verdict.IN


def test_singles_uses_inner_sideline():
    x = 0.30  # inside doubles width, outside singles
    assert court.classify(x, 3.0, court.Mode.DOUBLES, np.zeros((2, 2))).verdict is court.Verdict.IN
    assert court.classify(x, 3.0, court.Mode.SINGLES, np.zeros((2, 2))).verdict is court.Verdict.OUT


def test_refuses_call_within_two_sigma():
    cov = np.diag([0.01**2, 0.01**2])
    assert court.classify(-0.015, 3.0, court.Mode.DOUBLES, cov).verdict is court.Verdict.TOO_CLOSE
    assert court.classify(-0.03, 3.0, court.Mode.DOUBLES, cov).verdict is court.Verdict.OUT


def test_only_uncertainty_across_the_line_matters():
    # Huge error along the sideline (y), tiny across it (x): still a confident call.
    cov = np.diag([0.002**2, 0.5**2])
    assert court.classify(-0.02, 3.0, court.Mode.DOUBLES, cov).verdict is court.Verdict.OUT


# --- physics ---------------------------------------------------------------

def test_falls_at_terminal_velocity():
    _, v = physics.simulate([0, 0, 50], [0, 0, 0], [5.0])
    assert np.linalg.norm(v[0]) == pytest.approx(physics.DEFAULT_VT, rel=1e-3)


def test_speed_decays_exponentially_with_distance():
    # Horizontal flight over a short distance: gravity is negligible next to drag.
    v0 = 150.0
    t = np.linspace(0, 0.02, 50)
    p, v = physics.simulate([0, 0, 10], [v0, 0, 0], t)
    x = p[-1, 0]
    assert np.linalg.norm(v[-1]) == pytest.approx(v0 * np.exp(-physics.drag_k() * x), rel=0.01)
    assert physics.speed_at_racket(np.linalg.norm(v[-1]), x) == pytest.approx(v0, rel=0.01)


def test_floor_contact_matches_simulation():
    t, p, _ = physics.floor_contact([3, 10, 2.5], [0, -30, -5])
    assert p[2] == pytest.approx(0, abs=1e-9)
    p_sim, _ = physics.simulate([3, 10, 2.5], [0, -30, -5], [t])
    assert np.allclose(p_sim[0], p, atol=1e-4)


# --- calibration -----------------------------------------------------------

@pytest.fixture(scope="module")
def synthetic_view():
    cam = synth.default_camera()
    floor3 = np.hstack([np.asarray(court.outline_points()), np.zeros((4, 1))])
    return cam, cam.project(floor3), cam.project(camera.NET_POST_TOPS)


def test_focal_from_net_posts_is_robust_to_tap_noise(synthetic_view):
    cam, corners, posts = synthetic_view
    rng = np.random.default_rng(3)
    true_f = cam.K[0, 0]
    for _ in range(5):
        noisy = camera.from_corners(corners + rng.normal(0, 0.25, corners.shape), cam.size,
                                    post_tops_px=posts + rng.normal(0, 2.0, posts.shape))
        assert noisy.K[0, 0] == pytest.approx(true_f, rel=0.05)


def test_corner_refinement_snaps_to_painted_lines(synthetic_view):
    cam, corners, _ = synthetic_view
    bg = synth.render_background(cam)[:, :, 1]  # green channel: lines bright, floor mid
    tapped = corners + np.array([[6, -4], [-5, 3], [4, 5], [-3, -6]])
    refined = np.array(camera.refine_corners(bg, tapped))
    assert np.abs(refined - corners).max() < 0.75


# --- end to end ------------------------------------------------------------

def test_pipeline_calls_a_rendered_drop(tmp_path, synthetic_view):
    cam, corners, posts = synthetic_view
    shot = synth.Shot("drop", (2.0, 10.5, 2.5), 90, (3.8, 5.0))
    video = str(tmp_path / "drop.mp4")
    truth = synth.render_shot(shot, cam, video, exposure_s=1 / 1000)
    calib = tmp_path / "cal.json"
    calib.write_text(json.dumps({"size": list(cam.size), "corners": corners.tolist(),
                                 "net_post_tops": posts.tolist()}))
    rep = pipeline.analyse(video, str(calib), exposure_s=1 / 1000)
    assert rep.call.verdict is court.Verdict.IN
    assert np.hypot(*(np.array(rep.landing_xy) - truth.landing[:2])) < 0.03
    assert rep.first_speed_kmh == pytest.approx(90, rel=0.05)


# --- placement coach -------------------------------------------------------

def test_coach_moves_a_too_close_tripod_back():
    cam = camera.look_at([3.05, -3.0, 1.8], [3.05, 6.0, 0], (1920, 1080), 70)
    advice = coach.advise(cam, coach.Limits(max_height_m=1.8))
    assert "near-left corner" in advice.now.missing
    assert any("back" in s for s in advice.steps)
    assert advice.predicted.framed
    assert advice.predicted.position[1] < -4.0


def test_coach_recentres_a_tripod_off_to_one_side():
    cam = camera.look_at([6.0, -4.0, 2.0], [3.05, 6.0, 0], (1920, 1080), 70)
    advice = coach.advise(cam, coach.Limits(max_height_m=2.0))
    assert any("left" in s for s in advice.steps)
    lines = advice.predicted.cm_per_px
    assert lines["left sideline"] == pytest.approx(lines["right sideline"], rel=0.2)


# --- lighting --------------------------------------------------------------

def test_row_gain_recovers_flicker_bands():
    cam = synth.default_camera()
    bg = synth.render_background(cam)[:, :, 1]
    rows = np.arange(bg.shape[0])
    true_gain = 1 + 0.6 * np.cos(2 * np.pi * rows / (bg.shape[0] * 3.3))  # one band, as a rolling shutter sees it
    frame = np.clip(bg * true_gain[:, None], 0, 255).astype(np.uint8)
    g = lighting.row_gain(frame, bg)
    middle = slice(50, -50)  # the smoothing is one-sided at the frame edges
    assert np.abs(g[middle] - true_gain[middle]).max() < 0.03


def test_pipeline_calls_a_drop_under_flickering_dim_lights(tmp_path, synthetic_view):
    cam, corners, posts = synthetic_view
    shot = synth.Shot("drop", (2.0, 10.5, 2.5), 90, (3.8, 5.0))
    video = str(tmp_path / "drop.mp4")
    truth = synth.render_shot(shot, cam, video, exposure_s=1 / 1000, light=0.1, flicker=0.6)
    calib = tmp_path / "cal.json"
    calib.write_text(json.dumps({"size": list(cam.size), "corners": corners.tolist(),
                                 "net_post_tops": posts.tolist()}))
    rep = pipeline.analyse(video, str(calib), exposure_s=1 / 1000)
    assert rep.call.verdict is court.Verdict.IN
    assert np.hypot(*(np.array(rep.landing_xy) - truth.landing[:2])) < 0.03
    frames, _ = detect.read_frames(video)
    report = lighting.measure(frames, lighting.background(frames))
    assert 0.4 < report.flicker_depth < 0.8
    assert any("flicker" in a for a in report.advice)


def test_frame_log_gives_true_rate_and_shutter(tmp_path):
    video = tmp_path / "shot.mp4"
    rows = ["sensor_timestamp_ns,exposure_ns,iso,frame_duration_ns,rolling_shutter_skew_ns"]
    rows += [f"{1_000_000_000 + i * 4_166_667},{998_000},1600,4166667,3200000" for i in range(50)]
    (tmp_path / "shot.frames.csv").write_text("\n".join(rows) + "\n")
    fps, exposure = pipeline.frame_log(str(video))
    assert fps == pytest.approx(240, rel=1e-3)
    assert exposure == pytest.approx(0.000998)


# --- speed labels ----------------------------------------------------------

SAMPLES = Path(__file__).resolve().parent.parent / "samples"


def _cut(video: Path, out: Path, start: int) -> None:
    """Re-encode the clip from frame `start`, as if recording began mid-flight."""
    frames, fps = detect.read_frames(str(video))
    h, w = frames[0].shape
    writer = cv2.VideoWriter(str(out), cv2.VideoWriter_fourcc(*"mp4v"), fps, (w, h))
    for f in frames[start:]:
        writer.write(cv2.cvtColor(f, cv2.COLOR_GRAY2BGR))
    writer.release()


def test_smash_filmed_from_the_hit_has_an_exact_speed():
    rep = pipeline.analyse(str(SAMPLES / "smash_on_sideline.mp4"), str(SAMPLES / "calibration.json"), exposure_s=1 / 1000)
    assert rep.speed_label == "exact"
    assert rep.as_dict()["speed_label"] == "exact"
    assert rep.first_speed_kmh == pytest.approx(300, rel=0.03)


def test_clip_starting_mid_flight_gives_a_lower_bound(tmp_path):
    # The hit is on frame 12; start 10 frames later, about 3 m down the flight.
    clip = tmp_path / "smash_cut.mp4"
    _cut(SAMPLES / "smash_on_sideline.mp4", clip, 22)
    rep = pipeline.analyse(str(clip), str(SAMPLES / "calibration.json"), capture_fps=240, exposure_s=1 / 1000)
    assert rep.speed_label == "at_least"
    assert rep.first_speed_kmh < 300  # the bound holds: the truth is above it


def test_speed_label_rule_on_a_fitted_drop():
    rep = pipeline.analyse(str(SAMPLES / "drop_mid_court.mp4"), str(SAMPLES / "calibration.json"), exposure_s=1 / 1000)
    flight_tr, _ = detect.split_at_landing(rep.track)
    flight = fit.fit_flight(flight_tr, rep.cam, exposure_s=1 / 1000)
    size = rep.cam.size
    assert pipeline.speed_label(flight, flight_tr, size) == "exact"
    # Same pixels filmed at 24 fps: up to a tenth of a second unseen after contact.
    slow = detect.Track(flight_tr.frames, flight_tr.uv, 24.0)
    assert pipeline.speed_label(flight, slow, size) == "approx"
    # Track starting on the clip's first frame: the hit may have come before it.
    early = detect.Track(flight_tr.frames - flight_tr.frames[0], flight_tr.uv, flight_tr.fps)
    assert pipeline.speed_label(flight, early, size) == "at_least"
    # First seen right at the image edge: it may have flown in from outside.
    uv = flight_tr.uv.copy()
    uv[:, 1] -= uv[0, 1] - 2.0
    assert pipeline.speed_label(flight, detect.Track(flight_tr.frames, uv, flight_tr.fps), size) == "at_least"
    # A fit that strays from the pixels cannot be exact.
    ragged = dataclasses.replace(flight, rms_px=2.5)
    assert pipeline.speed_label(ragged, flight_tr, size) == "approx"


def _hd_lens(size, position):
    f = 1920 / 2 / np.tan(np.radians(70) / 2)
    hfov = 2 * np.degrees(np.arctan(size[0] / 2 / f))
    return camera.look_at(np.array(position), [3.05, 6.0, 0.0], size, hfov)


def test_orientation_turns_a_portrait_phone_that_cannot_fit_the_court():
    advice = coach.orientation(_hd_lens((1080, 1920), (3.05, -5.0, 1.6)))
    assert (advice.now, advice.suggest) == ("portrait", "landscape")
    assert advice.text == "Turn the phone to landscape: from this spot only landscape fits the whole court."


def test_orientation_keeps_landscape_where_portrait_does_not_fit():
    advice = coach.orientation(_hd_lens((1920, 1080), (3.05, -5.0, 1.6)))
    assert (advice.now, advice.suggest) == ("landscape", None)
    assert advice.text == "Keep it landscape: portrait would not fit the court from here."


def test_orientation_far_back_and_high_either_way_works():
    advice = coach.orientation(_hd_lens((1920, 1080), (3.05, -11.0, 4.0)))
    assert (advice.now, advice.suggest) == ("landscape", None)
    assert advice.text == "Landscape is right here; portrait calls the lines just as well."


def test_flight_path_ends_on_the_floor_contact():
    p0, v0 = (1.2, 10.5, 2.6), (-0.9, -38.0, -7.0)
    path = physics.flight_path(p0, v0)
    t, p_land, _ = physics.floor_contact(p0, v0)
    assert path.shape == (40, 3)
    assert np.allclose(path[0], p0)
    assert np.allclose(path[-1, :2], p_land[:2], atol=1e-12) and path[-1, 2] == 0.0
    assert (path[:-1, 2] > 0).all()

