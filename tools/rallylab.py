"""Rally lab: how each rally ended, labelled on real clips, and the rally story scored against it.

    .venv/bin/python tools/rallylab.py rallies clips/VIDEO.mp4   # group the shots into rallies, picture each ending
    .venv/bin/python tools/rallylab.py rallies --motion clips/V.mp4  # the same from a motion scan (tracklab scan --motion)
    .venv/bin/python tools/rallylab.py label                     # court and ending labels on http://localhost:8766
    .venv/bin/python tools/rallylab.py score                     # the rally story against the labels

Run tracklab.py scan on a clip first. Everything goes under clips/.tracklab/, beside the videos.
"""

import argparse
import html
import json
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import cv2
import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parent))
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import tracklab  # noqa: E402
from courtcmd.sport import BADMINTON  # noqa: E402

LAB = tracklab.LAB
# How a rally ended, as a player would say it.
ENDINGS = {'i': 'in', 'o': 'out', 'n': 'net', 'm': 'missed', 'v': 'unseen', 'x': 'not an end'}
# Shots further apart than this are separate rallies: a rally has a hit at least every second or so.
RALLY_GAP_S = 1.0
# Distance of each near line from the near baseline, to the middle of the paint (NearLine.y in the app).
NEAR_LINES = {'baseline': 0.0, 'long service': 0.76 - 0.02, 'short service': BADMINTON.net_y - 1.98 - 0.02}


def group_rallies(flights, fps):
    """Shots in start order, grouped into rallies; within a rally the shot that ends last comes last."""
    rallies = []
    for c in flights:
        if rallies and c.frames[0] - max(x.frames[-1] for x in rallies[-1]) <= RALLY_GAP_S * fps:
            rallies[-1].append(c)
        else:
            rallies.append([c])
    return [sorted(g, key=lambda c: c.frames[-1]) for g in rallies]


def rallies(video: Path, moving=False):
    data = tracklab.load(video, moving)
    sc = tracklab.run_chains(data)
    fps = data['fps']
    groups = group_rallies(tracklab.flights(data, sc), fps)
    d = tracklab.clip_dir(video)
    cap = cv2.VideoCapture(str(video))
    cap.set(cv2.CAP_PROP_ORIENTATION_AUTO, 0)
    n_frames = len(data['cands'])
    cap.set(cv2.CAP_PROP_POS_FRAMES, n_frames // 2)
    ok, f = cap.read()
    if ok:
        cv2.imwrite(str(d / 'court.jpg'), f)
    info = []
    for k, g in enumerate(groups):
        end = g[-1].frames[-1]
        # The last half second of the rally and most of a second after, where the ending shows.
        picks = np.linspace(end - 0.5 * fps, end + 0.9 * fps, 8).astype(int).clip(0, n_frames - 1)
        tiles = []
        for p in picks:
            cap.set(cv2.CAP_PROP_POS_FRAMES, int(p))
            ok, f = cap.read()
            if not ok:
                f = np.zeros((data['height'], data['width'], 3), np.uint8)
            for c in g[:-1]:
                cv2.polylines(f, [np.c_[c.u, c.v].astype(np.int32)], False, (160, 160, 160), 2)
            last = g[-1]
            seen = [i for i, fr in enumerate(last.frames) if fr <= p]
            if len(seen) > 1:
                cv2.polylines(f, [np.c_[np.array(last.u)[seen], np.array(last.v)[seen]].astype(np.int32)], False, (0, 255, 0), 3)
            t = cv2.resize(f, (320, int(320 * f.shape[0] / f.shape[1])))
            cv2.putText(t, f'{(p - end) / fps:+.2f}s', (6, 22), cv2.FONT_HERSHEY_SIMPLEX, 0.6, (0, 255, 255), 2)
            tiles.append(t)
        sheet = cv2.vconcat([cv2.hconcat(tiles[:4]), cv2.hconcat(tiles[4:])])
        cv2.imwrite(str(d / f'rally_{k}.jpg'), sheet)
        info.append({'k': k, 'start': g[0].frames[0], 'end': end, 'shots': [[c.frames[0], c.frames[-1]] for c in g]})
    json.dump({'video': str(video), 'fps': fps, 'width': data['width'], 'height': data['height'], 'rallies': info},
              open(d / 'rallies.json', 'w'))
    print(f'{video.name}: {len(info)} rallies from {sum(len(r["shots"]) for r in info)} shots')


def outer_corners(points, line_y):
    """The court's outer corners from circles on the ends of the near line at line_y and on the far corners."""
    wd, ln = BADMINTON.width, BADMINTON.length
    h, _ = cv2.findHomography(np.float32([(0, line_y), (wd, line_y), (wd, ln), (0, ln)]), np.float32(points))
    out = cv2.perspectiveTransform(np.float32([[(0, 0), (wd, 0), (wd, ln), (0, ln)]]), h)[0]
    return out.tolist()


def court_of(d: Path):
    """Outer corners in stored pixels for a clip whose court was marked, else None."""
    f = d / 'court.json'
    if not f.exists():
        return None
    c = json.load(open(f))
    return outer_corners(c['points'], NEAR_LINES[c['line']]) if len(c.get('points', [])) == 4 else None


# Background matches a frame needs before its camera move is trusted.
MIN_MATCHES = 25


class CameraFollower:
    """Court corners moved with a hand-held camera: each frame matched to the frame the court was marked on.

    Shared videos are often filmed by hand, so corners marked on one frame are wrong
    a few seconds later. Walls, windows and floor lines are matched between the frames
    and a plane-to-plane map fitted with RANSAC; players move, so they fall out as
    outliers. The map is exact for the floor only when the camera turns in place, which
    a person holding a phone roughly does.
    """

    def __init__(self, video: Path, ref: np.ndarray, corners):
        self.cap = cv2.VideoCapture(str(video))
        self.cap.set(cv2.CAP_PROP_ORIENTATION_AUTO, 0)
        self.sift = cv2.SIFT_create(2000)
        self.ref_kp, self.ref_des = self.sift.detectAndCompute(cv2.cvtColor(ref, cv2.COLOR_BGR2GRAY), None)
        self.corners = np.float32([corners])
        self.matcher = cv2.BFMatcher()

    def at(self, frame: int):
        """Corners in that frame, or None when it cannot be matched to the marked one."""
        self.cap.set(cv2.CAP_PROP_POS_FRAMES, frame)
        ok, f = self.cap.read()
        if not ok:
            return None
        kp, des = self.sift.detectAndCompute(cv2.cvtColor(f, cv2.COLOR_BGR2GRAY), None)
        if des is None or len(kp) < MIN_MATCHES:
            return None
        pairs = [m for m, n in self.matcher.knnMatch(self.ref_des, des, k=2) if m.distance < 0.75 * n.distance]
        if len(pairs) < MIN_MATCHES:
            return None
        a = np.float32([self.ref_kp[m.queryIdx].pt for m in pairs])
        b = np.float32([kp[m.trainIdx].pt for m in pairs])
        h, inl = cv2.findHomography(a, b, cv2.RANSAC, 3.0)
        if h is None or inl.sum() < MIN_MATCHES:
            return None
        return cv2.perspectiveTransform(self.corners, h)[0].tolist()


def labels_of(d: Path) -> dict:
    f = d / 'rally_labels.json'
    return json.load(open(f)) if f.exists() else {}


def clips_with_rallies():
    return [d for d in sorted(LAB.iterdir()) if (d / 'rallies.json').exists()] if LAB.exists() else []


PAGE = """<!doctype html><meta charset=utf-8><title>Rally endings</title>
<style>body{font:14px system-ui;background:#0b1220;color:#e6edf3;margin:16px}h2{margin:28px 0 8px}
.r{margin:10px 0;padding:8px;background:#111a2e;border-radius:6px}.r img{display:block;max-width:100%}
.r.in{outline:3px solid #2ecc71}.r.out{outline:3px solid #e74c3c}.r.net{outline:3px solid #3498db}
.r.missed{outline:3px solid #9b59b6}.r.unseen{outline:3px solid #95a5a6}.r.not.an.end{outline:3px dashed #f1c40f}
button,select{margin:4px 2px;padding:6px 10px}canvas{background:#000;cursor:crosshair;max-width:100%}</style>
<p><b>Court:</b> click the two ends of the nearest line you can see (left, then right), then the far right and far left corners.
Points may go in the dark margin when a corner is out of the picture. Pick which line the first two are on, then Save.</p>
<p><b>Endings:</b> click a rally, then press I (landed in), O (landed out), N (net), M (missed: the player swung and missed or let it drop),
V (cannot tell), X (not the end of a rally). The green path is the last shot; grey ones came before.</p>
"""


def label_server(port=8766):
    class H(BaseHTTPRequestHandler):
        def log_message(self, *a):
            pass

        def do_GET(self):
            if self.path.startswith('/img/'):
                _, _, clip, name = self.path.split('/', 3)
                from urllib.parse import unquote
                data = (LAB / unquote(clip) / unquote(name)).read_bytes()
                self.send_response(200); self.send_header('Content-Type', 'image/jpeg')
                self.send_header('Content-Length', str(len(data))); self.end_headers()
                self.wfile.write(data); return
            body = [PAGE]
            for d in clips_with_rallies():
                r = json.load(open(d / 'rallies.json')); labels = labels_of(d)
                court = json.load(open(d / 'court.json')) if (d / 'court.json').exists() else {'points': [], 'line': 'baseline'}
                name = html.escape(d.name)
                body.append(f'<h2>{name} ({len(r["rallies"])} rallies)</h2>')
                body.append(f'<div class=court data-clip="{name}" data-w="{r["width"]}" data-h="{r["height"]}" '
                            f'data-points=\'{json.dumps(court["points"])}\'><canvas width=900 height=600></canvas><br>'
                            '<select>' + ''.join(f'<option{" selected" if k == court["line"] else ""}>{k}</option>' for k in NEAR_LINES)
                            + '</select><button class=clear>Clear</button><button class=save>Save court</button><span class=msg></span></div>')
                for x in r['rallies']:
                    key = f'{x["start"]}-{x["end"]}'; cls = labels.get(key, '')
                    body.append(f'<div class="r {cls}" data-clip="{name}" data-key="{key}" tabindex=0>'
                                f'Rally {x["k"] + 1} · {len(x["shots"])} shots · ends {x["end"] / r["fps"]:.1f}s '
                                + ''.join(f'<button data-c="{c}">{n}</button>' for c, n in ENDINGS.items())
                                + f'<img loading=lazy src="/img/{name}/rally_{x["k"]}.jpg"></div>')
            body.append("""<script>
const E={i:'in',o:'out',n:'net',m:'missed',v:'unseen',x:'not an end'};
function save(el,c){fetch('/label',{method:'POST',body:JSON.stringify({clip:el.dataset.clip,key:el.dataset.key,cls:c})});el.className='r '+c}
document.querySelectorAll('.r').forEach(el=>{el.querySelectorAll('button').forEach(b=>b.onclick=()=>save(el,E[b.dataset.c]));
el.onkeydown=e=>{const c=E[e.key.toLowerCase()];if(c){save(el,c);let n=el.nextElementSibling;if(n&&n.focus)n.focus()}}});
document.querySelectorAll('.court').forEach(box=>{
 const cv=box.querySelector('canvas'),g=cv.getContext('2d'),W=+box.dataset.w,H=+box.dataset.h;
 let pts=JSON.parse(box.dataset.points);const img=new Image();img.src='/img/'+box.dataset.clip+'/court.jpg';
 // The picture sits inside a margin of a quarter of its size, so corners out of view can still be placed.
 const s=Math.min(cv.width/(W*1.5),cv.height/(H*1.5)),ox=(cv.width-W*s)/2,oy=(cv.height-H*s)/2;
 function draw(){g.fillStyle='#000';g.fillRect(0,0,cv.width,cv.height);g.drawImage(img,ox,oy,W*s,H*s);
  pts.forEach((p,i)=>{const x=ox+p[0]*s,y=oy+p[1]*s;g.strokeStyle='#0ff';g.lineWidth=2;g.beginPath();g.arc(x,y,7,0,7);g.stroke();
  g.fillStyle='#0ff';g.font='14px system-ui';g.fillText(i+1,x+9,y-9)});
  if(pts.length==4){g.strokeStyle='#ff0';g.beginPath();pts.concat([pts[0]]).forEach((p,i)=>{const x=ox+p[0]*s,y=oy+p[1]*s;i?g.lineTo(x,y):g.moveTo(x,y)});g.stroke()}}
 img.onload=draw;
 cv.onclick=e=>{if(pts.length>=4)return;const r=cv.getBoundingClientRect(),k=cv.width/r.width;
  pts.push([((e.clientX-r.left)*k-ox)/s,((e.clientY-r.top)*k-oy)/s]);draw()};
 box.querySelector('.clear').onclick=()=>{pts=[];draw()};
 box.querySelector('.save').onclick=()=>{if(pts.length!=4){box.querySelector('.msg').textContent=' four points first';return}
  fetch('/court',{method:'POST',body:JSON.stringify({clip:box.dataset.clip,points:pts,line:box.querySelector('select').value})})
  .then(()=>box.querySelector('.msg').textContent=' saved')};
});
</script>""")
            out = ''.join(body).encode()
            self.send_response(200); self.send_header('Content-Type', 'text/html; charset=utf-8')
            self.send_header('Content-Length', str(len(out))); self.end_headers(); self.wfile.write(out)

        def do_POST(self):
            msg = json.loads(self.rfile.read(int(self.headers['Content-Length'])))
            d = LAB / msg['clip']
            if self.path == '/court':
                json.dump({'points': msg['points'], 'line': msg['line']}, open(d / 'court.json', 'w'), indent=1)
            else:
                labels = labels_of(d); labels[msg['key']] = msg['cls']
                json.dump(labels, open(d / 'rally_labels.json', 'w'), indent=1)
            self.send_response(204); self.end_headers()

    print(f'Rally labelling page on http://localhost:{port}')
    ThreadingHTTPServer(('127.0.0.1', port), H).serve_forever()


def score():
    from courtcmd import rally
    rows = []
    for d in clips_with_rallies():
        labels = labels_of(d)
        corners = court_of(d)
        if not labels:
            continue
        if corners is None:
            print(f'{d.name}: endings labelled but no court marked; skipped')
            continue
        r = json.load(open(d / 'rallies.json'))
        data = tracklab.load(Path(r['video']))
        sc = tracklab.run_chains(data)
        groups = group_rallies(sc.flights(), r['fps'])
        camera = CameraFollower(Path(r['video']), cv2.imread(str(d / 'court.jpg')), corners)
        for x, g in zip(r['rallies'], groups):
            truth = labels.get(f'{x["start"]}-{x["end"]}')
            if not truth or truth == 'not an end':
                continue
            here = camera.at(g[-1].frames[-1])
            if here is None:
                print(f'{d.name} {x["start"]}-{x["end"]}: frame not matched to the marked court; skipped')
                continue
            story = rally.story([rally.Shot2D(c.frames, c.u, c.v) for c in g], here, (r['width'], r['height']), r['fps'])
            rows.append((d.name, truth, story.ending))
    if not rows:
        print('Nothing to score: run rallies, then label endings and mark the court.'); return
    kinds = ['in', 'out', 'net', 'missed', 'unseen']
    print(f'{"labelled":10s}' + ''.join(f'{k:>9s}' for k in kinds + ['none']))
    for t in kinds:
        sub = [r for r in rows if r[1] == t]
        if sub:
            print(f'{t:10s}' + ''.join(f'{sum(r[2] == k for r in sub):>9d}' for k in kinds) + f'{sum(r[2] is None for r in sub):>9d}')
    called = [r for r in rows if r[1] in ('in', 'out')]
    right = sum(r[1] == r[2] for r in called)
    wrong = sum(r[2] in ('in', 'out') and r[2] != r[1] for r in called)
    print(f'landings labelled in or out: {right} called right, {wrong} called wrong, {len(called) - right - wrong} not called')


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('command', choices=['rallies', 'label', 'score'])
    ap.add_argument('videos', nargs='*', type=Path)
    ap.add_argument('--motion', action='store_true', help='use the moving-spot scan instead of the yellow one')
    a = ap.parse_args(argv)
    if a.command == 'rallies':
        for v in a.videos:
            rallies(v, a.motion)
    elif a.command == 'label':
        label_server()
    else:
        score()


if __name__ == '__main__':
    main()
