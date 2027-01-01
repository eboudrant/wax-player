"""
wax-player: HTTP handler (http.server, like More'Wax)

GET  /                      web UI
GET  /static/...            UI files
GET  /art/<hash>-<size>.jpg cover art, content-addressed, cached forever
GET  /api/albums            album list for the cover wall
GET  /api/albums/<id>       album with its tracks
GET  /api/hello             what a client asks first: is this wax-player, its version, and what it can do (server/hello.py)
GET  /api/status            library counts and scan progress
GET  /api/search?q=...&tag=&liked=1  tracks matching every word (title, artist, album), best first (an artist's own when q is their name)
GET  /api/tracks?sort=&desc=1&q=&offset=&limit=  all tracks, sorted (title, artist, album, year, duration, added, plays, played, quality)
GET  /api/libraries         music folders with track counts
POST /api/libraries/add     {"path": "/Volumes/other"}, then rescans; /remove {"name": ...} stops scanning a folder
GET  /api/fs?path=...       sub-folders of a folder, for the folder picker
GET  /api/setup             first-run wizard state (needed while the library is empty and setup was never finished)
POST /api/setup/finish      {"metadata_online": bool}: ends the wizard and starts the scan
GET  /api/catalog           the tracks of every album at once, for a client to keep; not sent again to who has it (If-None-Match)
GET  /api/tags              tags in use with album counts
GET  /api/labels            the record labels, each with its albums (server/labels.py)
POST /api/albums/<id>/tags  {"tags": [...]} replaces the album's tags
GET  /api/albums/<id>/covers?source=files|musicbrainz|apple|deezer|discogs&q=  cover candidates; /api/covers/image?u= thumbnail proxy
POST /api/albums/<id>/cover {"url"|"digest", "source"} sets the cover; /cover/reset goes back to the files' art
POST /api/albums/<id>/cover/upload  a picture of the owner's (the body, Content-Type image/jpeg, image/png or image/webp)
GET  /api/albums/<id>/details  what the edit form shows: per field the value, the files' and MusicBrainz's (?names=1 asks for its names)
POST /api/albums/<id>/details  {"title", "artist", "year", "genre"}: corrects the album, null goes back to the files (server/albumedits.py)
POST /api/albums/<id>/titles/find  {"title"?, "artist"?}: the album's editions at MusicBrainz with their track titles (server/tracktitles.py)
POST /api/albums/<id>/titles  {"edition", "tracks": [ids]}: keeps these titles; {"files": true or [ids]}: the files' own; {"undo": true}
POST /api/like              {"kind": "album"|"track"|"episode", "id": n, "liked": true|false}
POST /api/outbox            {"server", "now", "before", "lines": [...]}: what a client tells later, each line once (server/outbox.py)
POST /api/albums/<id>/info/refresh  look the album up again on MusicBrainz / Wikipedia (blocking, a few seconds)
GET  /api/liked/tracks      liked tracks, most recent first
GET  /api/playlists, /api/playlists/<id>; POST /api/playlists, /api/playlists/<id>/<change>  this profile's playlists (server/playlists.py)
GET  /api/podcasts, /api/podcasts/<id>?start=&new=1, /api/podcasts/episodes/<number>, /api/podcasts/liked?start=
POST /api/podcasts/look {"link"}, /add {"found"}, /check, /<id>/remove, /<id>/restore, /episodes/<number> {"played"}
POST /api/podcasts/bookmark {"id", "episode", "position", "color", "comment"}, or {"id", "gone": true}: a mark in an episode (server/podcastmarks.py)
                            the podcasts this profile follows (server/podcasts.py)
GET  /api/stats?days=n      listening statistics (all time without days)
GET  /api/stats/listening?days=n&zone=name&tz=minutes  history statistics: over time, when, what, skips
GET  /api/stats/library     library statistics: size, formats, quality, decades, genres, folders
POST /api/scan              start a rescan
GET  /api/tracks/<id>/waveform  outline of a track for the waveform seek bar (see server/waveform.py)
GET  /api/tracks/<id>/meters    sound levels per channel for the VU meters of the Now Playing screen (server/meters.py)
GET  /media/<id>.<ext>      audio file for renderers: Range, DLNA headers (also HEAD)
GET  /api/files/<id>.<ext>  the same file for a client that plays or keeps it: its version (ETag), If-Match, If-Range (also HEAD; server/files.py);
     ?small=1 a smaller copy for a client to keep (server/smaller.py), 503 while it is being made
     ?stream=1 made smaller while it plays (server/streamed.py): 410 there is none, 503 not now
GET  /api/renderers         renderers found on the LAN, and the one this page plays on
POST /api/renderers/search  search again (SSDP + StreamMagic probe)
POST /api/renderers/select  {"udn": ...}: play on that device (the music goes along, see server/player.py zones)
GET, POST /api/settings/jam  {"on": true|false}: an experiment, a jam with friends (server/jam.py): {"on", "off": why it cannot be}
GET  /api/jam               the jam at home, with the code for guests (home only); POST /api/jam/start {"name"?}, /name {"name"}, /code (a new one), /close
                            (nobody new comes in), /away {"guest"}, /skip {"on"}, /end
GET, POST /api/settings/podcasts  {"on": true|false}: an experiment, podcasts for everybody here (server/podcasts.py); off: /api/podcasts is not there
GET, POST /api/settings/small_stream  {"on": true|false}: music made smaller while it plays away from home (server/streamed.py)
POST /api/settings/scan_check  {"minutes": 0|1|5|15|60}: how often new music is looked for between scans (0: off)
GET  /api/playing           which devices play now, from what is known already: no device is asked (server/player.py now_playing)
POST /api/settings/queue_mode  {"mode": "auto"|"device"|"shared"}: a queue per device or one for all (like Spotify); auto: a queue per
                          device, and who opens the app is shown what plays at home
POST /api/settings/theme  {"theme"?: "black-hifi"|"blue-glow"|..., "meters"?: "dark"|"light", "cover_colors"?: "off"|"slight"|"more"}: the app's
                          theme, for every page, the look of its meters when it has two, and how much of the cover's colour what plays
                          takes (server/appearance.py)
POST /api/browser/select    {"client", "tab", "name"}: play in this browser (server/browser.py)
POST /api/browser/sync      {"client", "tab", "name", "kind", "report": {...}}: what the page plays -> what it should play. With `load` and `seek`
                            (the last answer's `load` and `seek.seq`) in the report, its music goes on when the server started again.
                            `compressed`, from outside: a lossless track can be had as /api/files/<id>.mp3?stream=1
POST /api/browser/bye       {"client", "tab"}: the playing page is closing
POST /api/renderers/max_volume  {"udn": ..., "max_volume": 1-100}: wax-player never sets that device louder (100: no limit)
GET  /devicetest/<file>        a sound of the device test (server/testsounds.py)
GET  /api/devicetest?udn=&token=   a device test's progress; POST /api/devicetest/start {udn, step?: one check again}, /answer {udn, token, ask, value},
     /stop {udn, token}: LAN only (server/devicetest.py)
POST /api/devicetest/report {udn, firmware?}: what a report would say, and GitHub's form filled in with it (server/devicereport.py);
     nothing is sent from here. /reported {udn}: the page opened that form.
     /later {udn}: no more offer of the test in the device picker
GET  /calibration/clicks.wav   the click track of the timing calibration (server/calibrate.py)
GET  /api/calibration?token=   a calibration's progress; POST /api/calibration/start, /tap {token, at}, /finish, /save
GET  /api/backup             backup settings, status and the local backups; GET /api/backup/download/<name> (LAN only); POST /api/backup/link {name}:
     that address for a browser that is no admin's, good for two minutes
POST /api/backup/settings {local_on, dir, keep, time, include_library, drive_on, drive_keep}; /now;
     /restore {name, confirm: "RESTORE", where: local|drive, id}; /drive/client {client_id, client_secret};
     /drive/connect (a code for google.com/device); /drive/disconnect (LAN only)
GET  /api/discogs           whether a Discogs token is set, the account, the search for links (server/discogs.py);
     POST /api/discogs/token {"token"}, /api/discogs/forget (LAN only)
GET  /api/outside           the port for outside: its name, who may come in, the browsers that are signed in (server/signin.py; home only,
     and without an admin PIN no more than {on, pin, forbidden, why});
     POST /api/outside/address {host}, /client {client_id, client_secret}, /switch {on}, /people {address, profile}, /people/remove {address},
     /browsers/remove {id} or {all: true} (devices too), /check (where that name leads: server/outsidecheck.py);
     /idle/remove {ids} (browsers and devices, those of them that were not used for 30 days),
     /invite {profile} (an invitation for a device, its text told once: server/invitation.py), /invite {take_back},
     /device {id, profile} or {id, name} or {id, remove: true} or {remove_all: true}
POST /api/outside/reserve {invitation, key, device}: anybody's who has an invitation: a device takes it at home, by hashes, to come in outside later;
     with {code}, the digits that a person typed, `invitation` is the hash of a secret of its own, and wrong ones are counted
POST /api/outside/prove {device, random, at}: a device that came in outside asks at home whether this is its server: {proof}
GET  /api/update            the running and the latest version, the update under way, the last one (server/updates.py)
GET  /api/log                what the server said, its newest lines; GET /api/log/file: seven days of it as text (server/serverlog.py; an admin, LAN only)
GET  /api/update/notes      the release notes people read, newest first (server/releasenotes.py)
POST /api/update/settings {"check": bool}; /check (now, or {"opened": true}: if the last one is 10 minutes old);
     /api/update and /api/update/back {"version", "confirm": the version} (LAN only)
POST /api/update/auto {"on"?, "time"?} and /api/update/auto/not {"version"}: new versions installed by themselves (server/autoupdate.py, LAN only)
GET  /api/library/duplicates   duplicate albums (server/duplicates.py); GET /api/library/trash: writable, trash size
GET  /api/library/moved        albums recognised in another folder, the latest first (server/moved.py)
POST /api/library/remove/plan and /remove {album_id, keep_id, confirm}; /remove/batch/plan and /remove/batch
     {items: [{album_id, keep_id}], confirm: "REMOVE <n>"}; /trash/empty {confirm: "DELETE"} (server/trash.py)
POST /api/renderers/volume_again {"udn": ...}: a device that refused a volume change is tried again (server/capabilities.py)
POST /api/renderers/power      {"udn": ..., "on": bool}: wake a device, or put it to sleep (StreamMagic devices; its music pauses)
POST /api/renderers/idle_sleep {"udn": ..., "minutes": 0|10|20|30|60|120}: a device with a standby goes to it when idle
POST /api/renderers/levelling  {"udn": ..., "on": bool}: volume levelling between albums (server/levelling.py)
POST /api/renderers/meters  {"udn": ..., "delay_ms"?, "power_w"?, "sensitivity"?}: VU meters per device
Every request is about the profile its page chose (header X-Wax-Profile, or ?profile=): its likes, history, plays and
stats; without one, or with one that does not exist, the first profile (server/profiles.py).
GET  /api/profiles          who there is and who this request is about; POST {"name", "color"?} makes one, POST /api/profiles/<id>
     {"name"?, "color"?, "admin"?} changes it, POST /api/profiles/<id>/remove takes away one that has no like, listen or playlist (LAN only);
     POST /api/profiles/order {"ids": all of them} gives their order
Once an admin set a PIN, changes are an admin's but for those `anyone` lists (server/admins.py): 403 with "admin": true for the others.
POST /api/admin/unlock {"pin"}: remembers this device; /lock forgets it; /pin {"pin", "current"?} sets or changes it, "" removes it. The
     page is given its token as a cookie; another client says {"token": true}, has it in the answer and sends it as X-Wax-Admin
     "admin" in the answers: {"pin", "device", "may"}, at home "four_digits" too (`admins.state`). A new PIN that is easy to guess: 400
Player requests are about the device the page chose: headers X-Wax-Client (the browser's id) and X-Wax-Zone (the
device), or ?client=&zone= (images). Without them: the last network device chosen.
GET  /api/player            playback state for the UI (with "now": what the device plays from another source)
GET  /api/events            the same state, sent each time it changes over a connection that stays open (server/events.py), ?every= seconds at most
GET  /api/player/art        cover of that other source, fetched by the server
POST /api/player/play       {"album_id": n, "index": i} or {"track_ids": [...], "index": i} or {"episode": number, "from_start": true or "at": seconds}
                            (episodes may stand among track_ids: one that this profile does not follow, or that is gone, is left out,
                            and "missing" in the answer counts them)
                            or {"playlist": id, "item"?: from this line on, "shuffle"?: true}: a playlist of one's own (server/playlists.py)
POST /api/player/<cmd>      pause, resume, stop, next, previous; seek {"position": s}; volume {"volume": v};
                           jump {"seconds": s}: from where the device is now, back when it is below 0; several quick ones add up;
                            sleep {"minutes": n} or {"after": "track"|"album"}, {} for off (server/sleeptimer.py)
GET  /api/player/queue      queue entries with track and album info
GET  /api/history?before=<id>&limit=n  listening history, newest first (each listen: times, position, outcome)
POST /api/history/<id>/play {"resume": bool} plays that track now, then the queue goes on
GET  /api/history/usage     size of the history; POST /api/history/limit {"mb": 0|10|25|50|100|250} caps it (0: none)
POST /api/player/queue/<op> add {"album_id"|"track_ids"|"playlist", "where": "next"|"end"}, remove {"pos"}, move {"pos", "to"},
                            jump {"pos"}, clear (drops what comes after the current track). With "entry", a line's number, it is about that
                            one, wherever it is by now
"""

from __future__ import annotations

import gzip
import hashlib
import http.client
import http.server
import json
import mimetypes
import os
import re
import select
import socket
import sys
import threading
import time
import urllib.parse
from datetime import datetime, timezone
from pathlib import Path

from server import (
    access,
    admins,
    albumedits,
    albumsets,
    appearance,
    art,
    autoupdate,
    backup,
    boxsets,
    browser,
    calibrate,
    capabilities,
    certified,
    config,
    covercolors,
    covers,
    database,
    debugmcp,
    devicereport,
    devicetest,
    discogs,
    duplicates,
    episodewave,
    events,
    files,
    gdrive,
    hello,
    history,
    invitation,
    jam,
    labels,
    letin,
    levelling,
    libraries,
    libstats,
    listenstats,
    loudness,
    metadata,
    meters,
    moved,
    news,
    otherserver,
    outbox,
    outsidecheck,
    outward,
    pagefiles,
    player,
    playlists,
    podcastmarks,
    podcastrelay,
    podcasts,
    profiles,
    renderers,
    scanner,
    seektime,
    serverlog,
    settingslist,
    setup,
    signin,
    smaller,
    streamed,
    testsounds,
    tracktitles,
    trash,
    updates,
    userdata,
    waveform,
)
from server.upnp import device, didl, ssdp
from server.upnp.device import UpnpError

mimetypes.add_type("font/woff2", ".woff2")  # the page's fonts and icons (static/vendor/): not every system knows it
mimetypes.add_type("application/manifest+json", ".webmanifest")  # the Home Screen app's manifest (static/)

AUDIO_MIME = {".flac": "audio/flac", ".mp3": "audio/mpeg", ".wav": "audio/wav", ".aif": "audio/aiff", ".aiff": "audio/aiff", ".m4a": "audio/mp4"}
_NPT = re.compile(r"npt\s*=\s*([\d:.]+)\s*-\s*([\d:.]*)", re.IGNORECASE)


def _npt_seconds(text: str) -> float:
    """DLNA normal play time: '926.5' or '0:15:26.500' -> seconds."""
    seconds = 0.0
    for part in text.split(":"):
        seconds = seconds * 60 + float(part)
    return seconds


CHUNK = 256 * 1024
MAX_BODY_BYTES = 64 * 1024
MAX_QUEUE_BYTES = 1024 * 1024  # tracks to play, each by its number: some 150,000
MAX_ART_BYTES = 5 * 1024 * 1024
_art_cache: dict[str, tuple[str, bytes]] = {}
STANDS_STILL = 600  # seconds for a part of an answer to be taken from outside: a line that went dead there does not stay for good
_files_outside = access.Share(32)  # music sent there at once
_events_outside = access.Share(events.MOST // 2)
GZIP_FROM = 1400  # bytes: below, the answer is one packet anyway
_TEXT = ("text/", "application/javascript", "application/json", "application/manifest+json", "image/svg+xml")
_packed: dict[str, tuple[str, bytes]] = {}  # a static file -> its ETag and itself, compressed


class BadBody(ValueError):
    def __init__(self, message: str, status: int = 400):
        super().__init__(message)
        self.status = status


class _AsSent:
    """The lines of a request as they come, kept for a look at them."""

    def __init__(self, rfile, first: bytes):
        self._rfile, self.lines = rfile, [first]

    def readline(self, most: int = -1) -> bytes:
        line = self._rfile.readline(most)
        self.lines.append(line)
        return line

    def are_good(self) -> bool:
        """Each ends as the others do, and holds no other sign for an end: some programs take that for one, and some do not."""
        ends = {b"\r\n" if line.endswith(b"\r\n") else line[-1:] for line in self.lines}
        return ends in ({b"\r\n"}, {b"\n"}) and not any(b"\r" in line.removesuffix(b"\r\n") for line in self.lines)


class Server(http.server.ThreadingHTTPServer):
    # connections that may wait to be taken: a page fetches each cover over its own, several pages and clients at once. Python's own number
    # is 5: on Linux the next ones were let in a second late or more, elsewhere refused
    request_queue_size = 128
    daemon_threads = True

    def handle_error(self, request, client_address):
        """What nobody foresaw: its kind and where it happened. Who left in the middle is none of it."""
        if not isinstance(error := sys.exception(), ConnectionError):
            print(f"  an error: {serverlog.what(error)}")


_asked = threading.Condition()
_answering = 0  # POSTs that are being answered


def last_answers(seconds: float) -> bool:
    """At the end: who asked for something is answered first. "Go back" is what ends the server, before its own answer is out."""
    with _asked:
        return _asked.wait_for(lambda: not _answering, seconds)


def _with_missing(state: dict, missing: int | None) -> dict:
    """`missing`: episodes that were left out; None: only music was asked for, whose answer stays as it is."""
    return state if missing is None else {**state, "missing": missing}


class Handler(http.server.BaseHTTPRequestHandler):
    server_version = "wax-player"
    at_door = False  # the port for outside has its own (server/door.py)
    timeout = 60  # seconds for each part of a request to arrive; none for the answer at home (send_response): a paused player reads on later

    def parse_request(self) -> bool:
        """False: answered already. A request whose lines are broken is refused here, at both ports, before anything goes by its headers."""
        rest, self.rfile = self.rfile, _AsSent(self.rfile, self.raw_requestline)
        try:
            words = str(self.raw_requestline, "iso-8859-1").split()  # as Python does it
            if words and len(words) != 3:  # two: no version, from before there were headers
                return self._refuse_lines()
            if not super().parse_request():
                return False
            if self.request_version == "HTTP/0.9" or not self.rfile.are_good() or access.broken(self.headers):
                return self._refuse_lines()
            return True
        finally:
            self.rfile = rest

    def _refuse_lines(self) -> bool:
        self.close_connection = True
        self.headers = None  # nothing goes by them any more
        self.request_version, self.requestline = "HTTP/1.0", ""  # said in the log without what they sent
        self.command = getattr(self, "command", None) or ""
        self.send_error(400, "The lines of this request are broken")
        return False

    def log_message(self, fmt, *args):
        status = args[1] if len(args) > 1 else "?"
        if not hasattr(self, "path"):  # a connection that never sent a request
            print(f"  {fmt % args}")
            return
        ts = datetime.now(timezone.utc).strftime("%H:%M:%S")
        print(f"  {ts}  {self.command:6s} {self._said_path()}  ->  {status}")

    def _tell(self, e: Exception) -> None:
        """What went wrong, in the log."""
        print(f"  error on {self.command} {self._said_path()}: {self._said_error(e)}")

    def _said_error(self, e: Exception) -> str:
        """For the log. Not its own words, which may repeat what was sent."""
        return serverlog.what(e)

    def _said_path(self) -> str:
        """The path for the log: on one line, and without the key of a link (server/admins.py)."""
        return re.sub(r"([?&]key=)[^&]*", r"\1...", self.path.replace("\n", "").replace("\r", ""))

    # ── responses ─────────────────────────────────────────────

    _began = False  # an answer's first line is out
    _status_sent = 0

    def send_response(self, code, message=None):
        self._began, self._status_sent = True, code
        self.connection.settimeout(STANDS_STILL if self._outside() else None)
        super().send_response(code, message)
        self.send_header("X-Content-Type-Options", "nosniff")

    def _takes_gzip(self) -> bool:
        return "gzip" in self.headers.get("Accept-Encoding", "").lower()

    def _has_it(self, etag: str) -> bool:
        """The client has the answer of this name already, and was told so."""
        if not etag or etag not in self.headers.get("If-None-Match", ""):
            return False
        self.send_response(304)
        self.send_header("ETag", etag)
        self.send_header("Vary", "Accept-Encoding")
        self.send_header("Cache-Control", "no-cache")
        self.end_headers()
        return True

    _catalog_of: tuple | None = None  # what the one that is sent now is made from
    _catalog: tuple = (None, "")  # what the last one was made from, and its name

    def _send_catalog(self) -> None:
        """A client asks for it after each time that it reads the library. Mostly nothing in it has changed: then nothing is read for it. What it goes by
        is looked at first, so that a change meanwhile counts for the next time."""
        of = scanner.grouping_count(), database.library_id(), id(database.conn()), smaller.can()
        was, etag = Handler._catalog
        if was == of and self._has_it(etag):
            return
        self._catalog_of = of
        self.send_json(database.catalog(), tagged=True)

    def send_json(self, data, status: int = 200, tagged: bool = False, headers: dict | None = None):
        """`tagged`: a large answer that seldom changes. Who has it already (If-None-Match) is told so, and not sent it again."""
        body = json.dumps(data, ensure_ascii=False).encode()
        etag = f'W/"{hashlib.sha256(body).hexdigest()[:32]}"' if tagged else ""
        if self._catalog_of:  # before it is sent: who asks again at once has it
            Handler._catalog, self._catalog_of = (self._catalog_of, etag), None
        if self._has_it(etag):
            return
        packed = len(body) >= GZIP_FROM and self._takes_gzip()
        if packed:  # the album list: 500 KB, 85 compressed
            body = gzip.compress(body, 5, mtime=0)
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        if packed:
            self.send_header("Content-Encoding", "gzip")
        self.send_header("Vary", "Accept-Encoding")
        self.send_header("Content-Length", str(len(body)))
        if etag:
            self.send_header("ETag", etag)
        self.send_header("Cache-Control", "no-cache")
        for name, value in (headers or {}).items():
            self.send_header(name, value)
        self.end_headers()
        if self.command != "HEAD":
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

    def _send_static(self, path: Path):
        """A file of the page: compressed, and not sent again while it is the one the browser has. `no-cache`: the browser asks
        every time, so a new version is seen at once. Kept for a year: static/vendor/, whose names say their version, and a file asked for by
        what is in it (server/pagefiles.py)."""
        try:
            data = path.read_bytes()  # once: what it is called, whether it is kept and what is sent are of the same bytes
        except OSError:
            return self._404()
        now = pagefiles.content(data)
        kept = (config.STATIC_DIR / "vendor").resolve() in path.resolve().parents or self._query("v") == now
        mime = mimetypes.guess_type(str(path))[0] or "application/octet-stream"
        return self._send_bytes(str(path), data, now, mime, "public, max-age=31536000, immutable" if kept else "no-cache")

    def _send_page(self):
        """The page itself: asked for at every visit, and not sent again while nothing in it changed, its files neither."""
        try:
            data = pagefiles.page().encode()
        except OSError:
            return self._404()
        return self._send_bytes("", data, pagefiles.content(data), "text/html", "no-cache", pagefiles.may())

    def _send_bytes(self, name: str, data: bytes, now: str, mime: str, cache: str, more: dict[str, str] | None = None):
        """`now`: what is in `data` (pagefiles.content). `name`: under which it is kept compressed."""
        etag = f'W/"{now}"'
        if etag in self.headers.get("If-None-Match", ""):
            self.send_response(304)
            self.send_header("ETag", etag)
            self.send_header("Cache-Control", cache)
            for header in (more or {}).items():
                self.send_header(*header)
            self.end_headers()
            return None
        packed = len(data) >= GZIP_FROM and mime.startswith(_TEXT) and self._takes_gzip()
        if packed:
            ready = _packed.get(name)
            if not ready or ready[0] != etag:
                ready = _packed[name] = (etag, gzip.compress(data, 6, mtime=0))
            data = ready[1]
        self.send_response(200)
        self.send_header("Content-Type", mime)
        if packed:
            self.send_header("Content-Encoding", "gzip")
        self.send_header("Vary", "Accept-Encoding")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("ETag", etag)
        self.send_header("Cache-Control", cache)
        for header in (more or {}).items():
            self.send_header(*header)
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(data)
        return None

    def read_json(self) -> dict:
        """The request's body, {} without one. One that cannot be read is refused: taken as empty, a body cut short emptied an
        album's tags."""
        try:
            n = int(self.headers.get("Content-Length") or 0)
        except ValueError:
            raise BadBody("a bad Content-Length") from None
        if n <= 0:
            return {}
        p = self.path.split("?")[0]
        many = p in ("/api/player/play", "/api/player/queue/add") or (p.startswith(("/api/playlists", "/api/sets")) and not self.at_door)
        limit = MAX_QUEUE_BYTES if many else MAX_BODY_BYTES
        if n > limit:
            raise BadBody("the request is too big", 413)
        try:
            data = json.loads(self.rfile.read(n))
        except (ValueError, RecursionError):
            raise BadBody("the request is not JSON") from None
        if not isinstance(data, dict):
            raise BadBody("the request is not a JSON object")
        return data

    def _outside(self) -> bool:
        headers = getattr(self, "headers", None)  # none yet: a request that cannot be read
        return headers is not None and access.from_outside(headers)

    def _only_at_home(self, what: str = "the music folders"):
        self.send_json({"error": f"{what} can only be changed from the local network"}, 403)

    def _server_log(self, p: str):
        """What the server said (server/serverlog.py): for an admin (ADMIN_READS), at home."""
        if self._outside():
            return self.send_json({"error": "the log can only be read from the local network"}, 403)
        if p == "/api/log":
            return self.send_json({**serverlog.last(), **({"debug": debugmcp.KEY_FILE, "debug_update": config.DEBUG_MCP_UPDATE} if debugmcp.on() else {})})
        data = serverlog.everything()
        self.send_response(200)
        self.send_header("Content-Type", "text/plain; charset=utf-8")
        self.send_header("Content-Disposition", f'attachment; filename="wax-player-log-{time.strftime("%Y-%m-%d-%H%M")}.txt"')
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(data)
        return None

    def _debug(self, no: int):
        """An AI agent looks for a fault (server/debugmcp.py). Who may not even know of it got the answer of any address that is not there."""
        if no:
            return self.send_json({"error": "no"}, no, headers={"WWW-Authenticate": "Bearer"} if no == 401 else None)
        if self.command != "POST":
            return self.send_json({"error": "ask with POST"}, 405, headers={"Allow": "POST"})
        size = self.headers.get("Content-Length") or ""
        if self.headers.get_content_type() != "application/json":
            return self.send_json({"error": "send JSON"}, 415)
        if not re.fullmatch(r"[0-9]{1,9}", size) or int(size) > debugmcp.MOST:
            return self.send_json({"error": "the request is too big, or does not say how big it is"}, 413)
        status, said = debugmcp.answer(self.rfile.read(int(size)), debugmcp.may_update(self.headers))
        if said is None:
            self.send_response(status)
            self.send_header("Content-Length", "0")
            return self.end_headers()
        return self.send_json(said, status)

    def _only_an_admin(self):
        self.send_json({"error": admins.REFUSED, "admin": True}, 403)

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
            return self._safely(lambda: self._media(p))
        if p == "/calibration/clicks.wav":
            return self._safely(lambda: self._send_audio(calibrate.click_file()))
        if p.startswith("/devicetest/"):
            return self._safely(lambda: self._test_sound(p))
        return self.do_GET()

    def do_GET(self):
        if not self.at_door:
            outsidecheck.seen(self.path, "home")
        if self.path_only() == "/mcp" and (no := debugmcp.refused(self.headers, self.client_address[0], self.at_door)) != 404:
            return self._debug(no)
        self._safely(self._get)

    def do_POST(self):
        global _answering
        with _asked:
            _answering += 1
        try:
            self._do_post()
        finally:
            with _asked:
                _answering -= 1
                _asked.notify_all()

    def _do_post(self):
        if self.path_only() == "/mcp" and (no := debugmcp.refused(self.headers, self.client_address[0], self.at_door)) != 404:
            return self._debug(no)
        m = re.fullmatch(r"/api/albums/(\d+)/cover/upload", self.path_only())
        if m and self.headers.get("Content-Type", "").lower().startswith("image/"):  # no "simple" cross-site post either
            return self._safely(lambda: self._cover_upload(int(m.group(1))))
        # Only JSON posts: a page on another site can send a "simple" cross-site POST (text/plain, forms) to this
        # LAN server, but not one with an application/json body without a CORS preflight, which is never allowed here.
        if not self.headers.get("Content-Type", "").lower().startswith("application/json"):
            return self.send_json({"error": "send JSON (Content-Type: application/json)"}, 415)
        self._safely(self._post)

    def _safely(self, route):
        """Answer 500 with a message instead of dropping the connection when a route raises. The route answers as the
        profile the page chose."""
        access.came_from(self.headers, self.client_address[0])
        if not self.at_door and access.elsewhere(self.headers):
            return self.send_json({"error": "from outside, open Wax Player by the address made for that"}, 403)
        if not self.at_door and not access.known_host(self.headers):  # there, only whoever signed in gets this far
            return self.send_json({"error": "Wax Player does not know this address: open it by its IP address, or add the name to ALLOWED_HOSTS"}, 421)
        try:
            with profiles.use(self._profile()):
                route()
        except (BrokenPipeError, ConnectionResetError):
            pass
        except OverflowError:  # a number that no row can have
            if not self._began:
                self._404()
        except player.NoPlace as e:
            if self._began:  # it lost its place while it listened
                return
            self.send_json({"error": str(e)}, 503, headers={"Retry-After": "30"})
        except Exception as e:  # noqa: BLE001 - one bad request must not look like a dead server
            if self._began and isinstance(e, TimeoutError) and e.errno is None:
                return  # nobody took it for STANDS_STILL: gone
            self._tell(e)
            if self._began:  # part of the answer is out (a share that went away while a track was sent): a message now would be
                return  # played as music. Cut short, as a lost connection
            try:
                self.send_json({"error": f"server error: {e}"}, 500)
            except OSError:
                pass

    def _get(self):
        p = self.path_only()
        if p in ("/", "/index.html"):
            return self._send_page()
        if admins.ADMIN_READS.fullmatch(p) and not admins.may(self.headers) and not admins.opens(p, self._query("key")):
            return self._only_an_admin()
        if p.startswith("/static/"):
            rel = p[len("/static/") :]
            if rel.endswith("/") or rel == "lab":  # a folder (the component lab): its index page
                rel = rel.rstrip("/") + "/index.html"
            f = self._inside(config.STATIC_DIR, rel)
            if f and f.suffix.lower() == ".html" and (config.STATIC_DIR / "lab").resolve() not in f.resolve().parents:
                return self._404()  # a page goes out as a page, with the header that says what may run in it; the lab is for home only
            return self._send_static(f) if f else self._404()
        if p.startswith("/art/"):
            f = art.art_path(p[len("/art/") :])
            if not f and (data := otherserver.cover(p[len("/art/") :])):
                return self._send_picture("image/jpeg", data, "public, max-age=31536000, immutable")
            return self.send_file(f, cache="public, max-age=31536000, immutable") if f else self._404()
        if p == "/api/albums":
            arriving = scanner.arriving_album_ids()  # still being copied: marked in the library
            return self.send_json([{**a, "arriving": a["id"] in arriving} for a in database.list_albums()])
        m = re.fullmatch(r"/api/albums/(\d+)", p)
        if m:
            album = database.get_album(int(m.group(1)))
            if not album and (in_set := database.set_of_disc(int(m.group(1)))):
                album = database.get_album(in_set)  # grouped since: its set
            if album:
                album["arriving"] = album["id"] in scanner.arriving_album_ids()
                if album["cover_color"] is None:
                    covercolors.soon(album["art_hash"])
                album["set_hint"] = albumsets.suggestion_for(album["id"])  # it looks like one disc of a set
            return self.send_json(album) if album else self._404()
        m = re.fullmatch(r"/api/albums/(\d+)/details", p)
        if m:
            try:
                return self.send_json(albumedits.details(int(m.group(1)), names=self._query("names") == "1"))
            except KeyError:
                return self._404()
        m = re.fullmatch(r"/api/tracks/(\d{13,18})/(waveform|meters)", p)
        if m:  # a track that only another server has
            data = (otherserver.levels if m.group(2) == "meters" else otherserver.waveform)(int(m.group(1)))
            return self.send_json(data) if data else self._404()
        m = re.fullmatch(r"/api/tracks/(\d+)/waveform", p)
        if m and podcasts.is_one(int(m.group(1))):  # what is here: only an episode that plays gets one
            number, mine = int(m.group(1)), self._outside()
            data = episodewave.get(number, mine)
            if not data and self._query("part") == "1" and not mine and (data := episodewave.part(number, profiles.current())):
                return self.send_json(data, headers={"Cache-Control": "no-store"})
            return self.send_json(data) if data else self._404()
        if m:
            track = database.get_track(int(m.group(1))) if config.WAVEFORM else None
            f = libraries.resolve(track["path"]) if track else None
            data = waveform.get(f, track["duration"], self._outside()) if f else None
            return self.send_json(data) if data else self._404()
        m = re.fullmatch(r"/api/tracks/(\d+)/meters", p)
        if m and podcasts.is_one(int(m.group(1))):  # as its outline: what is here
            data = episodewave.levels(int(m.group(1)), mine=self._outside())
            return self.send_json(data) if data else self._404()
        if m:
            track = database.get_track(int(m.group(1)))
            f = libraries.resolve(track["path"]) if track else None
            data = meters.get(f, track["duration"], self._outside()) if f else None
            return self.send_json(data) if data else self._404()
        if p == "/api/renderers":
            return self.send_json(self._renderers())
        if p == "/api/playing":
            return self.send_json(player.now_playing())
        if p == "/api/settings":
            r = self._renderers()
            mode = "auto" if r["queue_auto"] else r["queue_mode"]
            return self.send_json(settingslist.answer(r["renderers"], mode, not access.from_outside(self.headers), admins.may(self.headers)))
        if p == "/api/player":
            pl = self._zone()
            state = pl.glance()
            if self.headers.get(otherserver.FROM) and pl.other:  # another server asks what is ours: not what a third one plays
                state = {**state, "external": pl.external}
            return self.send_json(state | news.now())
        if p == "/api/events":
            return self._events()
        if p == "/api/player/art":
            return self._device_art()
        if p == "/api/player/queue":
            return self.send_json(self._zone().queue_view(own=bool(self.headers.get(otherserver.FROM))))
        if p == "/api/setup":
            s = setup.state()
            return self.send_json({**s, "needed": s["needed"] and admins.may(self.headers)})  # who may not finish it has the page
        if p == "/api/history":
            qs = urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query)
            before = qs.get("before", [""])[0]
            limit = qs.get("limit", ["50"])[0]
            return self.send_json(history.page(int(before) if before.isdigit() else None, int(limit) if limit.isdigit() else 50))
        if p == "/api/history/usage":
            return self.send_json(history.usage())
        if p == "/api/libraries":
            return self.send_json({"folders": libraries.status(), "scan": scanner.state()})
        if p == "/api/fs":
            if access.from_outside(self.headers):
                return self._only_at_home()
            path = urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query).get("path", [""])[0]
            try:
                return self.send_json(libraries.browse(path or str(libraries.roots()[0].path)))
            except libraries.FolderError as e:
                return self.send_json({"error": str(e)}, 400)
        if p == "/api/tags":
            return self.send_json(userdata.all_tags())
        if p == "/api/labels":
            return self.send_json(labels.listing())
        m = re.fullmatch(r"/api/albums/(\d+)/covers", p)
        if m:
            qs = urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query)
            try:
                found = covers.candidates(int(m.group(1)), qs.get("source", ["files"])[0], qs.get("q", [""])[0])
            except KeyError:
                return self._404()
            except covers.CoverError as e:
                return self.send_json({"error": str(e)}, 400)
            except Exception as e:  # noqa: BLE001 - a source being down is not a server error
                return self.send_json({"candidates": [], "error": str(e) or e.__class__.__name__})
            return self.send_json({"candidates": found})
        if p == "/api/covers/image":
            return self._cover_image()
        if p == "/api/liked/tracks":
            return self.send_json(userdata.liked_tracks())
        if p == "/api/playlists":
            track = self._query("track")
            return self.send_json(playlists.listing(self._query("deleted") == "1", int(track) if re.fullmatch(r"[0-9]{1,12}", track) else None), tagged=True)
        if p.startswith("/api/playlists/"):
            try:
                return self.send_json(playlists.get(p.removeprefix("/api/playlists/")), tagged=True)
            except KeyError:
                return self._404()
        if p == "/api/podcasts" or p.startswith("/api/podcasts/"):
            return self._podcasts_get(p)
        if p == "/api/library/duplicates":
            return self.send_json(duplicates.find())
        if p == "/api/library/moved":
            return self.send_json(moved.listing())
        if p == "/api/sets/suggestions":
            return self.send_json(albumsets.suggestions())
        if p == "/api/sets/draft":
            ids = [int(x) for x in self._query("albums").split(",") if re.fullmatch(r"[0-9]{1,12}", x)]
            try:
                return self.send_json(albumsets.draft(ids[: albumsets.MAX_DISCS], alone=self._query("alone") == "1"))
            except KeyError:
                return self._404()
            except albumsets.SetError as e:
                return self.send_json({"error": str(e)}, e.status)
        if p == "/api/library/trash":
            return self.send_json({**trash.status(), "local": not trash.through_tunnel(self.headers)})
        if p == "/api/outside":
            return self._only_at_home("who comes in from outside") if self._outside() else self.send_json(self._door_state())
        if p == "/api/discogs":
            return self.send_json(self._discogs_state())
        if p == "/api/update":
            return self.send_json(self._update_state())
        if p == "/api/update/notes":
            return self.send_json(updates.notes())
        if p in ("/api/log", "/api/log/file"):
            return self._server_log(p)
        if p == "/api/backup":
            return self.send_json(self._backup_state())
        if p.startswith("/api/backup/download/"):
            if trash.through_tunnel(self.headers):  # your listening history: only on the local network
                return self.send_json({"error": "backups can only be downloaded from the local network"}, 403)
            try:
                f = backup.local_file(urllib.parse.unquote(p[len("/api/backup/download/") :]))
            except backup.BackupError as e:
                return self.send_json({"error": str(e)}, e.status)
            data = f.read_bytes()
            self.send_response(200)
            self.send_header("Content-Type", "application/zip")
            self.send_header("Content-Disposition", f'attachment; filename="{f.name}"')
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            if self.command != "HEAD":
                self.wfile.write(data)
            return None
        if p == "/api/stats/library":
            return self.send_json(libstats.library_stats())
        if p == "/api/stats/listening":
            q = urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query)
            days, tz = q.get("days", [""])[0], q.get("tz", ["0"])[0]
            tz_minutes = int(tz) if re.fullmatch(r"-?\d{1,4}", tz) and abs(int(tz)) <= 14 * 60 else 0
            return self.send_json(
                listenstats.listening_stats(int(days) if days.isdigit() and int(days) > 0 else None, listenstats.zone_of(q.get("zone", [""])[0], tz_minutes))
            )
        if p == "/api/stats":
            days = urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query).get("days", [""])[0]
            return self.send_json(userdata.stats(int(days) if days.isdigit() and int(days) > 0 else None))
        if p == "/api/search":
            qs = urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query)
            q = qs.get("q", [""])[0]
            return self.send_json({"query": q, "tracks": database.search_tracks(q, tag=qs.get("tag", [""])[0], liked=qs.get("liked") == ["1"])})
        if p == "/api/tracks":
            qs = urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query)
            arg = lambda k, d="": qs.get(k, [d])[0]  # noqa: E731
            num = lambda k, d: int(arg(k)) if arg(k).isdigit() else d  # noqa: E731
            # no sort asked for: the newest first; with a sort, ascending unless desc=1 (as the page sends it)
            desc = arg("desc", "0" if "sort" in qs else "1") == "1"
            return self.send_json(database.list_tracks(arg("sort", "added"), desc, arg("q"), num("offset", 0), num("limit", 200)))
        if p == "/api/profiles":
            return self.send_json({**profiles.answer(), "admin": admins.public(self.headers, self._outside())})
        if p == "/api/catalog":
            return self._send_catalog()
        if p == "/api/settings/podcasts":
            return self.send_json(podcasts.public())
        if p == "/api/settings/jam":
            return self._only_at_home("a jam") if self._outside() else self.send_json(jam.public())
        if p == "/api/jam":
            return self._jam(p, None)
        if p == "/api/settings/small_stream":
            return self.send_json(streamed.public())
        if p == "/api/hello":
            hello.met(self.headers, self.path)
            return self.send_json(hello.answer(not self._outside()))
        if p == "/api/status":
            return self.send_json(self._status())
        if p.startswith("/media/"):
            return self._shared(lambda: self._media(p))
        if p.startswith("/api/files/"):
            asked = urllib.parse.urlparse(self.path).query.split("&")
            return self._shared(lambda: self._stream(p) if "stream=1" in asked else self._file(p, "small=1" in asked))
        if p == "/calibration/clicks.wav":
            return self._send_audio(calibrate.click_file())
        if p.startswith("/devicetest/"):
            return self._test_sound(p)
        if p == "/api/devicetest":
            try:
                return self.send_json(devicetest.status(self._query("udn"), self._query("token")))
            except ValueError as e:
                return self.send_json({"error": str(e)}, 404)
        if p == "/api/calibration":
            try:
                return self.send_json(calibrate.status(self._zone(), self._query("token")))
            except ValueError as e:
                return self.send_json({"error": str(e)}, 404)
        return self._404()

    def _status(self) -> dict:
        return {
            **database.counts(),
            "scan": scanner.state(),
            "regrouped": news.regrouped(),  # albums regrouped (a scan, box sets found in the background), or covers that are others now
            "album_info": metadata.state(),
            "covers": covers.auto_state(),
            "labels": labels.state(),  # how many albums are done, while the labels are looked for
            "box_sets": boxsets.state(),
            "music_dir": str(config.MUSIC_DIR),
            "version": config.VERSION,
            "library": database.library_id(),  # a client sees here that the library is another one (server/hello.py)
            "profiles": profiles.public(),  # open pages hear of a new one, or a new name, here
            "profile": profiles.chosen(profiles.current()),  # who this answer is about
            "admin": admins.public(self.headers, self._outside()),  # whether there is a PIN, and what may be changed from here
            "theme": appearance.theme(),  # the profile's theme (static/wax-design/theme.js applies it)
            "meters": appearance.meters(),  # the look of its meters, when it has two (static/js/meter-faces.js)
            **({} if self._outside() else {"jam": jam.for_page()}),  # home only: whether there can be one, and whether one runs
            "podcasts": podcasts.ready(),  # turned on in Settings > Experimental: the page shows its tab
            "cover_colors": appearance.cover_colors(),  # how much of the cover's colour the player takes (static/js/cover-colors.js)
        }

    def _post(self):
        p = self.path_only()
        try:
            body = self.read_json()
        except BadBody as e:
            return self.send_json({"error": str(e)}, e.status)
        if not self.at_door and access.elsewhere(self.headers):  # while it was on its way, outside got a port of its own
            return self.send_json({"error": "from outside, open Wax Player by the address made for that"}, 403)
        if not admins.anyone(p) and not admins.may(self.headers):
            return self._only_an_admin()
        if browser.is_outside(body.get("udn")):  # somebody's outside: nobody chooses, tests or sets it by name, also not with one queue for all
            return self.send_json({"error": "renderer not found, search again"}, 404)
        if p.startswith("/api/admin/"):
            return self._admin_post(p, body)
        if p.startswith("/api/library/"):
            return self._library_files(p, body)
        if p.startswith("/api/backup/"):
            return self._backup_post(p, body)
        if p in ("/api/outside/reserve", "/api/outside/prove"):
            return self._of_a_device(p, body)
        if p.startswith("/api/outside/"):
            return self._door_post(p, body)
        if p.startswith("/api/discogs/"):
            return self._discogs_post(p, body)
        if p == "/api/update" or p.startswith("/api/update/"):
            return self._update_post(p, body)
        if p == "/api/sets" or p.startswith("/api/sets/"):
            return self._sets_post(p, body)
        if p == "/api/profiles" or p.startswith("/api/profiles/"):
            return self._profiles_post(p, body)
        if p == "/api/playlists" or p.startswith("/api/playlists/"):
            return self._playlists_post(p, body)
        if p.startswith("/api/podcasts/"):
            return self._podcasts_post(p, body)
        if p == "/api/scan":
            covers.request_retry()  # a re-sync asked by the owner also looks again for missing covers
            boxsets.request_retry()  # and for box sets
            scanner.request_scan()
            return self.send_json({"ok": True, "scan": scanner.state()}, 202)
        m = re.fullmatch(r"/api/albums/(\d+)/info/refresh", p)
        if m:
            if not metadata.enrich(int(m.group(1))):
                return self._404()
            discogs.refresh(int(m.group(1)))
            return self.send_json(database.get_album(int(m.group(1))))
        m = re.fullmatch(r"/api/albums/(\d+)/cover(/reset)?", p)
        if m:
            album_id = int(m.group(1))
            try:
                if m.group(2):
                    covers.reset(album_id)
                else:
                    covers.choose(album_id, url=str(body.get("url", "")), digest=str(body.get("digest", "")), source=str(body.get("source", "")))
            except KeyError:
                return self._404()
            except covers.CoverError as e:
                return self.send_json({"error": str(e)}, 400)
            return self.send_json(database.get_album(album_id))
        m = re.fullmatch(r"/api/albums/(\d+)/details", p)
        if m:
            try:
                looking = albumedits.save(int(m.group(1)), body)
            except KeyError:
                return self._404()
            except albumedits.EditError as e:
                return self.send_json({"error": str(e)}, 400)
            return self.send_json({**database.get_album(int(m.group(1))), "looking_up": looking})
        m = re.fullmatch(r"/api/albums/(\d+)/titles(/find)?", p)
        if m:
            album_id = int(m.group(1))
            try:
                if m.group(2):
                    return self.send_json(tracktitles.find(album_id, body.get("title", ""), body.get("artist", "")))
                tracktitles.save(album_id, body)
            except KeyError:
                return self._404()
            except tracktitles.TitlesError as e:
                return self.send_json({"error": str(e), "why": e.why}, 503 if e.why in ("busy", "offline", "off") else 409 if e.why == "old" else 400)
            return self.send_json(database.get_album(album_id))
        m = re.fullmatch(r"/api/albums/(\d+)/tags", p)
        if m:
            try:
                tags = body.get("tags")
                if not isinstance(tags, list):
                    raise ValueError("tags must be a list")
                userdata.set_album_tags(int(m.group(1)), [str(t) for t in tags])
            except KeyError:
                return self._404()
            except ValueError as e:
                return self.send_json({"error": str(e)}, 400)
            return self.send_json(database.get_album(int(m.group(1))))
        if p == "/api/like":
            if body.get("kind") == "episode" and not podcasts.ready():
                return self._no_podcasts()
            try:
                liked = userdata.set_like(str(body.get("kind")), int(body.get("id", 0)), bool(body.get("liked")))
            except KeyError:
                return self._404()
            except (TypeError, ValueError) as e:
                return self.send_json({"error": str(e)}, 400)
            return self.send_json({"kind": body.get("kind"), "id": body.get("id"), "liked": liked})
        if p == "/api/outbox":
            return self._outbox(body)
        if p == "/api/history/limit":
            if self._outside():  # a smaller one takes listens away for good
                return self._only_at_home("the size of the history")
            try:
                return self.send_json(history.set_limit_mb(int(body.get("mb", 0))))
            except (TypeError, ValueError) as e:
                return self.send_json({"error": str(e)}, 400)
        if p == "/api/setup/finish":
            online = body.get("metadata_online")
            return self.send_json(setup.finish(online if isinstance(online, bool) else None))
        if p in ("/api/libraries/add", "/api/libraries/remove"):
            if access.from_outside(self.headers):
                return self._only_at_home()
            try:
                if p.endswith("/add"):
                    libraries.add(str(body.get("path", "")))
                else:
                    libraries.remove(str(body.get("name", "")))
            except libraries.FolderError as e:
                return self.send_json({"error": str(e)}, 400)
            scanner.request_scan()
            return self.send_json({"folders": libraries.status(), "scan": scanner.state()})
        if p == "/api/renderers/search":
            renderers.request_search()
            return self.send_json(self._renderers(), 202)
        if p == "/api/settings/scan_check":
            try:
                scanner.set_check_minutes(int(body.get("minutes", -1)))
            except (TypeError, ValueError) as e:
                return self.send_json({"error": str(e)}, 400)
            return self.send_json({"scan": scanner.state()})
        if p == "/api/settings/podcasts":
            if not isinstance(body.get("on"), bool):
                return self.send_json({"error": "on: true or false"}, 400)
            return self.send_json(player.switch_podcasts(body["on"]))
        if p.startswith("/api/jam/"):
            return self._jam(p, body)
        if p == "/api/settings/jam":
            if self._outside():
                return self._only_at_home("a jam")
            if not isinstance(body.get("on"), bool):
                return self.send_json({"error": "on: true or false"}, 400)
            try:
                return self.send_json(jam.turn_on(body["on"]))
            except ValueError as e:
                return self.send_json({"error": str(e)}, 409)
        if p == "/api/settings/small_stream":
            if not isinstance(body.get("on"), bool):
                return self.send_json({"error": "on: true or false"}, 400)
            streamed.turn_on(body["on"])
            return self.send_json(streamed.public())
        if p == "/api/settings/theme":
            try:
                return self.send_json(appearance.choose(body))
            except ValueError as e:
                return self.send_json({"error": str(e)}, 400)
        if p == "/api/settings/queue_mode":
            try:
                player.set_queue_mode(str(body.get("mode", "")), self._zone().zone_udn())
                return self.send_json({"queue_mode": player.queue_mode(), "queue_auto": player.queue_auto()})
            except ValueError as e:
                return self.send_json({"error": str(e)}, 400)
        try:
            if p == "/api/renderers/select":
                udn = str(body.get("udn", ""))
                now = self._zone() if udn.startswith("browser:") else self._zone_or_none()
                return self.send_json(player.choose(self._client(), now, udn))
            if p == "/api/browser/bye":
                client = str(body.get("client", ""))
                known = browser.CLIENT_RE.fullmatch(client) and self._may_say_bye(client)
                dev = renderers.get(browser.udn_of(client, self._person())) if known else None
                if isinstance(dev, browser.BrowserDevice):
                    dev.bye(str(body.get("tab", "")))
                return self.send_json({"ok": True})
            if p in ("/api/browser/sync", "/api/browser/select"):
                return self.send_json(self._browser(p.endswith("/select"), body))
            if p in ("/api/renderers/max_volume", "/api/renderers/power", "/api/renderers/idle_sleep", "/api/renderers/levelling", "/api/renderers/meters"):
                udn = str(body["udn"])
                if udn.startswith("browser:") and udn != browser.udn_of(self._client() or "-"):
                    return self.send_json({"error": "a browser's settings are its own"}, 403)
            if p == "/api/renderers/max_volume":
                if self._outside():
                    return self._only_at_home("a device's highest volume")
                renderers.set_max_volume(str(body["udn"]), body["max_volume"])
                return self.send_json(self._renderers())
            if p == "/api/renderers/volume_again":
                capabilities.try_volume_again(str(body["udn"]))
                return self.send_json(self._renderers())
            if p == "/api/renderers/power":
                player.set_power(str(body["udn"]), bool(body["on"]))
                return self.send_json(self._renderers())
            m = re.fullmatch(r"/api/devicetest/(start|answer|stop|report|reported|later)", p)
            if m:
                return self._device_test(m.group(1), body)
            if p == "/api/calibration/start":
                return self.send_json(calibrate.start(self._zone()))
            m = re.fullmatch(r"/api/calibration/(tap|finish|save)", p)
            if m:
                pl, token = self._zone(), str(body.get("token", ""))
                if m.group(1) == "tap":
                    return self.send_json(calibrate.tap(pl, token, float(body["at"])))
                if m.group(1) == "finish":
                    return self.send_json(calibrate.finish(pl, token))
                return self.send_json({**calibrate.save(pl, token), "renderers": self._renderers()})
            if p == "/api/renderers/idle_sleep":
                renderers.set_idle_sleep(str(body["udn"]), body["minutes"])
                return self.send_json(self._renderers())
            if p == "/api/renderers/levelling":
                on = bool(body.get("on"))
                levelling.set_enabled(udn, on)
                pl = player.existing_zone(udn)
                if pl and not on:
                    pl.lev.turned_off()  # the listener's own volume back
                if on:
                    loudness.wake()  # measure the library in the background
                return self.send_json(self._renderers())
            if p == "/api/renderers/meters":
                changes = {k: body[k] for k in ("delay_ms", "power_w", "sensitivity") if k in body}
                renderers.set_meter_settings(udn, **changes)
                return self.send_json(self._renderers())
            m = re.fullmatch(r"/api/history/(\d+)/play", p)
            if m:
                return self.send_json(self._zone().play_history(int(m.group(1)), bool(body.get("resume"))))
            if p.startswith("/api/player/"):
                pl, command = self._zone(), p[len("/api/player/") :]
                with pl.times.client(command):
                    # asked by another server for its pages: about our own music only, never passed on
                    told = None if pl.testing or self.headers.get(otherserver.FROM) else pl.tell_other(command, body)
                    try:
                        told = self._player_command(pl, command, body) if told is None else told
                    except (playlists.NotHere, podcasts.NotHere):
                        return self._404()
                    except playlists.PlaylistError as e:
                        raise UpnpError(str(e)) from None
                return self.send_json(told)  # outside: a client that hung up does not make it "not done"
        except UpnpError as e:
            try:
                state = self._zone().state()
            except player.NoPlace:  # the reason alone: a state without a device would be taken for this browser's
                state = {}
            return self.send_json({**state, "error": str(e)}, 409)  # after the state, which has an "error" of its own
        except (TypeError, ValueError, KeyError) as e:
            return self.send_json({"error": f"bad request: {e}"}, 400)
        return self._404()

    # ── the device a request is about (server/player.py zones) ──

    def _query(self, key: str) -> str:
        return urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query).get(key, [""])[0]

    def _outbox(self, body: dict):
        try:
            return self.send_json(outbox.take(body, self._only_for()))
        except outbox.OutboxError as e:
            return self.send_json({"error": str(e)}, e.status)

    def _door_state(self) -> dict:
        from server import door  # it is made of this module

        first = {"on": signin.is_switched_on(), "pin": admins.locked(), "forbidden": config.OUTSIDE_NEVER, "why": signin.why_off()}
        if not first["pin"]:  # everybody at home may read this then: nobody's address, and nothing of Google's
            return first
        inside = {**signin.public(), **invitation.public()}
        invitation.mark_idle(inside["browsers"] + inside["devices"])
        return {
            **inside,
            **first,
            "open": door.is_open(),
            "port": config.OUTSIDE_PORT,
            "home_port": config.HTTP_PORT,
            "check": self._door_check(),
            "client": hello.has_met(),
        }

    def _door_check(self) -> dict | None:
        """Where the address was seen to lead, for as long as it is this one and the port is open."""
        found = dict(outsidecheck.last)
        return found if signin.is_on() and found.get("host") == signin.host() else None

    def _of_a_device(self, p: str, body: dict):
        """A device takes its invitation at home, by hashes, to redeem it outside later; or it asks whether this is its server (server/invitation.py)."""
        if self._outside():
            return self.send_json({"error": "from outside, a device comes in by the address made for that"}, 403)
        try:
            if p.endswith("/prove"):
                said = invitation.prove(body.get("device"), body.get("random"), body.get("at"), self.connection.getsockname(), self.client_address[0])
            else:
                mine = body.get("invitation"), body.get("key"), body.get("device")
                said = invitation.take_typed(body["code"], *mine) if "code" in body else invitation.reserve(*mine)
            status, more = 200, {}
        except invitation.Refused as e:
            said, status, more = {"error": e.words, "why": e.why, **e.more}, e.status, {"X-Wax-Why": e.why}
        return self.send_json(said, status, headers=more)

    def _door_post(self, p: str, body: dict):
        """The port for outside and who comes in there (server/signin.py): an admin's, at home only."""
        from server import door

        if self._outside():
            return self._only_at_home("who comes in from outside")
        if not admins.locked() and (p != "/api/outside/switch" or body.get("on") is True):  # closing it always works
            return self.send_json({"error": signin.PIN_FIRST}, 409)
        try:
            if p == "/api/outside/address":
                signin.set_address(body.get("host"), but=lambda name: access.own_door and access.opened_by(self.headers, name))
            elif p == "/api/outside/client":
                signin.set_client(body.get("client_id"), body.get("client_secret"))
            elif p == "/api/outside/switch":
                if body.get("on") is True and (name := access.left_out(self.headers, signin.host())):  # else this page is shut out by its own switch
                    if name == signin.host():
                        raise signin.SetupError(
                            f"{name} still leads to the port for home: send it to port {config.OUTSIDE_PORT}, and open this page by the server's IP address"
                        )
                    raise signin.SetupError(
                        f"this page will not open by {name} any more: add that name to ALLOWED_HOSTS, or open the page by the server's IP address"
                    )
                signin.switch(body.get("on") is True)
            elif p == "/api/outside/check":
                if not signin.is_on():
                    raise signin.SetupError("turn it on first: then this server can see where the address leads")
                outsidecheck.look(signin.host())
            elif p == "/api/outside/people":
                signin.put_person(body.get("address"), body.get("profile"))
            elif p == "/api/outside/people/remove":
                signin.remove_person(body.get("address"))
                invitation.leave_person(body.get("address"))  # not when they are on the list still: "signed out" would not be true
            elif p == "/api/outside/browsers/remove" and body.get("all") is True:
                try:  # in this order: whoever is signed in can let a device in until the last moment
                    signin.remove_browsers()
                finally:
                    letin.end()
                    invitation.remove_all()
            elif p == "/api/outside/browsers/remove":
                try:
                    signin.remove_browser(body.get("id"))
                finally:
                    letin.end(str(body.get("id") or "-"))
            elif p == "/api/outside/idle/remove":
                invitation.remove_idle(body.get("ids"))
            elif p == "/api/outside/invite" and "take_back" in body:
                invitation.end(str(body["take_back"]) or "-")
            elif p == "/api/outside/invite":
                if signin.is_on() and not door.is_open():
                    raise signin.SetupError("the port for outside is not open: a device could not come in")
                return self.send_json(invitation.invite(body.get("profile"), self.headers), headers={"Cache-Control": "no-store"})
            elif p == "/api/outside/device":
                if body.get("remove_all") is True:
                    letin.end()
                    invitation.remove_all()
                elif body.get("remove") is True:
                    invitation.remove(body.get("id"))
                else:
                    invitation.change(body.get("id"), body.get("profile"), body.get("name"), body.get("seen") is True)
            else:
                return self._404()
        except (signin.SetupError, outsidecheck.Busy) as e:
            return self.send_json({"error": str(e)}, 400)
        except OSError as e:
            print(f"  outside: it could not be written down ({e})")
            return self.send_json({"error": "it could not be written down: is the disk full, or the data folder away?"}, 500)
        door.follow()
        return self.send_json(self._door_state())

    def _discogs_state(self) -> dict:
        return {**discogs.state(), "local": not trash.through_tunnel(self.headers)}

    def _discogs_post(self, p: str, body: dict):
        """The Discogs token (server/discogs.py), from the LAN only."""
        if trash.through_tunnel(self.headers):
            return self.send_json({"error": "the Discogs token can only be changed from the local network"}, 403)
        try:
            if p == "/api/discogs/token":
                discogs.set_token(str(body.get("token", "")))
                return self.send_json(self._discogs_state())
            if p == "/api/discogs/forget":
                discogs.forget_token()
                return self.send_json(self._discogs_state())
        except discogs.DiscogsError as e:
            return self.send_json({"error": str(e)}, e.status)
        except ValueError as e:
            return self.send_json({"error": str(e)}, 400)
        return self._404()

    def _sets_post(self, p: str, body: dict):
        """Albums the owner groups into one (server/albumsets.py). Nothing on disk changes: the owner's data only."""
        try:
            if p in ("/api/sets/refuse", "/api/sets/allow"):
                albumsets.refuse(str(body.get("place", "")), undo=p.endswith("/allow"))
                return self.send_json({"ok": True})
            m = re.fullmatch(r"/api/sets(?:/([0-9a-f]{32})(/ungroup|/restore)?)?", p)
            if not m:
                return self._404()
            if m.group(2) == "/ungroup":
                return self.send_json({"albums": albumsets.ungroup(m.group(1)), "set": m.group(1)})
            album_id = albumsets.restore(m.group(1)) if m.group(2) else albumsets.save(body, m.group(1) or "")
        except albumsets.SetError as e:
            return self.send_json({"error": str(e)}, e.status)
        return self.send_json({"album": album_id})

    def _playlists_post(self, p: str, body: dict):
        m = re.fullmatch(rf"/api/playlists(?:/({playlists.ID_RE.pattern})/({'|'.join(playlists.CHANGES)}))?", p)
        if not m:
            return self._404()
        try:
            return self.send_json(playlists.change(m.group(1), m.group(2), body) if m.group(1) else playlists.create(body))
        except KeyError:
            return self._404()
        except playlists.PlaylistError as e:
            return self.send_json({"error": str(e)}, e.status)

    def _jam(self, p: str, body: dict | None):
        """What whoever is at home does with a jam (server/jam.py). The code for guests is in the answers: never outside."""
        if self._outside():
            return self._only_at_home("a jam")
        try:
            if not jam.ready():
                raise jam.Refused("off")
            what = p.removeprefix("/api/jam").removeprefix("/")
            if body is None:
                return self.send_json(jam.state())
            if what == "start":
                return self.send_json(jam.start(self._zone(), body.get("name") or ""))
            if what == "name":
                return self.send_json(jam.rename(body.get("name")))
            if what == "code":
                return self.send_json(jam.new_code())
            if what == "close":
                return self.send_json(jam.close())
            if what == "end":
                jam.end()
                return self.send_json(jam.state())
            if what == "skip" and isinstance(body.get("on"), bool):
                return self.send_json(jam.let_skip(body["on"]))
            if what == "away" and type(body.get("guest")) is int:
                return self.send_json(jam.send_away(body["guest"]))
            raise jam.Refused("asked")
        except jam.Refused as e:
            return self.send_json({"error": e.words, "why": e.why}, e.status)

    def _no_podcasts(self):
        return self.send_json({"error": "Podcasts are turned off (Settings > Experimental)"}, 404)

    def _podcasts_get(self, p: str):
        m = re.fullmatch(r"/api/podcasts(?:/(?:(liked)|(episodes/)?([0-9]{1,15})))?", p)
        if not m:
            return self._404()
        if not podcasts.ready():
            return self._no_podcasts()
        asked = self._query("start")
        start = int(asked) if re.fullmatch(r"[0-9]{1,6}", asked) else 0
        try:
            liked, one, n = m.groups()
            if liked:
                return self.send_json(podcasts.liked(start), tagged=True)
            if not n:
                return self.send_json(podcasts.listing(), tagged=True)
            if one:
                return self.send_json(podcasts.episode(int(n)), tagged=True)
            return self.send_json(podcasts.get(int(n), start, self._query("new") == "1", self.at_door), tagged=True)
        except podcasts.NotHere:
            return self._404()

    def _podcasts_post(self, p: str, body: dict):
        if p == "/api/podcasts/bookmark":
            return self._bookmark(body)
        m = re.fullmatch(r"/api/podcasts/(?:(look|add|check)|([0-9]{1,15})/(remove|restore)|episodes/([0-9]{1,15}))", p)
        if not m:
            return self._404()
        if not podcasts.ready():
            return self._no_podcasts()
        what, n, change, episode = m.groups()
        try:
            if what == "check":
                return self.send_json(podcasts.check())
            if what:
                return self.send_json(podcasts.look(body.get("link")) if what == "look" else podcasts.add(body.get("found")))
            if change:
                return self.send_json(podcasts.remove(int(n)) if change == "remove" else podcasts.restore(int(n)))
            return self.send_json(podcasts.mark(int(episode), body.get("played")))
        except podcasts.NotHere:
            return self._404()
        except podcasts.PodcastError as e:
            return self.send_json({"error": str(e)}, e.status)

    def _bookmark(self, body: dict):
        try:
            if body.get("gone") is True:  # always works, also when podcasts are switched off
                return self.send_json(podcastmarks.take_away(body.get("id")))
            if not podcasts.ready():
                return self._no_podcasts()
            return self.send_json(podcastmarks.change(body))
        except podcasts.NotHere:
            return self._404()
        except podcasts.PodcastError as e:
            return self.send_json({"error": str(e)}, e.status)

    def _profiles_post(self, p: str, body: dict):
        """The people who listen (server/profiles.py): one more, their order, another name or colour, one made by mistake taken away."""
        made = None
        try:
            m = re.fullmatch(r"/api/profiles(?:/([a-z0-9]{1,64})(/remove)?)?", p)
            if not m:
                return self._404()
            if m.group(1) == "order" and not m.group(2):  # no id: those are "main" and hexadecimal
                profiles.order(body.get("ids"))
            elif not m.group(1):
                made = profiles.add(body.get("name"), body.get("color"), body.get("admin", False))
            elif not m.group(2):
                profiles.change(m.group(1), body)
            elif access.from_outside(self.headers):
                return self._only_at_home()
            else:
                profiles.remove(m.group(1))
        except profiles.ProfileError as e:
            return self.send_json({"error": str(e)}, e.status)
        return self.send_json({**profiles.answer(), "admin": admins.public(self.headers, self._outside()), **({"made": made} if made else {})})

    def _admin_post(self, p: str, body: dict):
        """The admins' PIN (server/admins.py): typed on this device, forgotten here, set, changed or removed."""
        token = ""
        try:
            if p == "/api/admin/unlock":
                token = admins.unlock(body.get("pin"), self._outside())
            elif p == "/api/admin/lock":
                admins.forget(self.headers)
            elif access.from_outside(self.headers):
                return self.send_json({"error": "the PIN can only be changed from the local network"}, 403)
            elif body.get("pin") == "":
                admins.remove_pin(body.get("current"))
            else:
                token = admins.set_pin(body.get("pin"), body.get("current"))
        except admins.AdminError as e:
            return self.send_json({"error": str(e), "wait": e.wait}, e.status, headers={"Retry-After": str(e.wait)} if e.wait else None)
        may = not admins.locked() or (bool(token) and profiles.is_admin(profiles.current()))
        state = admins.state(bool(token), may, self._outside())
        if body.get("token"):
            return self.send_json({"admin": state, "token": token})
        return self.send_json({"admin": state}, headers={"Set-Cookie": admins.cookie(token)})

    def _backup_state(self) -> dict:
        at_home = not self._outside()
        drive, drive_error = backup.list_drive() if at_home else ([], "")
        settings, status = backup.settings(), backup.status()
        if not at_home:  # no folder, also not in an error's words
            settings["dir"] = ""
            status = {k: "it failed: see it at home" if v and k.endswith("error") else v for k, v in status.items() if k != "last_name"}
        return {
            "settings": settings,
            "folder": str(backup.local_dir()) if at_home else "",
            "status": status,
            "backups": backup.list_local() if at_home else [],
            "drive": {**gdrive.state(at_home), "backups": drive, "error": drive_error},
            "keep_choices": list(backup.KEEP_CHOICES),
            "local": at_home,
        }

    def _update_state(self) -> dict:
        s = updates.public()
        return {
            **s,
            "auto": autoupdate.public(s, updates.latest_about()),
            "local": not trash.through_tunnel(self.headers),
            **({"by_debug": True} if debugmcp.brought(s["result"]) else {}),
        }

    def _update_post(self, p: str, body: dict):
        """New versions (server/updates.py): the switch, Check now; an update and going back are LAN only."""
        try:
            if p == "/api/update/settings":
                updates.set_switch(bool(body.get("check")))
                return self.send_json(self._update_state())
            if p == "/api/update/check":
                if body.get("opened"):
                    updates.settings_opened()
                else:
                    updates.check_now()
                return self.send_json(self._update_state())
            if p in ("/api/update", "/api/update/back", "/api/update/auto", "/api/update/auto/not"):
                if trash.through_tunnel(self.headers):
                    return self.send_json({"error": "updates can only be asked for from the local network"}, 403)
                if p == "/api/update/auto":
                    autoupdate.save(on=body.get("on"), at=body.get("time"))
                    return self.send_json(self._update_state())
                if p == "/api/update/auto/not":
                    autoupdate.leave(str(body.get("version", "")))
                    return self.send_json(self._update_state())
                ask = updates.request_update if p == "/api/update" else updates.request_back
                ask(str(body.get("version", "")), str(body.get("confirm", "")))
                return self.send_json(self._update_state())
        except updates.UpdateError as e:
            return self.send_json({"error": str(e)}, e.status)
        return self._404()

    def _backup_post(self, p: str, body: dict):
        """Backups (server/backup.py): settings, now, restore; from the LAN only (they write folders, read the history)."""
        if trash.through_tunnel(self.headers):
            return self.send_json({"error": "backups can only be changed from the local network"}, 403)
        try:
            if p == "/api/backup/settings":
                keys = ("local_on", "dir", "keep", "time", "include_library", "drive_on", "drive_keep")
                backup.save_settings(**{k: body[k] for k in keys if k in body})
                return self.send_json(self._backup_state())
            if p == "/api/backup/now":
                backup.run("now")
                return self.send_json(self._backup_state())
            if p == "/api/backup/link":
                name = backup.local_file(str(body.get("name", ""))).name
                return self.send_json({"link": admins.link(f"/api/backup/download/{urllib.parse.quote(name)}")})
            if p == "/api/backup/restore":
                if str(body.get("confirm", "")).strip() != backup.RESTORE_WORD:
                    return self.send_json({"error": f"type {backup.RESTORE_WORD} to restore"}, 400)
                if body.get("where") == "drive":
                    return self.send_json(backup.restore_drive(str(body.get("id", ""))))
                return self.send_json(backup.restore(backup.local_file(str(body.get("name", "")))))
            if p == "/api/backup/drive/client":
                gdrive.set_client(str(body.get("client_id", "")), str(body.get("client_secret", "")))
                return self.send_json(self._backup_state())
            if p == "/api/backup/drive/connect":
                gdrive.start_connect()
                return self.send_json(self._backup_state())
            if p == "/api/backup/drive/disconnect":
                gdrive.disconnect()
                backup.save_settings(drive_on=False)
                return self.send_json(self._backup_state())
        except backup.BackupError as e:
            return self.send_json({"error": str(e)}, e.status)
        except gdrive.DriveError as e:
            return self.send_json({"error": str(e)}, e.status)
        except (TypeError, ValueError) as e:
            return self.send_json({"error": str(e)}, 400)
        return self._404()

    def _library_files(self, p: str, body: dict):
        """Removing duplicate copies (server/trash.py): moved to a trash folder, emptied on its own; LAN only."""
        try:
            if p in ("/api/library/remove/plan", "/api/library/remove"):
                album_id, keep_id = int(body.get("album_id", 0)), int(body.get("keep_id", 0))
                if p.endswith("/plan"):
                    if trash.through_tunnel(self.headers):
                        raise trash.RemoveError("files can only be removed from the local network", 403)
                    return self.send_json(trash.public(trash.plan(album_id, keep_id)))
                return self.send_json(trash.remove(album_id, keep_id, str(body.get("confirm", "")), self.headers))
            if p in ("/api/library/remove/batch/plan", "/api/library/remove/batch"):
                items = body.get("items")
                if not isinstance(items, list) or not all(isinstance(i, dict) for i in items):
                    raise trash.RemoveError("items: a list of {album_id, keep_id}", 400)
                if p.endswith("/plan"):
                    if trash.through_tunnel(self.headers):
                        raise trash.RemoveError("files can only be removed from the local network", 403)
                    return self.send_json(trash.summary(trash.plan_many(items)))
                return self.send_json(trash.remove_many(items, str(body.get("confirm", "")), self.headers))
            if p == "/api/library/trash/empty":
                return self.send_json(trash.empty(str(body.get("confirm", "")), self.headers))
        except trash.RemoveError as e:
            return self.send_json({"error": str(e)}, e.status)
        except (TypeError, ValueError):
            return self.send_json({"error": "album_id and keep_id are numbers"}, 400)
        return self._404()

    def _profile(self) -> str:
        return profiles.chosen((self.headers.get("X-Wax-Profile") or self._query("profile"))[:64])

    def _client(self) -> str:
        client = self.headers.get("X-Wax-Client") or self._query("client")
        return client if browser.CLIENT_RE.fullmatch(client or "") else ""

    def _person(self) -> str:
        """Who signed in; "" at home, where nobody does."""
        return ""

    def _only_for(self) -> str:
        """The one profile that may be written for; "" at home: any."""
        return ""

    def _may_say_bye(self, client: str) -> bool:
        return True

    def _place(self, client: str) -> player.Player | None:
        """The player of this browser. None: there is no room for it."""
        return player.browser_zone(browser.udn_of(client), self._outside())

    def _play_here(self, client: str, dev) -> dict:
        return player.choose(client, self._zone(), dev.udn)

    def _zone(self) -> player.Player:
        return player.zone_for(self._client(), (self.headers.get("X-Wax-Zone") or self._query("zone"))[:200], self._outside())

    def _events(self):
        """What plays, sent until the client hangs up (server/events.py)."""
        outside = self._outside()
        if outside and not _events_outside.enter():
            return self.send_json({"error": "too many clients listen already"}, 503)
        try:
            self._listen()
        finally:
            if outside:
                _events_outside.leave()

    def _zone_or_none(self) -> player.Player:
        """As _zone, but a browser without a place gets the player without a device: it can still see the devices and choose one."""
        try:
            return self._zone()
        except player.NoPlace:
            return player.zone("")

    def _listen(self):
        self._zone()  # one without a place is told so, before the answer begins
        if not events.enter():
            return self.send_json({"error": "too many clients listen already"}, 503)
        try:
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream; charset=utf-8")
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Accel-Buffering", "no")  # a proxy in front must not keep them
            self.end_headers()
            if self.command == "HEAD":
                return
            self.close_connection = True
            self.connection.settimeout(20)  # a client that left without a word: its thread does not wait for it
            # the device is looked up each time: another may be chosen meanwhile
            events.stream(self._glance, self.wfile.write, events.seconds(self._query("every")))
        except OSError:
            pass  # gone
        finally:
            events.leave()

    def _glance(self) -> dict:
        if not self.at_door and access.elsewhere(self.headers):  # since it began, outside has a port of its own
            raise player.NoPlace("closed")
        return self._zone().glance() | news.now()

    def _renderers(self) -> dict:
        client = self._client()
        own = browser.udn_of(client) if client else ""
        out = renderers.status(self._zone_or_none().zone_udn(), own, player.queue_mode(), player.queue_auto())
        devices = {d.udn: d for d in (renderers.get(r["udn"]) for r in out["renderers"]) if d}
        powers = player.powers(list(devices.values()))
        capabilities.look_soon(list(devices.values()))
        at_home = not access.from_outside(self.headers) and admins.may(self.headers)  # a device is tested from there only, by an admin
        for r in out["renderers"]:
            r["capabilities"] = capabilities.of(devices[r["udn"]]) if r["udn"] in devices else {}
            r["tested"] = devicetest.last(r["udn"])  # what a test here found
            r["certified"] = certified.of(devices[r["udn"]]) if r["udn"] in devices else None  # its model (server/certified.py)
            r["ask_test"] = r["udn"] in devices and not r.get("rooms") and at_home and certified.ask(devices[r["udn"]])
            r["power"] = powers.get(r["udn"], "")
            pl = player.existing_zone(r["udn"])
            r["playing"] = bool(pl and pl._busy())  # something would stop: the page asks before it puts the device to sleep
        return out

    def _browser(self, select: bool, body: dict) -> dict:
        """Playing in this browser: the page's sync (what it plays, what it should play), or choosing it as the device."""
        report = body.get("report") if isinstance(body.get("report"), dict) else {}
        client = str(body.get("client", ""))
        if not browser.CLIENT_RE.fullmatch(client):
            raise ValueError("bad browser id")
        pl = self._place(client)
        if pl is None:  # its player follows it (and gets back its queue after a restart)
            full = "too many browsers are playing: close Wax Player in one of them, or choose another device"
            raise player.NoPlace(full) if self._outside() else UpnpError(full)
        dev = browser.register(client, str(body.get("name", "")), str(body.get("kind", "")), self._person())
        tab = str(body.get("tab", ""))[:64]
        if not select:
            pl.goes_on(dev, tab, report)
        desired = dev.sync(tab, report, claim=select)
        if select:
            return self._play_here(client, dev)
        pl.follow()  # its device from now on, not at the player's next step: a Play may come right after this answer
        if self._outside() and streamed.ready():  # the page may ask for its lossless tracks compressed
            desired["compressed"] = True
        return desired

    def _test_sound(self, p: str):
        f = testsounds.served(p[len("/devicetest/") :])
        return self._send_audio(f) if f else self._404()

    def _device_test(self, cmd: str, body: dict):
        if access.from_outside(self.headers):
            return self.send_json({"error": "a device can only be tested from the local network"}, 403)
        udn, token = str(body["udn"]), str(body.get("token", ""))
        try:
            if cmd == "start":
                return self.send_json(devicetest.start(udn, str(body.get("step", ""))))
            if cmd == "answer":
                return self.send_json(devicetest.answer(udn, token, str(body["ask"]), str(body["value"])))
            if cmd == "report":
                return self.send_json(devicereport.for_page(udn, str(body.get("firmware", ""))))
            if cmd == "later":  # the picker's offer, closed for good for this device
                certified.close_ask(udn)
                return self.send_json(self._renderers())
            if cmd == "reported":
                devicetest.reported(udn)
                return self.send_json(self._renderers())
            return self.send_json(devicetest.stop(udn, token))
        except UpnpError as e:
            return self.send_json({"error": str(e)}, 409)

    def _from_playlist(self, body: dict, item=None) -> tuple[list[int], int]:
        return playlists.to_play(str(body["playlist"]), item)

    def _player_command(self, pl: player.Player, cmd: str, body: dict) -> dict:
        if pl.testing:
            raise UpnpError("a device test is running: finish or stop it first")
        if cmd == "play" and "episode" in body:
            at = body.get("at")
            if at is not None and not podcastmarks.is_place(at):
                raise ValueError("at")
            return pl.play_episode(body["episode"], body.get("from_start") is True, at)
        if cmd == "play":
            index = int(body.get("index", 0))
            if "playlist" in body:
                item = body.get("item")
                ids, start = self._from_playlist(body, item)
                return pl.play_tracks(ids, None if item is None else start, body.get("shuffle") is True)
            if "album_id" in body:
                track_id = int(body["track_id"]) if "track_id" in body else None
                return pl.play_album(int(body["album_id"]), index, track_id)
            ids, index, missing = podcasts.to_queue(body.get("track_ids", []), index)
            return _with_missing(pl.play_tracks(ids, index), missing)
        simple = {"pause": pl.pause, "resume": pl.resume, "stop": pl.stop, "next": pl.next, "previous": pl.previous}
        if cmd == "next" and body.get("skipped"):
            return pl.next(skipped=True)
        if cmd in simple:
            return simple[cmd]()
        if cmd == "repeat":
            return pl.set_repeat(str(body.get("mode", "")))
        if cmd == "shuffle":
            return pl.set_shuffle(bool(body.get("on")))
        if cmd == "incognito":
            return pl.set_incognito(bool(body.get("on")))
        if cmd == "sleep":
            return pl.set_sleep(float(body["minutes"]) if body.get("minutes") else None, str(body.get("after") or ""))
        if cmd == "seek":
            return pl.seek(float(body.get("position", 0)))
        if cmd == "jump":
            return pl.jump_by(player.jump_seconds(body))
        if cmd == "volume":
            return pl.set_volume(int(body.get("volume", 0)))
        if cmd == "queue/add":
            where = "next" if body.get("where") == "next" else "end"
            if "playlist" in body:
                return pl.add(self._from_playlist(body)[0], where)
            if "album_id" in body:
                return pl.add_album(int(body["album_id"]), where)
            ids, _, missing = podcasts.to_queue(body.get("track_ids", []))
            return _with_missing(pl.add(ids, where), missing)
        if cmd == "queue/remove":
            return pl.remove(int(body.get("pos", -1)), int(body.get("entry") or 0))
        if cmd == "queue/move":
            return pl.move(int(body["pos"]), int(body["to"]), int(body.get("entry") or 0))
        if cmd == "queue/jump":
            return pl.jump(int(body.get("pos", -1)), int(body.get("entry") or 0))
        if cmd == "queue/clear":
            return pl.clear_upcoming()
        raise ValueError(f"unknown command {cmd}")

    def _device_art(self):
        """Cover of what the device plays from another source: fetched by the server, so the browser only ever talks
        to wax-player (the URL comes from the device: a radio logo, a Spotify cover, or our own art). From a device at home, or as all pictures
        from the internet are."""
        url = player.now_art_url(self._zone())
        cached = _art_cache.get(url)
        if cached is None:
            try:
                if ssdp.is_at_home(url):
                    ctype, data = device.picture(url, MAX_ART_BYTES)
                elif not config.METADATA_ONLINE:
                    return self._404()
                else:
                    status, said, data = outward.fetch(url, outward.COVER)
                    ctype = said.get("Content-Type", "") if status == 200 else ""
            except (OSError, ValueError, http.client.HTTPException, outward.Refused):
                return self._404()
            kind = covers.picture_type(data)[0]
            if not ctype.startswith("image/") or not kind or len(data) > MAX_ART_BYTES:
                return self._404()
            cached = (kind, data)
            _art_cache.clear()  # only the current cover is kept
            _art_cache[url] = cached
        return self._send_picture(*cached, "private, max-age=3600")

    def _send_picture(self, ctype: str, data: bytes, cache: str):
        """A picture that came from elsewhere."""
        self.send_response(200)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", cache)
        self.send_header("Content-Security-Policy", "default-src 'none'; sandbox")
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(data)

    def _cover_upload(self, album_id: int):
        """A picture of the owner's as the album's cover: the image is the body of the request."""
        try:
            n = int(self.headers.get("Content-Length", 0))
        except (TypeError, ValueError):
            n = 0
        if n > covers.MAX_IMAGE_BYTES:
            return self.send_json({"error": "the picture is too big: 15 MB at most"}, 413)
        try:
            covers.upload(album_id, self.headers.get("Content-Type", ""), self.rfile.read(n) if n > 0 else b"")
        except KeyError:
            return self._404()
        except covers.CoverError as e:
            return self.send_json({"error": str(e)}, 400)
        return self.send_json(database.get_album(album_id))

    def _cover_image(self):
        """A candidate cover thumbnail, fetched by the server from a known image host (the browser only talks to us)."""
        url = urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query).get("u", [""])[0]
        try:
            ctype, data = covers.fetch_image(url)
        except covers.CoverError:
            return self._404()
        self.send_response(200)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "private, max-age=86400")
        self.send_header("Content-Security-Policy", "default-src 'none'; sandbox")
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(data)

    # ── media ─────────────────────────────────────────────────

    def _shared(self, send):
        """A music file, when not too many are on their way out of the house already."""
        if not self._outside():
            return send()
        if not _files_outside.enter():
            return self._empty(503)
        try:
            return send()
        finally:
            _files_outside.leave()

    def _media(self, p: str):
        began = time.monotonic()
        try:
            return self._music(p)
        finally:
            if not self.at_door:
                debugmcp.note(p[7:].partition(".")[0], self.headers.get("Range", ""), self._status_sent, time.monotonic() - began, self.client_address[0])

    def _music(self, p: str):
        m = re.fullmatch(r"/media/([0-9]{1,18})(\.\w+)?", p)
        if m and podcasts.is_one(int(m.group(1))):
            return self._episode(int(m.group(1)), mine=self.at_door)
        track = database.get_track(int(m.group(1))) if m else None
        f = libraries.resolve(track["path"]) if track else None
        if not f:
            return self._404()
        return self._send_audio(f, float(track.get("duration") or 0), track_id=int(track["id"]))

    def _episode(self, number: int, mine: bool):
        """An episode of a podcast, passed on from its publisher (server/podcastrelay.py). No program ever makes something of it."""
        try:
            address = podcasts.address(number, mine)
            for anew in (False, True):
                f = podcastrelay.file(number, address, anew)
                tag = f'"{f.version}"'
                wanted = self.headers.get("If-Match")
                status, start, end = self._part(tag, f.size, wanted is None or files.names(wanted, tag))
                if status not in (200, 206) or self.command == "HEAD":
                    return self._episode_head(f, tag, status, start, end)
                try:
                    reader = podcastrelay.Reader(f, start, end, self._outside())
                    if not podcasts.ready():  # turned off meanwhile: end_all may not have seen this one
                        reader.close()
                        raise podcasts.NotHere
                    break
                except podcastrelay.Changed:
                    continue
            else:
                return self._empty(502)
        except podcasts.NotHere:
            return self._404()
        except podcastrelay.Failed as e:
            return self._empty(e.status)
        with reader:
            self._episode_head(f, tag, status, start, end)
            for piece in reader.pieces():
                self.wfile.write(piece)
        if reader.at <= end:
            self.close_connection = True  # cut short, as a lost connection: the client asks for the rest

    def _episode_head(self, f, tag: str, status: int, start: int, end: int) -> None:
        self.send_response(status)
        self.send_header("ETag", tag)
        self.send_header("Cache-Control", "private, no-store")
        self.send_header("Accept-Ranges", "bytes")
        if status != 304:
            self.send_header("Content-Length", str(end - start + 1 if status in (200, 206) else 0))
        if status == 206:
            self.send_header("Content-Range", f"bytes {start}-{end}/{f.size}")
        elif status == 416:
            self.send_header("Content-Range", f"bytes */{f.size}")
        if status in (200, 206):
            self.send_header("Content-Type", f.kind)
            self.send_header("Content-Security-Policy", "default-src 'none'; sandbox")
            self.send_header("contentFeatures.dlna.org", didl.dlna_features(by_time=False))
            self.send_header("transferMode.dlna.org", "Streaming")
        self.end_headers()

    def _empty(self, status: int):
        self.send_response(status)
        self.send_header("Content-Length", "0")
        if status == 503:
            self.send_header("Retry-After", "5")
        self.end_headers()

    def _part(self, tag: str, size: int, same: bool) -> tuple[int, int, int]:
        """What is answered to a request for a file of this version: the status, the first and the last byte. `same`: its If-Match names it."""
        if not same:
            return 412, 0, size - 1
        if files.has(self.headers.get("If-None-Match", ""), tag):
            return 304, 0, size - 1
        if self.headers.get("If-Range", tag).strip() == tag:
            try:
                found = files.part(self.headers.get("Range", ""), size)
            except ValueError:
                return 416, 0, size - 1
            if found:
                return 206, *found
        return 200, 0, size - 1

    def _still_there(self) -> None:
        """Asked while there is nothing to send. ConnectionError: they hung up, or are not signed in any more."""
        self.wfile.write(b"")  # which looks whether they are (server/door.py)
        if not hasattr(select, "poll"):  # Windows: it shows with the next bytes
            return
        look = select.poll()
        look.register(self.connection, select.POLLIN)
        if look.poll(0) and not self.connection.recv(1, socket.MSG_PEEK):
            raise ConnectionResetError("they hung up")

    def _stream(self, p: str):
        """A track made smaller while it plays (server/streamed.py). Its size is known before, so it is answered as a file. Kept by nobody on the way."""
        asked = re.fullmatch(r"/api/files/([0-9]{1,18})(?:\.\w+)?", p)
        if asked and podcasts.is_one(int(asked.group(1))):
            return self._empty(410)

        def said(status: int, length: int = 0, **more):
            self.send_response(status)
            self.send_header("Cache-Control", "private, no-store")
            if status != 304:
                self.send_header("Content-Length", str(length))
            for name, value in more.items():
                self.send_header(name.replace("_", "-"), value)
            self.end_headers()

        m = re.fullmatch(r"/api/files/([0-9]{1,18})(\.\w+)?", p)
        track = database.get_track(int(m.group(1))) if m else None
        f = libraries.resolve(track["path"]) if track else None
        if not f:
            return said(404)
        try:
            copy = streamed.Copy(track, f)
        except FileNotFoundError:
            return said(404)
        except OSError:
            return said(503, Retry_After="5")
        except streamed.No:
            return said(410)
        tag, wanted = f'"{copy.version}"', self.headers.get("If-Match")
        status, start, end = self._part(tag, copy.size, wanted is None or files.names(wanted, tag) or files.names(wanted, f'"{copy.of}"'))
        about = {"ETag": tag, "Accept_Ranges": "bytes"}
        if status == 416:
            about["Content_Range"] = f"bytes */{copy.size}"
        if status not in (200, 206):
            return said(status, **about)
        about["Content_Type"] = streamed.streamformat.KIND
        if status == 206:
            about["Content_Range"] = f"bytes {start}-{end}/{copy.size}"
        if self.command == "HEAD":  # nothing is made for it
            return said(status, end - start + 1, **about)
        try:
            reader = streamed.Reader(copy, self._person(), self._outside(), start, end)
        except streamed.No:
            return said(410)
        except (streamed.NotNow, OSError):
            return said(503, Retry_After="5")
        with reader:
            if reader.job:
                waveform.soon(f, track["duration"], self._outside())  # whoever plays it asks for its outline too
            said(status, end - start + 1, **about)
            for piece in reader.pieces(self._still_there):
                self.wfile.write(piece)
        if reader.at <= end:
            self.close_connection = True  # cut short, as a lost connection: the client asks for the rest

    def _file(self, p: str, small: bool = False):
        """A music file for a client, never two versions of it in one answer (server/files.py), or the smaller copy of it."""
        m = re.fullmatch(r"/api/files/([0-9]{1,18})(\.\w+)?", p)
        if m and podcasts.is_one(int(m.group(1))):  # there is no smaller copy of one: 410, as for a track without
            return self._empty(410) if small else self._episode(int(m.group(1)), mine=True)
        track = database.get_track(int(m.group(1))) if m else None
        f = libraries.resolve(track["path"]) if track else None
        if not f:
            return self._404()
        wanted = self.headers.get("If-Match")
        try:
            of = ""  # the file's own version, when a copy of it is sent
            if small:
                now = f.stat()
                of = files.version(now.st_size, now.st_mtime)
                if not smaller.size(track["codec"], track["duration"], now.st_size):
                    return self._empty(410)  # there is no copy: the client then asks for the file as it is. 404: the file is not there now
                if wanted is not None and not files.names(wanted, f'"{of}"'):
                    return self._empty(412)  # before anything is made
                if self.command != "HEAD":
                    waveform.soon(f, track["duration"], self._outside())  # of the file itself, while its copy is made
                f = smaller.get(f, of, track["sample_rate"], self._outside(), self._person())
                if not f:
                    return self._empty(410)
                wanted = None
            fh = f.open("rb")
        except FileNotFoundError:  # it went just now
            return self._404()
        except TimeoutError:
            return self._empty(503)
        except OSError:  # no room for a copy, or a disk that does not answer
            return self._empty(500)
        with fh:
            now = os.fstat(fh.fileno())  # of the file that is sent, also when another one takes its place meanwhile
            size, version = now.st_size, files.version(now.st_size, now.st_mtime)
            tag = f'"{smaller.tag(of, size) if of else version}"'
            status, start, end = self._part(tag, size, wanted is None or files.names(wanted, tag))
            sent = status in (200, 206)
            length = end - start + 1 if sent else 0
            if sent and not of and self.command != "HEAD":
                waveform.soon(f, track["duration"], self._outside())  # whoever plays or keeps it asks for its outline too
            self.send_response(status)
            self.send_header("ETag", tag)
            self.send_header("Cache-Control", "private, no-cache")
            self.send_header("Accept-Ranges", "bytes")
            if status != 304:
                self.send_header("Content-Length", str(length))
            if status == 206:
                self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
            elif status == 416:
                self.send_header("Content-Range", f"bytes */{size}")
            if sent:
                self.send_header("Content-Type", "audio/mp4" if of else AUDIO_MIME.get(f.suffix.lower(), "application/octet-stream"))
            self.end_headers()
            if self.command == "HEAD" or not length:
                return
            fh.seek(start)
            while length > 0:
                chunk = fh.read(min(CHUNK, length))
                then = os.fstat(fh.fileno())  # written over while it is sent: what comes now is of another file
                if not chunk or not of and files.version(then.st_size, then.st_mtime) != version:  # a copy is never written over
                    self.close_connection = True  # cut short, as a lost connection
                    return
                self.wfile.write(chunk)
                length -= len(chunk)

    def _corrected_start(self, f: Path, track_id: int, start: int, duration: float) -> int:
        """A renderer's byte request just after a seek wax-player sent: from the frame of the time asked for when the
        renderer's own pick lands elsewhere (server/seektime.py). Else the request as it is. Only for an open-ended GET
        (bytes=N-): what a renderer sends to play from a seek; a HEAD, a bounded or a tail range is something else."""
        target = seektime.take_hint(track_id) if track_id and start > 0 else None
        if target is None:
            return start
        try:
            landing = seektime.time_of_byte(f, start)
            if landing is None or abs(landing - target) <= seektime.TOLERANCE_SECONDS:
                return start
            exact, at = seektime.byte_at(f, target, duration)
        except (seektime.SeekError, OSError, ValueError):
            return start
        if config.DEBUG_MEDIA:
            print(f"  media seek corrected: bytes {start} ({landing:.1f}s) -> {exact} ({at:.1f}s) for {target:.1f}s", flush=True)
        return exact

    def _send_audio(self, f: Path, duration: float = 0.0, track_id: int = 0):
        """An audio file for a renderer or a page: Range, DLNA headers (a time seek too), HEAD."""
        size = f.stat().st_size
        start, end = 0, size - 1
        partial = False
        time_seek = ""
        if config.DEBUG_MEDIA:
            print(
                f"  media {self.command} {self.path} Range={self.headers.get('Range', '-')}"
                f" TimeSeekRange={self.headers.get('TimeSeekRange.dlna.org', '-')}"
                f" features={self.headers.get('getcontentFeatures.dlna.org', '-')} agent={self.headers.get('User-Agent', '-')[:60]}",
                flush=True,
            )
        tm = _NPT.search(self.headers.get("TimeSeekRange.dlna.org", "")) if config.DLNA_TIME_SEEK else None
        if tm:  # a seek by time: the file's own bytes from the frame that holds that time (server/seektime.py)
            try:
                start, at = seektime.byte_at(f, _npt_seconds(tm.group(1)), duration)
            except (seektime.SeekError, ValueError, OSError) as e:
                print(f"  time seek failed ({f.suffix}): {e.strerror if isinstance(e, OSError) else e}")  # not what plays
                self.send_response(416)
                self.end_headers()
                return
            if start >= size:
                self.send_response(416)
                self.end_headers()
                return
            total = f"{duration:.3f}" if duration else "*"
            time_seek = f"npt={at:.3f}-{total}/{total} bytes={start}-{end}/{size}"
            if config.DEBUG_MEDIA:
                print(f"  media time seek -> {time_seek}", flush=True)
        rng = "" if tm else self.headers.get("Range", "")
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
            if self.command == "GET" and rm.group(1) and not rm.group(2):
                start = self._corrected_start(f, track_id, start, duration)
        length = end - start + 1
        self.send_response(206 if partial else 200)
        self.send_header("Content-Type", AUDIO_MIME.get(f.suffix.lower(), "application/octet-stream"))
        self.send_header("Content-Length", str(length))
        self.send_header("Accept-Ranges", "bytes")
        if partial:
            self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
        if time_seek:
            self.send_header("TimeSeekRange.dlna.org", time_seek)
        self.send_header("contentFeatures.dlna.org", didl.dlna_features(by_time=f.suffix.lower() != ".m4a"))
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
