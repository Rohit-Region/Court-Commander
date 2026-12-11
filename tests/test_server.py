import json
import threading
import urllib.error
import urllib.request
from pathlib import Path

import pytest

from courtcmd import server

SAMPLES = Path(__file__).resolve().parent.parent / "samples"


@pytest.fixture
def base(tmp_path):
    srv = server.serve(port=0, root=str(tmp_path))
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    yield f"http://127.0.0.1:{srv.server_address[1]}"
    srv.shutdown()


def _req(url, data=None, method="GET", ctype=None):
    req = urllib.request.Request(url, data=data, method=method)
    if ctype:
        req.add_header("Content-Type", ctype)
    try:
        with urllib.request.urlopen(req, timeout=120) as r:
            return r.status, json.loads(r.read())
    except urllib.error.HTTPError as e:
        return e.code, json.loads(e.read())


def _form(fields: dict[str, bytes]) -> tuple[bytes, str]:
    boundary = "courtcmd-test-boundary"
    body = b""
    for name, data in fields.items():
        body += (f"--{boundary}\r\nContent-Disposition: form-data; name=\"{name}\"; filename=\"{name}\"\r\n"
                 "Content-Type: application/octet-stream\r\n\r\n").encode() + data + b"\r\n"
    return body + f"--{boundary}--\r\n".encode(), f"multipart/form-data; boundary={boundary}"


def test_rally_before_calibration_is_refused(base):
    body, ctype = _form({"video": (SAMPLES / "smash_just_wide.mp4").read_bytes()})
    status, out = _req(base + "/rally", body, "POST", ctype)
    assert status == 422 and "calibration" in out["error"]


def test_phone_round_trip_calls_the_wide_smash_out(base):
    assert _req(base + "/health")[1] == {"ok": True, "calibrated": False}
    status, _ = _req(base + "/calibration", (SAMPLES / "calibration.json").read_bytes(), "PUT", "application/json")
    assert status == 200

    body, ctype = _form({"video": (SAMPLES / "smash_just_wide.mp4").read_bytes()})
    status, call = _req(base + "/rally?mode=doubles", body, "POST", ctype)
    assert status == 200, call
    assert call["call"] == "OUT"
    assert call["rally"] == 1
    assert _req(base + "/calls")[1] == [call]


def test_bad_calibration_is_explained(base):
    status, out = _req(base + "/calibration", json.dumps({"corners": [[0, 0]]}).encode(), "PUT", "application/json")
    assert status == 422 and "four" in out["error"]


def test_review_page_shows_each_call_with_its_picture(tmp_path):
    from courtcmd import review
    import shutil
    shutil.copy(SAMPLES / "smash_just_wide.mp4", tmp_path / "rally.mp4")
    cfg = json.loads((SAMPLES / "calibration.json").read_text()) | {"mode": "doubles"}
    (tmp_path / "rally.court.json").write_text(json.dumps(cfg))
    rows = review.review(tmp_path)
    assert [r["call"] for r in rows] == ["OUT"]
    html = review.page(rows, "test")
    assert "data:image/jpeg;base64," in html and "1 rallies: 1 OUT" in html


def test_review_scores_calls_against_chalk_marks():
    from courtcmd import review
    rows = [
        {"clip": "a", "call": "IN", "margin_cm": 2.0, "truth_cm": 1.0},
        {"clip": "b", "call": "OUT", "margin_cm": -4.0, "truth_cm": -5.5},
        {"clip": "c", "call": "IN", "margin_cm": 0.5, "truth_cm": -1.0},          # wrong
        {"clip": "d", "call": "TOO CLOSE TO CALL", "margin_cm": 0.2, "truth_cm": 0.1},
        {"clip": "e", "call": "OUT", "margin_cm": -9.0},                            # no mark
    ]
    m1 = review.m1_summary(rows)
    assert m1["measured"] == 4 and m1["wrong_calls"] == 1 and m1["no_call_or_too_close"] == 1
    assert m1["within_3cm"] == 1.0


def test_drop_check_over_http(base, tmp_path):
    import numpy as np
    from courtcmd import camera, court, synth
    cam = synth.default_camera()
    corners = cam.project(np.hstack([np.asarray(court.outline_points()), np.zeros((4, 1))]))
    cfg = {"size": list(cam.size), "corners": corners.tolist(), "net_post_tops": cam.project(camera.NET_POST_TOPS).tolist()}
    _req(base + "/calibration", json.dumps(cfg).encode(), "PUT", "application/json")
    clip = tmp_path / "drop.mp4"
    synth.render_drop(cam, str(clip), xy=(2.5, 1.5), height_m=2.0, vt=6.5, fps=240, seed=1)
    body, ctype = _form({"video": clip.read_bytes()})
    status, rep = _req(base + "/dropcheck", body, "POST", ctype)
    assert status == 200, rep
    assert rep["ok"] and abs(rep["vt"] - 6.5) < 0.3
