"""Review page for recorded rallies: every call with a picture of what it was based on.

Usage:
    python -m courtcmd.review FOLDER [--court COURT.json] [--out FOLDER/review.html]

Runs every .mp4 in FOLDER through the pipeline. Each clip's court comes from
NAME.court.json beside it (the app writes one per rally) or from --court.
The page shows the court outline, the tracked shuttle and the landing on a
frame of the clip, so each call can be checked by eye against the video.
"""

import argparse
import base64
import html
import json
from pathlib import Path

import cv2
import numpy as np

from . import court, physics, pipeline

_COLOURS = {"IN": "#3fd17f", "OUT": "#ff5d62", "TOO CLOSE TO CALL": "#ffb547"}


def picture(rep: pipeline.Report, width: int = 960) -> bytes:
    """JPEG of a frame with the court outline, the track (blue to white over time) and the landing."""
    img = cv2.cvtColor(rep.background, cv2.COLOR_GRAY2BGR)
    floor = np.array([[*p, 0.0] for p in court.outline_points()])
    outline = rep.cam.project(floor).astype(np.int32)
    cv2.polylines(img, [outline], True, (80, 200, 255), 2, cv2.LINE_AA)
    if rep.track is not None and len(rep.track.uv):
        n = len(rep.track.uv)
        for i, (u, v) in enumerate(rep.track.uv):
            t = i / max(1, n - 1)
            cv2.circle(img, (int(u), int(v)), 3, (255, int(120 + 135 * t), int(60 + 195 * t)), -1, cv2.LINE_AA)
    land = rep.cam.project(np.array([[*rep.landing_xy, 0.0]]))[0].astype(int)
    colour = tuple(int(_COLOURS.get(rep.call.verdict.value, "#cccccc")[i:i + 2], 16) for i in (5, 3, 1))
    cv2.drawMarker(img, tuple(land), colour, cv2.MARKER_TILTED_CROSS, 28, 3, cv2.LINE_AA)
    scale = width / img.shape[1]
    img = cv2.resize(img, (width, int(img.shape[0] * scale)), interpolation=cv2.INTER_AREA)
    return cv2.imencode(".jpg", img, [cv2.IMWRITE_JPEG_QUALITY, 82])[1].tobytes()


def review(folder: Path, default_court: Path | None = None) -> list[dict]:
    rows = []
    for clip in sorted(folder.glob("*.mp4")):
        court_file = clip.with_name(clip.stem + ".court.json")
        if not court_file.exists():
            court_file = default_court
        if court_file is None:
            continue
        row = {"clip": clip.name}
        truth = clip.with_name(clip.stem + ".truth.json")
        if truth.exists():
            row["truth_cm"] = float(json.loads(truth.read_text())["margin_cm"])
        try:
            cfg = json.loads(Path(court_file).read_text())
            mode = court.Mode(cfg.get("mode", "doubles"))
            rep = pipeline.analyse(str(clip), str(court_file), mode, vt=float(cfg.get("vt", physics.DEFAULT_VT)))
            row.update(rep.as_dict(), picture=base64.b64encode(picture(rep)).decode())
        except Exception as e:  # one bad clip must not hide the rest of the session
            row["error"] = f"{type(e).__name__}: {e}"
        rows.append(row)
    return rows


def wrong(row: dict) -> bool:
    """IN called OUT or OUT called IN, judged against the chalk mark."""
    if "truth_cm" not in row or row.get("call") not in ("IN", "OUT"):
        return False
    return (row["call"] == "IN") != (row["truth_cm"] >= 0)


def m1_summary(rows: list[dict]) -> dict:
    """The M1 gate numbers over rallies that have a chalk mark."""
    measured = [r for r in rows if "truth_cm" in r and "margin_cm" in r]
    errors = [abs(r["margin_cm"] - r["truth_cm"]) for r in measured]
    unsure = [r for r in measured if r["call"] not in ("IN", "OUT")]
    return {
        "measured": len(measured),
        "wrong_calls": sum(wrong(r) for r in measured),
        "within_3cm": sum(e <= 3 for e in errors) / len(errors) if errors else None,
        "median_error_cm": float(np.median(errors)) if errors else None,
        "no_call_or_too_close": len(unsure),
    }


def page(rows: list[dict], title: str) -> str:
    calls = [r.get("call", "ERROR") for r in rows]
    counts = ", ".join(f"{calls.count(c)} {c}" for c in dict.fromkeys(calls))
    m1 = m1_summary(rows)
    if m1["measured"]:
        gate = m1["wrong_calls"] == 0 and m1["within_3cm"] >= 0.8 and m1["measured"] >= 30
        m1_line = (f"<p class=m1>Against {m1['measured']} chalk marks: <b>{m1['wrong_calls']} wrong calls</b>, "
                   f"{m1['within_3cm']:.0%} within 3 cm, median error {m1['median_error_cm']:.1f} cm, "
                   f"{m1['no_call_or_too_close']} TOO CLOSE or NO CALL. M1 gate (30+ marks, 0 wrong, 80% within 3 cm): "
                   f"<b>{'passed' if gate else 'not yet'}</b>.</p>")
    else:
        m1_line = "<p class=m1>No chalk marks typed in yet, so calls cannot be scored.</p>"
    cards = []
    for r in rows:
        name = html.escape(r["clip"])
        if "error" in r:
            cards.append(f"<section><h2>{name}</h2><p class=err>{html.escape(r['error'])}</p></section>")
            continue
        colour = _COLOURS.get(r["call"], "#cccccc")
        speed = f"{r['first_speed_kmh']:.0f} km/h" if r["first_speed_kmh"] else "no speed"
        truth = ""
        if "truth_cm" in r:
            err = abs(r["margin_cm"] - r["truth_cm"])
            truth = (f"<p class={'bad' if wrong(r) else 'truth'}>Chalk mark {r['truth_cm']:+.1f} cm · "
                     f"error {err:.1f} cm{' · WRONG CALL' if wrong(r) else ''}</p>")
        cards.append(
            f"<section><h2>{name}</h2>"
            f"<p class=call style='color:{colour}'>{html.escape(r['call'])}</p>"
            f"<p>{r['margin_cm']:+.1f} cm from the line (+ is in), ± {r['sigma_cm']:.1f} cm · {speed} · "
            f"{r['frames_tracked']} frames tracked · fit error {r['reprojection_rms_px']:.2f} px</p>{truth}"
            f"<img alt='Court outline, track and landing for {name}' src='data:image/jpeg;base64,{r['picture']}'>"
            "<p class=check>Check: does the cross sit where the shuttle landed in the video?</p></section>"
        )
    return f"""<!doctype html><meta charset=utf-8><meta name=viewport content="width=device-width,initial-scale=1">
<title>{html.escape(title)}</title>
<style>
body{{background:#0b1412;color:#eef3f0;font:15px/1.45 system-ui,sans-serif;margin:0;padding:20px max(16px,4vw)}}
h1{{font-size:22px;margin:0 0 4px}} .sum{{color:#8fa59d;margin:0 0 20px}}
section{{border-top:1px solid #2a403a;padding:16px 0;max-width:980px}} h2{{font:500 13px ui-monospace,monospace;color:#8fa59d;margin:0}}
.call{{font:800 34px system-ui;margin:4px 0}} img{{max-width:100%;border-radius:8px;display:block;margin-top:8px}}
.check{{color:#8fa59d;font-size:13px}} .err,.bad{{color:#ff5d62;font-weight:600}} .truth{{color:#eef3f0}}
.m1{{background:#12201c;border-radius:10px;padding:10px 14px;max-width:980px}}
</style>
<h1>{html.escape(title)}</h1><p class=sum>{len(rows)} rallies: {counts}. Blue dots are the tracked shuttle, early to late; the cross is the landing; the outline is the court as calibrated.</p>
{m1_line}{''.join(cards)}"""


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("folder", type=Path)
    ap.add_argument("--court", type=Path, help="court for clips that have no NAME.court.json")
    ap.add_argument("--out", type=Path)
    args = ap.parse_args(argv)
    rows = review(args.folder, args.court)
    out = args.out or args.folder / "review.html"
    out.write_text(page(rows, f"Rally review: {args.folder.name}"))
    print(f"{len(rows)} rallies reviewed; open {out}")


if __name__ == "__main__":
    main()
