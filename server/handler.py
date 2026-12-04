"""
wax-player: HTTP handler (http.server, like More'Wax)

GET  /                      web UI
GET  /static/...            UI files
GET  /art/<hash>-<size>.jpg cover art, content-addressed, cached forever
GET  /api/albums            album list for the cover wall
GET  /api/albums/<id>       album with its tracks
GET  /api/status            library counts and scan progress
POST /api/scan              start a rescan
GET  /media/<id>.<ext>      audio file for renderers: Range, DLNA headers (also HEAD)
"""

from __future__ import annotations

import http.server
import json
import mimetypes
import re
import urllib.parse
from datetime import datetime, timezone
from pathlib import Path

from server import art, config, database, scanner

AUDIO_MIME = {".flac": "audio/flac", ".mp3": "audio/mpeg", ".wav": "audio/wav", ".aif": "audio/aiff", ".aiff": "audio/aiff"}
# DLNA: streaming transfer, byte seek supported (OP=01), as served in the Phase 0 spike
DLNA_FEATURES = "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"
CHUNK = 256 * 1024


class Handler(http.server.BaseHTTPRequestHandler):
    server_version = "wax-player"

    def log_message(self, fmt, *args):
        status = args[1] if len(args) > 1 else "?"
        safe_path = self.path.replace("\n", "").replace("\r", "")
        ts = datetime.now(timezone.utc).strftime("%H:%M:%S")
        print(f"  {ts}  {self.command:6s} {safe_path}  ->  {status}")

    # ── responses ─────────────────────────────────────────────

    def send_json(self, data, status: int = 200):
        body = json.dumps(data, ensure_ascii=False).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-cache")
        self.end_headers()
        self.wfile.write(body)

    def send_file(self, path: Path, cache: str = "no-cache"):
        try:
            data = path.read_bytes()
        except OSError:
            return self._404()
        mime, _ = mimetypes.guess_type(str(path))
        self.send_response(200)
        self.send_header("Content-Type", mime or "application/octet-stream")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", cache)
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(data)

    def _404(self):
        self.send_json({"error": "not found"}, 404)

    @staticmethod
    def _inside(base: Path, untrusted: str) -> Path | None:
        """Resolve untrusted (a URL path tail) inside base, or None if it escapes or does not exist."""
        try:
            p = (base / urllib.parse.unquote(untrusted)).resolve()
        except (OSError, ValueError):
            return None
        return p if p.is_file() and p.is_relative_to(base.resolve()) else None

    def path_only(self) -> str:
        return urllib.parse.urlparse(self.path).path.rstrip("/") or "/"

    # ── routing ───────────────────────────────────────────────

    def do_HEAD(self):
        p = self.path_only()
        if p.startswith("/media/"):
            return self._media(p)
        return self.do_GET()

    def do_GET(self):
        p = self.path_only()
        if p in ("/", "/index.html"):
            return self.send_file(config.STATIC_DIR / "index.html")
        if p.startswith("/static/"):
            f = self._inside(config.STATIC_DIR, p[len("/static/") :])
            return self.send_file(f) if f else self._404()
        if p.startswith("/art/"):
            f = art.art_path(p[len("/art/") :])
            return self.send_file(f, cache="public, max-age=31536000, immutable") if f else self._404()
        if p == "/api/albums":
            return self.send_json(database.list_albums())
        m = re.fullmatch(r"/api/albums/(\d+)", p)
        if m:
            album = database.get_album(int(m.group(1)))
            return self.send_json(album) if album else self._404()
        if p == "/api/status":
            return self.send_json({**database.counts(), "scan": scanner.state(), "music_dir": str(config.MUSIC_DIR)})
        if p.startswith("/media/"):
            return self._media(p)
        return self._404()

    def do_POST(self):
        p = self.path_only()
        if p == "/api/scan":
            scanner.request_scan()
            return self.send_json({"ok": True, "scan": scanner.state()}, 202)
        return self._404()

    # ── media ─────────────────────────────────────────────────

    def _media(self, p: str):
        m = re.fullmatch(r"/media/(\d+)(\.\w+)?", p)
        track = database.get_track(int(m.group(1))) if m else None
        f = self._inside(config.MUSIC_DIR, track["path"]) if track else None
        if not f:
            return self._404()
        size = f.stat().st_size
        start, end = 0, size - 1
        partial = False
        rng = self.headers.get("Range", "")
        rm = re.fullmatch(r"bytes=(\d*)-(\d*)", rng.strip())
        if rm and (rm.group(1) or rm.group(2)):
            if rm.group(1):
                start = int(rm.group(1))
                end = min(int(rm.group(2)), size - 1) if rm.group(2) else size - 1
            else:  # suffix range: last N bytes
                start = max(0, size - int(rm.group(2)))
            if start > end or start >= size:
                self.send_response(416)
                self.send_header("Content-Range", f"bytes */{size}")
                self.end_headers()
                return
            partial = True
        length = end - start + 1
        self.send_response(206 if partial else 200)
        self.send_header("Content-Type", AUDIO_MIME.get(f.suffix.lower(), "application/octet-stream"))
        self.send_header("Content-Length", str(length))
        self.send_header("Accept-Ranges", "bytes")
        if partial:
            self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
        self.send_header("contentFeatures.dlna.org", DLNA_FEATURES)
        self.send_header("transferMode.dlna.org", "Streaming")
        self.end_headers()
        if self.command == "HEAD":
            return
        try:
            with f.open("rb") as fh:
                fh.seek(start)
                remaining = length
                while remaining > 0:
                    chunk = fh.read(min(CHUNK, remaining))
                    if not chunk:
                        break
                    self.wfile.write(chunk)
                    remaining -= len(chunk)
        except (BrokenPipeError, ConnectionResetError):
            pass  # renderers drop connections when they seek or skip
