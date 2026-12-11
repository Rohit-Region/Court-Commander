"""Court-side server for the working prototype: the phone sends each rally, the laptop sends back the call.

Run it on a laptop joined to the phone's hotspot:
    python -m courtcmd.server [--port 8765] [--dir sessions]

    GET  /health        {"ok": true, "calibrated": bool}
    PUT  /calibration   calibration JSON (see camera.load); replaces the session's court
    POST /dropcheck     multipart form like /rally, a clip of one shuttle dropped from about 2 m
                        -> frame-rate and shuttle-speed check (selfcheck.drop_check) as JSON
    POST /rally?mode=doubles
                        multipart form: "video" (mp4), optional "frames" (the app's .frames.csv)
                        -> the call as JSON, or {"error": ...} with status 422
    GET  /calls         every call made this session, oldest first

The phone version (milestone M3) replaces this; until then the tested Python
pipeline runs unchanged, so the prototype's calls are the reference ones.
"""

import argparse
import json
import threading
import time
from dataclasses import asdict
from email.parser import BytesParser
from email.policy import HTTP
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlparse

from . import court, physics, pipeline, selfcheck

MAX_BODY = 400 * 1024 * 1024  # a 5 s rally at 240 fps 1080p is about 60 MB; a whole minute fits


class Session:
    """One court session: its calibration, its clips and the calls made on them."""

    def __init__(self, root: Path):
        self.dir = root / time.strftime("session-%Y%m%d-%H%M%S")
        self.dir.mkdir(parents=True, exist_ok=True)
        self.calibration: Path | None = None
        self.calls: list[dict] = []
        # One analysis at a time: each one already uses every core through numpy and OpenCV.
        self.lock = threading.Lock()

    def set_calibration(self, cfg: dict) -> None:
        corners = cfg.get("corners")
        size = cfg.get("size")
        if not (isinstance(corners, list) and len(corners) == 4 and all(len(c) == 2 for c in corners)):
            raise ValueError("calibration needs \"corners\": four [u, v] points")
        if not (isinstance(size, list) and len(size) == 2):
            raise ValueError("calibration needs \"size\": [width, height] of the video")
        path = self.dir / "calibration.json"
        path.write_text(json.dumps(cfg, indent=2))
        self.calibration = path

    def drop(self, video: bytes, frames_csv: bytes | None) -> dict:
        if self.calibration is None:
            raise ValueError("no calibration yet: send PUT /calibration first")
        with self.lock:
            clip = self.dir / f"drop-{int(time.time())}.mp4"
            clip.write_bytes(video)
            if frames_csv:
                clip.with_suffix(".frames.csv").write_bytes(frames_csv)
            return asdict(selfcheck.drop_check(str(clip), str(self.calibration)))

    def call(self, video: bytes, frames_csv: bytes | None, mode: court.Mode) -> dict:
        if self.calibration is None:
            raise ValueError("no calibration yet: send PUT /calibration first")
        with self.lock:
            n = len(self.calls) + 1
            clip = self.dir / f"rally-{n:03d}.mp4"
            clip.write_bytes(video)
            if frames_csv:
                # pipeline.frame_log looks for NAME.frames.csv beside NAME.mp4
                clip.with_suffix(".frames.csv").write_bytes(frames_csv)
            started = time.monotonic()
            # The court file can carry the shuttle's terminal velocity: feather and nylon fly differently.
            vt = float(json.loads(self.calibration.read_text()).get("vt", physics.DEFAULT_VT))
            report = pipeline.analyse(str(clip), str(self.calibration), mode, vt=vt)
            result = {"rally": n, "mode": mode.value, **report.as_dict(),
                      "seconds_to_call": round(time.monotonic() - started, 2)}
            self.calls.append(result)
            return result


def make_handler(session: Session):
    class Handler(BaseHTTPRequestHandler):
        def _json(self, status: int, body) -> None:
            data = json.dumps(body).encode()
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)

        def _body(self) -> bytes | None:
            length = int(self.headers.get("Content-Length") or 0)
            if length <= 0 or length > MAX_BODY:
                self._json(413 if length > MAX_BODY else 400, {"error": "missing or oversized body"})
                return None
            return self.rfile.read(length)

        def do_GET(self):
            path = urlparse(self.path).path
            if path == "/health":
                self._json(200, {"ok": True, "calibrated": session.calibration is not None})
            elif path == "/calls":
                self._json(200, session.calls)
            else:
                self._json(404, {"error": f"no such page: {path}"})

        def do_PUT(self):
            if urlparse(self.path).path != "/calibration":
                return self._json(404, {"error": "PUT only on /calibration"})
            body = self._body()
            if body is None:
                return
            try:
                session.set_calibration(json.loads(body))
            except (ValueError, json.JSONDecodeError) as e:
                return self._json(422, {"error": str(e)})
            self._json(200, {"ok": True})

        def do_POST(self):
            url = urlparse(self.path)
            if url.path == "/dropcheck":
                body = self._body()
                if body is None:
                    return
                parts = _multipart(self.headers.get("Content-Type", ""), body)
                if "video" not in parts:
                    return self._json(422, {"error": "form field \"video\" is missing"})
                try:
                    return self._json(200, session.drop(parts["video"], parts.get("frames")))
                except Exception as e:  # a bad clip must not take the server down mid-session
                    return self._json(422, {"error": f"{type(e).__name__}: {e}"})
            if url.path != "/rally":
                return self._json(404, {"error": "POST only on /rally or /dropcheck"})
            try:
                mode = court.Mode(parse_qs(url.query).get("mode", ["doubles"])[0])
            except ValueError:
                return self._json(422, {"error": "mode must be singles or doubles"})
            body = self._body()
            if body is None:
                return
            parts = _multipart(self.headers.get("Content-Type", ""), body)
            if "video" not in parts:
                return self._json(422, {"error": "form field \"video\" is missing"})
            try:
                self._json(200, session.call(parts["video"], parts.get("frames"), mode))
            except Exception as e:  # a bad clip must not take the server down mid-session
                self._json(422, {"error": f"{type(e).__name__}: {e}"})

        def log_message(self, fmt, *args):
            print(f"[{time.strftime('%H:%M:%S')}] {self.address_string()} {fmt % args}")

    return Handler


def _multipart(content_type: str, body: bytes) -> dict[str, bytes]:
    """Form fields by name from a multipart/form-data body."""
    if not content_type.startswith("multipart/form-data"):
        return {}
    msg = BytesParser(policy=HTTP).parsebytes(b"Content-Type: " + content_type.encode() + b"\r\n\r\n" + body)
    out = {}
    for part in msg.iter_parts():
        name = part.get_param("name", header="content-disposition")
        if name:
            out[name] = part.get_payload(decode=True) or b""
    return out


def _lan_address() -> str:
    """This laptop's address on the network it would use to reach others (the phone's hotspot on court)."""
    import socket
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
        try:
            # No packet is sent: connecting a UDP socket only picks the outgoing interface.
            s.connect(("10.255.255.255", 1))
            return s.getsockname()[0]
        except OSError:
            return "127.0.0.1"


def serve(port: int = 8765, root: str = "sessions") -> ThreadingHTTPServer:
    session = Session(Path(root))
    server = ThreadingHTTPServer(("0.0.0.0", port), make_handler(session))
    server.session = session
    return server


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--port", type=int, default=8765)
    ap.add_argument("--dir", default="sessions", help="where each session's clips and calls are kept")
    args = ap.parse_args(argv)
    server = serve(args.port, args.dir)
    print(f"Court Commander server on port {args.port}; clips go to {server.session.dir}")
    print(f"On the phone, type: {_lan_address()}:{args.port}")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
