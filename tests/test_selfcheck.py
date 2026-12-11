import json
import shutil

import numpy as np
import pytest

from courtcmd import camera, court, physics, selfcheck, synth


@pytest.fixture(scope="module")
def drops(tmp_path_factory):
    """A 240 fps drop with a known vt, and a 240 fps drop saved with a 30 fps header."""
    d = tmp_path_factory.mktemp("drops")
    cam = synth.default_camera()
    corners = cam.project(np.hstack([np.asarray(court.outline_points()), np.zeros((4, 1))]))
    cal = d / "cal.json"
    cal.write_text(json.dumps({"size": list(cam.size), "corners": corners.tolist(),
                               "net_post_tops": cam.project(camera.NET_POST_TOPS).tolist()}))
    good, wrong = str(d / "good.mp4"), str(d / "wrong.mp4")
    synth.render_drop(cam, good, xy=(2.5, 1.5), height_m=2.0, vt=6.5, fps=240, seed=1)
    synth.render_drop(cam, wrong, xy=(3.5, 0.8), height_m=2.1, vt=6.8, fps=240, label_fps=30, seed=2)
    return d, str(cal), good, wrong


def test_fall_distance_matches_simulation():
    t = np.array([0.05, 0.3, 0.9])
    p, _ = physics.simulate([0, 0, 5], [0, 0, 0], t, vt=6.5)
    assert np.allclose(physics.fall_distance(t, 6.5), 5 - p[:, 2], atol=1e-6)


def test_drop_confirms_frame_rate_and_measures_vt(drops):
    _, cal, good, _ = drops
    rep = selfcheck.drop_check(good, cal)
    assert rep.ok, rep.message
    assert rep.fps_used == 240 and rep.fps_suggested is None
    assert rep.g_measured == pytest.approx(physics.G, rel=0.05)
    assert rep.vt == pytest.approx(6.5, abs=0.3)
    assert rep.vt_sigma < 0.1
    assert rep.rms_m < 0.01
    assert rep.message.startswith("Frame rate confirmed: 240 fps")


def test_wrong_container_fps_is_flagged(drops):
    _, cal, _, wrong = drops
    rep = selfcheck.drop_check(wrong, cal)
    assert not rep.ok
    assert rep.fps_used == 30
    # Timestamps 8x too slow make the fall look 64x too gentle.
    assert rep.g_measured == pytest.approx(physics.G / 64, rel=0.05)
    assert rep.fps_suggested == 240
    assert rep.vt == pytest.approx(6.8, abs=0.3)
    assert "240 fps" in rep.message


def test_frame_log_fixes_the_wrong_header(drops):
    d, cal, _, wrong = drops
    video = str(d / "logged.mp4")
    shutil.copy(wrong, video)
    rows = ["sensor_timestamp_ns,exposure_ns,iso,frame_duration_ns,rolling_shutter_skew_ns"]
    rows += [f"{1_000_000_000 + i * 4_166_667},{998_000},1600,4166667,3200000" for i in range(50)]
    (d / "logged.frames.csv").write_text("\n".join(rows) + "\n")
    rep = selfcheck.drop_check(video, cal)
    assert rep.ok, rep.message
    assert rep.fps_used == pytest.approx(240, rel=1e-3)
    assert rep.vt == pytest.approx(6.8, abs=0.3)
