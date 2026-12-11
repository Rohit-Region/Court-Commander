"""Shuttle tracking lab: measure the phone's tracker on real clips and improve it.

    .venv/bin/python tools/tracklab.py scan clips/VIDEO.mp4      # find yellow spots in every frame (cached)
    .venv/bin/python tools/tracklab.py scan --motion clips/V.mp4 # small moving spots of any colour, for shared videos
    .venv/bin/python tools/tracklab.py tracks clips/VIDEO.mp4    # build tracks and pictures for labelling
    .venv/bin/python tools/tracklab.py label                     # labelling page on http://localhost:8765
    .venv/bin/python tools/tracklab.py score                     # the scorecard over every labelled clip
    .venv/bin/python tools/tracklab.py train                     # refit the flight score, blind-tested

Everything it writes goes under clips/.tracklab/, beside the videos, out of git.
"""

import argparse
import html
import json
import pickle
import sys
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

import cv2
import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from courtcmd import motion, yellow  # noqa: E402

LAB = Path(__file__).resolve().parents[1] / 'clips' / '.tracklab'
CLASSES = {'s': 'shuttle', 'r': 'racket', 'o': 'other'}


def clip_dir(video: Path) -> Path:
    d = LAB / video.stem
    d.mkdir(parents=True, exist_ok=True)
    return d


def capture_fps(video: Path, cap) -> float:
    """The rate the clip was filmed at: the frame log when there is one, the name, then the container."""
    log = video.with_suffix('').with_name(video.stem + '.frames.csv')
    if log.exists():
        ts = sorted(int(r.split(',')[0]) for r in log.read_text().splitlines()[1:] if r and r.split(',')[0].isdigit())
        if len(ts) > 3:
            return float(1e9 / np.median(np.diff(ts)))
    for rate in (240, 120, 60, 30):
        if f'-{rate}fps' in video.name:
            return float(rate)
    return float(cap.get(cv2.CAP_PROP_FPS) or 30.0)


def cands_file(video: Path, moving=False) -> Path:
    return clip_dir(video) / ('cands_motion.pkl' if moving else 'cands.pkl')


def scan(video: Path, moving=False):
    cap = cv2.VideoCapture(str(video))
    # Positions stay in the stored frame's layout, as on the phone.
    cap.set(cv2.CAP_PROP_ORIENTATION_AUTO, 0)
    fps = capture_fps(video, cap)
    cands, frames = [], []
    w = h = 0
    while True:
        ok, f = cap.read()
        if not ok:
            break
        h, w = f.shape[:2]
        # The moving-spot detector compares each frame with its neighbours, so it takes them all at once.
        if moving:
            frames.append(f)
        else:
            cands.append(yellow.detect(f))
        if max(len(cands), len(frames)) % 500 == 0:
            print(f'  {video.name}: {max(len(cands), len(frames))} frames', flush=True)
    if moving:
        cands = motion.detect_frames(frames)
    data = {'video': str(video), 'fps': fps, 'width': w, 'height': h, 'cands': cands, 'moving': moving}
    pickle.dump(data, open(cands_file(video, moving), 'wb'))
    counts = np.array([len(c) for c in cands])
    kind = 'moving' if moving else 'yellow'
    print(f'{video.name}: {len(cands)} frames at {fps:.0f} fps, {w}x{h}; frames with a {kind} spot {100 * (counts > 0).mean():.0f}%')


def load(video: Path, moving=False):
    return pickle.load(open(cands_file(video, moving), 'rb'))


def flights(data, sc: yellow.ShuttleChains):
    """Flights in the chains: by the colour-trained score, or for colourless spots by motion alone."""
    return motion.flights(sc) if data.get('moving') else sc.flights()


def run_chains(data) -> yellow.ShuttleChains:
    sc = yellow.ShuttleChains(data['fps'], max(data['width'], data['height']))
    for i, c in enumerate(data['cands']):
        sc.add(i, c)
    return sc


def tracks(video: Path):
    data = load(video)
    sc = run_chains(data)
    chains = sc.chains()
    d = clip_dir(video)
    cap = cv2.VideoCapture(str(video))
    cap.set(cv2.CAP_PROP_ORIENTATION_AUTO, 0)
    scale = max(data['width'], data['height']) / 1920
    info = []
    for k, c in enumerate(chains):
        mid = c.frames[len(c.frames) // 2]
        cap.set(cv2.CAP_PROP_POS_FRAMES, mid)
        ok, f = cap.read()
        if not ok:
            continue
        p = np.c_[c.u, c.v].astype(np.int32)
        cv2.polylines(f, [p], False, (0, 255, 0), max(2, int(4 * scale)))
        x0, y0 = p.min(axis=0); x1, y1 = p.max(axis=0)
        pad = int(150 * scale + 0.3 * max(x1 - x0, y1 - y0))
        crop = f[max(0, y0 - pad):y1 + pad, max(0, x0 - pad):x1 + pad]
        cv2.imwrite(str(d / f'track_{k}.jpg'), cv2.resize(crop, (480, 360)))
        f = sc.flying(c)
        judged = round(sc.score(f), 3) if f is not None and f.travelled() / sc.scale >= yellow.MIN_TRAVEL else 0.0
        info.append({'k': k, 'start': c.frames[0], 'end': c.frames[-1], 'score': judged,
                     'features': [round(float(x), 4) for x in sc.features(f if f is not None else c)]})
    json.dump({'video': str(video), 'fps': data['fps'], 'tracks': info}, open(d / 'tracks.json', 'w'))
    print(f'{video.name}: {len(info)} tracks, {sum(t["score"] >= yellow.MIN_SCORE for t in info)} judged flights')


def labels_of(d: Path) -> dict:
    f = d / 'labels.json'
    return json.load(open(f)) if f.exists() else {}


def label_for(labels: dict, start: int, end: int):
    """The label given to exactly this track. Several tracks can share a time span (slivers of a
    floor glare, a racket beside the shuttle), so time overlap alone cannot carry a label across;
    relabel after changing the tracker."""
    return labels.get(f'{start}-{end}')


def clips_with_tracks():
    return [d for d in sorted(LAB.iterdir()) if (d / 'tracks.json').exists()] if LAB.exists() else []


PAGE = """<!doctype html><meta charset=utf-8><title>Track labels</title>
<style>body{font:14px system-ui;background:#0b1220;color:#e6edf3;margin:16px}h2{margin:24px 0 8px}
.t{display:inline-block;margin:6px;padding:6px;background:#111a2e;border-radius:6px;vertical-align:top}
.t img{display:block;width:320px;height:240px}.t.shuttle{outline:3px solid #2ecc71}.t.racket{outline:3px solid #e74c3c}
.t.other{outline:3px solid #f1c40f}button{margin:4px 2px;padding:6px 10px}</style>
<p>Click a track, then press S (shuttle in flight), R (racket), O (other). Saved as you go.</p>
"""


def label_server(port=8765):
    class H(BaseHTTPRequestHandler):
        def log_message(self, *a):
            pass

        def do_GET(self):
            if self.path.startswith('/img/'):
                _, _, clip, name = self.path.split('/', 3)
                f = LAB / clip / name
                self.send_response(200); self.send_header('Content-Type', 'image/jpeg'); self.end_headers()
                self.wfile.write(f.read_bytes()); return
            body = [PAGE]
            for d in clips_with_tracks():
                t = json.load(open(d / 'tracks.json')); labels = labels_of(d)
                body.append(f'<h2>{html.escape(d.name)} ({len(t["tracks"])} tracks)</h2>')
                for tr in t['tracks']:
                    key = f'{tr["start"]}-{tr["end"]}'; cls = label_for(labels, tr['start'], tr['end']) or ''
                    body.append(f'<div class="t {cls}" data-clip="{html.escape(d.name)}" data-key="{key}" tabindex=0>'
                                f'<img src="/img/{html.escape(d.name)}/track_{tr["k"]}.jpg">#{tr["k"]} '
                                f'{tr["start"] / t["fps"]:.1f}s score {tr["score"]:.2f} '
                                + ''.join(f'<button data-c="{c}">{n}</button>' for c, n in CLASSES.items()) + '</div>')
            body.append("""<script>
function save(el,c){fetch('/label',{method:'POST',body:JSON.stringify({clip:el.dataset.clip,key:el.dataset.key,cls:c})});
el.className='t '+c}
document.querySelectorAll('.t').forEach(el=>{el.querySelectorAll('button').forEach(b=>b.onclick=()=>save(el,{s:'shuttle',r:'racket',o:'other'}[b.dataset.c]));
el.onkeydown=e=>{const c={s:'shuttle',r:'racket',o:'other'}[e.key.toLowerCase()];if(c){save(el,c);let n=el.nextElementSibling;if(n&&n.focus)n.focus()}}});
</script>""")
            out = ''.join(body).encode()
            self.send_response(200); self.send_header('Content-Type', 'text/html; charset=utf-8'); self.end_headers(); self.wfile.write(out)

        def do_POST(self):
            msg = json.loads(self.rfile.read(int(self.headers['Content-Length'])))
            d = LAB / msg['clip']; labels = labels_of(d); labels[msg['key']] = msg['cls']
            json.dump(labels, open(d / 'labels.json', 'w'), indent=1)
            self.send_response(204); self.end_headers()

    print(f'Labelling page on http://localhost:{port}')
    HTTPServer(('127.0.0.1', port), H).serve_forever()


def labelled_rows():
    """(clip, features, is_flight, judged flight) for every labelled track."""
    rows = []
    for d in clips_with_tracks():
        t = json.load(open(d / 'tracks.json')); labels = labels_of(d)
        for tr in t['tracks']:
            cls = label_for(labels, tr['start'], tr['end'])
            if cls:
                rows.append((d.name, np.array(tr['features']), cls == 'shuttle', tr['score'] >= yellow.MIN_SCORE))
    return rows


def score():
    rows = labelled_rows()
    if not rows:
        print('No labelled tracks yet: run tracks, then label.'); return
    print(f'{"clip":40s} {"flights found":>14s} {"other kept":>12s}')
    for clip in sorted({r[0] for r in rows}):
        sub = [r for r in rows if r[0] == clip]
        f = sum(r[2] for r in sub); fk = sum(r[2] and r[3] for r in sub)
        o = sum(not r[2] for r in sub); ok = sum((not r[2]) and r[3] for r in sub)
        print(f'{clip[:40]:40s} {fk:>6d} of {f:<5d} {ok:>5d} of {o:<5d}')
    f = sum(r[2] for r in rows); fk = sum(r[2] and r[3] for r in rows)
    o = sum(not r[2] for r in rows); ok = sum((not r[2]) and r[3] for r in rows)
    print(f'{"ALL":40s} {fk:>6d} of {f:<5d} {ok:>5d} of {o:<5d}   '
          f'flights found {100 * fk / max(f, 1):.0f}% (target 95%), false share of kept {100 * ok / max(fk + ok, 1):.0f}% (target under 5%)')


def fit(X, Y, l2=1.0, it=4000, lr=0.1):
    mu = X.mean(0); sd = X.std(0) + 1e-9; Z = (X - mu) / sd; w = np.zeros(Z.shape[1]); b = 0.0
    for _ in range(it):
        p = 1 / (1 + np.exp(-(Z @ w + b)))
        w -= lr * (Z.T @ (p - Y) / len(Y) + l2 * w / len(Y)); b -= lr * float(np.mean(p - Y))
    return w, b, mu, sd


def train():
    rows = labelled_rows()
    X = np.array([r[1] for r in rows]); Y = np.array([1.0 if r[2] else 0.0 for r in rows]); clips = [r[0] for r in rows]
    print(f'{len(rows)} labelled tracks ({int(Y.sum())} flights) from {len(set(clips))} clips')
    # Blind test: every clip judged by a model fitted on the others only.
    pred = np.zeros(len(Y))
    for c in set(clips):
        m = np.array([x != c for x in clips])
        if m.all() or not m.any() or Y[m].sum() == 0:
            continue
        w, b, mu, sd = fit(X[m], Y[m])
        pred[~m] = 1 / (1 + np.exp(-(((X[~m] - mu) / sd) @ w + b)))
    fk = int(((pred >= 0.5) & (Y == 1)).sum()); ok = int(((pred >= 0.5) & (Y == 0)).sum())
    print(f'judged clip by clip on unseen clips: flights {fk}/{int(Y.sum())}, other kept {ok}/{int((Y == 0).sum())}')
    w, b, mu, sd = fit(X, Y)
    json.dump({'w': w.tolist(), 'b': b, 'mu': mu.tolist(), 'sd': sd.tolist()}, open(LAB / 'model.json', 'w'))
    fmt = lambda a: ', '.join(f'{x:.4f}' for x in a)
    print('For YellowShuttle.kt and courtcmd/yellow.py:')
    print(f'  MODEL_WEIGHTS = [{fmt(w)}]\n  MODEL_MEAN = [{fmt(mu)}]\n  MODEL_SD = [{fmt(sd)}]\n  MODEL_BIAS = {b:.4f}')


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('command', choices=['scan', 'tracks', 'label', 'score', 'train'])
    ap.add_argument('videos', nargs='*', type=Path)
    ap.add_argument('--motion', action='store_true', help='scan for small moving spots of any colour')
    a = ap.parse_args(argv)
    if a.command == 'scan':
        for v in a.videos: scan(v, a.motion)
    elif a.command == 'tracks':
        for v in a.videos: tracks(v)
    elif a.command == 'label':
        label_server()
    elif a.command == 'score':
        score()
    else:
        train()


if __name__ == '__main__':
    main()
