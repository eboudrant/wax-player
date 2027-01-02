#!/usr/bin/env python3
"""Do two wax-player servers do the same? For the conversion of the Python server to Kotlin.

    python3 server-kotlin/both.py                                   Python against Python: only what changes by itself could differ
    python3 server-kotlin/both.py --two "java -cp x.jar MainKt"     Python against Kotlin
    python3 server-kotlin/both.py --steps playlists --time          one part (and the setup), with times and memory

Each command gets "--music DIR --data DIR --port N --offline" added, runs in the folder above this one, and gets the same settings
in its environment. Both run at once, each with its own copy of the invented music (ffmpeg makes it once, in --work) and its own
data folder. Both run under macOS's sandbox-exec, with a network that ends at this machine; this is tried before they start. On Linux this program itself must
be in such a network (python3 tools/shut.py python3 both.py ...): it looks whether that is so, and starts nothing else.

Every step sends the same request to both and compares status, headers and body. At the end both are stopped, and what they kept is
compared: the tables of the databases, the other files of the data folders, and the lines of their logs.

What may differ is named, each thing by itself (see TIME_KEYS, TIME_COLUMNS, `Server.plain`, `Run.normal_text`, and `secret=` and
`moving=` in the steps):
- the times under named keys and columns; random ids and tokens (learnt from the answer that gives them, and put into that server's next
  requests); the ports; the folder of each run; the Server header after "wax-player ";
- what the server counts by its clock: seconds played, "clock" of /api/player, the statistics' "completion", the wait after wrong PINs,
  the number of a like, how far a scan or a search is right after it was asked for; the size of a backup, which holds times;
- the change numbers of /api/player (compared by when they change), and the page's mark while the port for outside is open;
- the configuration cookie in the search's index (four bytes of one row), only when the two were written by different versions of SQLite;
- the order of the headers and of the log's lines; of the caches named after the path of a music file only which contents are there.

Some parts run only when they are named with --steps, alone or together, as they change what the others expect: `device` (a pretend player on
this machine for each server: what it is told to do is compared too, with its metadata), `jam` (guests at the port for outside, on that player),
`crowd` (several browsers at once, each with its queue) and `episodes` (podcasts with contents, put into the databases: a feed cannot be given here).

Exit code: 0 nothing differs, 1 something differs, 2 the tool could not run.
"""

import argparse
import collections
import concurrent.futures
import contextlib
import email.utils
import fcntl
import gzip
import hashlib
import html
import http.server
import inspect
import io
import itertools
import json
import os
import random
import re
import shlex
import shutil
import signal
import socket
import sqlite3
import statistics
import subprocess
import sys
import tempfile
import threading
import time
import unicodedata
import urllib.parse
import zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
PROJECT = HERE.parent  # the Python server
sys.path.insert(0, str(HERE / "tools"))

import new_features  # noqa: E402
import routes  # noqa: E402

WORK = os.environ.get("BOTH_WORK") or os.path.join(tempfile.gettempdir(), "wax-both")

# Network only to and from this machine. Binding a port sends nothing, so any address may be bound (the server listens on 0.0.0.0).
SANDBOX = """(version 1)
(allow default)
(deny network*)
(allow network-bind (local ip "*:*"))
(allow network-inbound (local ip "localhost:*"))
(allow network-outbound (remote ip "localhost:*"))
"""

# Settings of both servers: everything that would go out or run by itself at a time of its own is off.
SETTINGS = {
    "METADATA_ONLINE": "0",
    "UPDATE_CHECK": "0",
    "WAX_CHECK_LOCK": "1",  # the Kotlin server then says in its log who uses the library's connection without its lock
    "BONJOUR": "0",
    "RENDERER_HOSTS": "",
    "SCAN_INTERVAL_MIN": "0",
    "SCAN_CHECK_MIN": "0",
    "TZ": "UTC",
    "LANG": "en_US.UTF-8",
    "PYTHONDONTWRITEBYTECODE": "1",
}

# JSON keys that hold "now". A number under one of these names is replaced when it falls inside this run, else it is compared.
TIME_KEYS = frozenset(
    """started_at finished_at server_time created changed deleted_at at ended now seen_at played_at started updated since until ends used made waits
    last_seen last_used added expires checked_at last_backup last_run last_success last_try next tested_at liked_at last_played first_played played
    saved_at last_search fetched_at ended_at moved_at last_ok gone_at noted_at chosen_at measured_at began ungrouped comment_at color_at edited_at
    published_at reported_at time mtime modified trashed_at removed_at on_since drive_at local_at date when found_at last_listen""".split()
)
# Columns of the databases that hold "now", by the same rule.
TIME_COLUMNS = TIME_KEYS | frozenset("created_at scanned_at looked_at fetched_at seen last_seen_at ts looked due".split())
# Folders of the data folder whose file names are made from the full path of a music file, which differs between the runs: compared by content.
BY_CONTENT = ("waveform", "meters", "smaller", "streamed")


LINUX = sys.platform == "linux"


def die(message: str) -> None:
    print(f"both.py: {message}", file=sys.stderr)
    sys.exit(2)


# ── the music ────────────────────────────────────────────


def ffmpeg(*args: str) -> None:
    subprocess.run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-y", *args], check=True)


def picture(path: Path, color: str, size: int = 600) -> None:
    ffmpeg("-f", "lavfi", "-i", f"color=c={color}:s={size}x{size}", "-frames:v", "1", str(path))


def sound(path: Path, tags: dict, freq: int, seconds: float = 4, cover: Path | None = None) -> None:
    """One invented track. The codec follows the ending; `.alac.m4a` is Apple Lossless."""
    path.parent.mkdir(parents=True, exist_ok=True)
    args = ["-f", "lavfi", "-i", f"sine=frequency={freq}:sample_rate=44100:duration={seconds}"]
    if cover:
        args += ["-i", str(cover), "-map", "0:a", "-map", "1:v", "-c:v", "copy", "-disposition:v", "attached_pic"]
    codec = {".flac": ["flac"], ".mp3": ["libmp3lame", "-b:a", "128k"], ".wav": ["pcm_s16le"], ".aiff": ["pcm_s16be"], ".m4a": ["aac"]}[path.suffix]
    if path.name.endswith(".alac.m4a"):
        codec = ["alac"]
    args += ["-c:a", *codec, "-ac", "2"]
    for key, value in tags.items():
        args += ["-metadata", f"{key}={value}"]
    if path.suffix == ".m4a" and any(k.startswith("replaygain") for k in tags):
        args += ["-movflags", "use_metadata_tags"]
    ffmpeg(*args, str(path))


def make_music(root: Path) -> None:
    root.mkdir(parents=True)
    red, blue = root.parent / "red.jpg", root.parent / "blue.jpg"
    picture(red, "red")
    picture(blue, "blue")

    def album(folder, ext, artist, title, year, genre, names, cover=None, extra=None, seconds=4.0, start=300):
        for n, name in enumerate(names, 1):
            tags = {"title": name, "artist": artist, "album": title, "date": year, "genre": genre, "track": f"{n}/{len(names)}"}
            if extra:
                tags |= extra(n)
            sound(root / folder / f"{n:02d} {name}{ext}", tags, start + 40 * n, seconds, cover)

    gain = lambda n: {"replaygain_track_gain": f"-{n}.50 dB", "replaygain_track_peak": "0.5", "replaygain_album_gain": "-2.00 dB"}  # noqa: E731
    album(
        "Mira Vale/Lantern Weather",
        ".flac",
        "Mira Vale",
        "Lantern Weather",
        "2019",
        "Folk",
        ["Paper Boats", "Slow Ferry", "Window Light", "Harbour Bell"],
        cover=red,
        extra=gain,
        seconds=8.0,
    )
    album("Oskar Lind/Tin Orchard", ".mp3", "Oskar Lind", "Tin Orchard", "2004", "Jazz", ["Rust Apple", "Low Branch", "Wire Gate"], start=400)
    picture(root / "Oskar Lind/Tin Orchard/folder.jpg", "green")
    album("Copies/Tin Orchard", ".mp3", "Oskar Lind", "Tin Orchard", "2004", "Jazz", ["Rust Apple", "Low Branch", "Wire Gate"], start=400)
    (root / "Copies/Tin Orchard/notes.txt").write_text("a copy\n")
    for disc in (1, 2):
        album(
            f"Nine Kettles/Copper Tides/CD{disc}",
            ".flac",
            "Nine Kettles",
            "Copper Tides",
            "1998",
            "Rock",
            [f"Tide {disc}{x}" for x in "abc"],
            cover=blue,
            extra=lambda n, d=disc: {"disc": f"{d}/2"},
            start=200 + 100 * disc,
        )
    for disc, part in enumerate(("North", "South", "West"), 1):
        album(
            f"Pell Ashby/The Harbour Box/Disc {disc} - {part}",
            ".flac",
            "Pell Ashby",
            f"Harbour {part}",
            "2011",
            "Classical",
            [f"{part} Song", f"{part} Dance"],
            start=250 + 30 * disc,
        )
    for n, (who, name) in enumerate((("Ada Quill", "Green Kite"), ("Bruno Sable", "Salt Road"), ("Cleo Marsh", "Night Tram")), 1):
        tags = {
            "title": name,
            "artist": who,
            "album_artist": "Various Artists",
            "album": "Various Crossings",
            "date": "2015",
            "genre": "Pop",
            "compilation": "1",
            "track": f"{n}/3",
        }
        sound(root / "Compilations/Various Crossings" / f"{n:02d} {name}.mp3", tags, 500 + 30 * n)
    album("Wave Room/Plain Wave", ".wav", "Wave Room", "Plain Wave", "1987", "Ambient", ["First Shore", "Second Shore"], start=220)
    picture(root / "Wave Room/Plain Wave/cover.png", "yellow", 320)
    album("Iris Fenn/Aiff Garden", ".aiff", "Iris Fenn", "Aiff Garden", "2001", "Electronic", ["Moss", "Fern"], cover=red, start=330)
    album("Juno Park/Small Rooms", ".m4a", "Juno Park", "Small Rooms", "2022", "Pop", ["Attic", "Cellar", "Porch"], cover=blue, start=350)
    sound(
        root / "Juno Park/Lossless Single/01 Glass Step.alac.m4a",
        {"title": "Glass Step", "artist": "Juno Park", "album": "Lossless Single", "date": "2023", "track": "1"},
        610,
        5,
    )
    nfc = lambda s: unicodedata.normalize("NFC", s)  # noqa: E731
    nfd = lambda s: unicodedata.normalize("NFD", s)  # noqa: E731
    for form, title, names in ((nfc, "Été Brûlé", ["Crème", "Forêt"]), (nfd, "Déjà Rêvé", ["Noël", "Île"])):
        album(form(f"Élodie Brûlé/{title}"), ".flac", form("Élodie Brûlé"), form(title), "2017", "Chanson", [form(x) for x in names], start=360)
    # no tags at all
    for n in (1, 2):
        sound(root / "Loose Files" / f"{n:02d} untitled take.mp3", {}, 700 + 20 * n)
    sound(root / "lone song.flac", {}, 760)
    # a cue sheet over one file
    sound(root / "Rook and Reed/One Long Side/side.flac", {"artist": "Rook and Reed", "album": "One Long Side", "date": "1975"}, 280, 12)
    (root / "Rook and Reed/One Long Side/side.cue").write_text(
        'PERFORMER "Rook and Reed"\nTITLE "One Long Side"\nFILE "side.flac" WAVE\n'
        + "".join(f'  TRACK {n:02d} AUDIO\n    TITLE "Part {n}"\n    INDEX 01 00:{4 * (n - 1):02d}:00\n' for n in (1, 2, 3))
    )
    (root / "Broken").mkdir()
    (root / "Broken/01 broken.flac").write_bytes(b"fLaC" + random.Random(5).randbytes(3000))
    (root / "Broken/02 empty.mp3").write_bytes(b"")
    (root / "Broken/03 not read.ogg").write_bytes(b"OggS")
    red.unlink()
    blue.unlink()
    # the same dates every time the music is made, each file its own
    for n, path in enumerate(sorted(root.rglob("*"), reverse=True)):
        os.utime(path, (1_700_000_000 + n * 3600, 1_700_000_000 + n * 3600))


def music(work: Path) -> Path:
    """The invented music, made once. A change of the code that makes it makes it again."""
    code = "".join(inspect.getsource(f) for f in (picture, sound, make_music))
    made = work / f"music-{hashlib.sha256(code.encode()).hexdigest()[:10]}"
    if not (made / "done").exists():
        shutil.rmtree(made, ignore_errors=True)
        print("making the music (once) ...")
        make_music(made / "music")
        (made / "done").write_text("")
    return made / "music"


# ── a server ─────────────────────────────────────────────


def free_ports(n: int) -> list[int]:
    found = []
    for port in random.sample(range(20000, 32000), 500):
        if port in (8780, 8782):
            continue
        with socket.socket() as s:
            try:
                s.bind(("0.0.0.0", port))
            except OSError:
                continue
        found.append(port)
        if len(found) == n:
            return found
    die("no free port")


class Player(http.server.ThreadingHTTPServer):
    """A pretend UPnP player. Its time stands still: a step says where it is (`at`), and when its track is over (`finish`)."""

    daemon_threads = True
    TYPES = ("AVTransport", "RenderingControl", "ConnectionManager")
    LOOKS = ("GetPositionInfo", "GetTransportInfo", "GetMediaInfo", "GetVolume", "GetProtocolInfo")  # how often it is asked is a matter of moments

    def __init__(self):
        self.uri = self.next = ""
        self.meta = self.next_meta = ""
        self.state, self.rel, self.volume, self.down, self.refuses = "NO_MEDIA_PRESENT", 0, 20, False, ""
        self.told: list[str] = []
        self.read: list[str] = []
        super().__init__(("127.0.0.1", 0), PlayerAnswers)
        threading.Thread(target=self.serve_forever, args=(0.05,), daemon=True).start()

    def handle_error(self, *_):
        pass  # a server that went away in the middle

    def description(self) -> str:
        services = "".join(
            f"<service><serviceType>urn:schemas-upnp-org:service:{t}:1</serviceType><serviceId>urn:upnp-org:serviceId:{t}</serviceId>"
            f"<SCPDURL>/{t}.xml</SCPDURL><controlURL>/{t}/do</controlURL><eventSubURL>/{t}/events</eventSubURL></service>"
            for t in self.TYPES
        )
        return (
            '<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0"><device><deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>'
            "<friendlyName>Pretend &amp; Söhne</friendlyName><manufacturer>Nobody</manufacturer><modelName>Pretender</modelName>"
            f"<UDN>uuid:00000000-0000-0000-0000-00000000face</UDN><serviceList>{services}</serviceList></device></root>"
        )

    def finish(self) -> None:
        """The track ends: the next one it was given plays on, else silence."""
        self.uri, self.meta, self.next, self.next_meta, self.rel = self.next, self.next_meta, "", "", 0
        if not self.uri:
            self.state = "STOPPED"

    def length(self) -> str:
        return "0:00:04" if self.uri else "0:00:00"

    def answer(self, action: str, args: dict) -> dict | None:
        clock = f"0:{self.rel // 60:02d}:{self.rel % 60:02d}"
        if action == "GetPositionInfo":
            return {"Track": 1, "TrackDuration": self.length(), "TrackMetaData": self.meta, "TrackURI": self.uri, "RelTime": clock, "AbsTime": clock}
        if action == "GetTransportInfo":
            return {"CurrentTransportState": self.state, "CurrentTransportStatus": "OK", "CurrentSpeed": "1"}
        if action == "GetMediaInfo":
            return {"NrTracks": 1, "CurrentURI": self.uri, "CurrentURIMetaData": self.meta, "NextURI": self.next, "NextURIMetaData": self.next_meta}
        if action == "GetVolume":
            return {"CurrentVolume": self.volume}
        if action == "GetProtocolInfo":
            return {"Source": "", "Sink": ",".join(f"http-get:*:{m}:*" for m in ("audio/flac", "audio/mpeg", "audio/wav", "audio/x-aiff", "audio/mp4"))}
        self.told.append(f"{action} {json.dumps(args, ensure_ascii=False)}")
        if action == self.refuses:
            return None
        if action == "SetAVTransportURI":
            self.uri, self.meta, self.next, self.next_meta, self.rel, self.state = args["CurrentURI"], args["CurrentURIMetaData"], "", "", 0, "STOPPED"
            self.fetch(self.uri)
        elif action == "SetNextAVTransportURI":
            self.next, self.next_meta = args["NextURI"], args["NextURIMetaData"]
        elif action in ("Play", "Pause", "Stop"):
            self.state = {"Play": "PLAYING", "Pause": "PAUSED_PLAYBACK", "Stop": "STOPPED"}[action]
        elif action == "Seek":
            h, m, sec = args["Target"].split(":")
            self.rel = int(h) * 3600 + int(m) * 60 + int(float(sec))
        elif action == "SetVolume":
            self.volume = int(args["DesiredVolume"])
        return {}

    def fetch(self, uri: str) -> None:
        """As a player does: a look at the file, and a piece of it."""
        to = urllib.parse.urlsplit(uri)
        if to.hostname != "127.0.0.1" or not to.port:
            self.read.append(f"{uri}: not on this machine")
            return
        for method, more in (("HEAD", ""), ("GET", "Range: bytes=0-999\r\n"), ("GET", "TimeSeekRange.dlna.org: npt=1-\r\n")):
            r = exchange(to.port, f"{method} {to.path} HTTP/1.1\r\nHost: {to.netloc}\r\nUser-Agent: Pretender\r\ngetcontentFeatures.dlna.org: 1\r\n{more}Connection: close\r\n\r\n".encode())
            head, _, body = r.partition(b"\r\n\r\n")
            lines = sorted(x for x in head.decode("latin-1").split("\r\n") if not x.lower().startswith(("date:", "server:", "last-modified:")))
            self.read.append(f"{method} {more.strip()}: {lines} {hashlib.sha1(body).hexdigest()}")


class PlayerAnswers(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    server: Player

    def log_message(self, *_):
        pass

    def say(self, status: int, text: str) -> None:
        body = text.encode()
        self.send_response(status)
        self.send_header("Content-Type", 'text/xml; charset="utf-8"')
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.server.down:
            self.close_connection = True
            return
        if self.path == "/description.xml":
            return self.say(200, self.server.description())
        names = {"AVTransport": ("SetAVTransportURI", "SetNextAVTransportURI", "Play", "Pause", "Stop", "Seek"), "RenderingControl": ("GetVolume", "SetVolume")}
        actions = "".join(f"<action><name>{n}</name></action>" for n in names.get(self.path.strip("/").removesuffix(".xml"), ()))
        self.say(200, f'<scpd xmlns="urn:schemas-upnp-org:service-1-0"><actionList>{actions}</actionList></scpd>')

    def do_POST(self):
        said = self.rfile.read(int(self.headers.get("Content-Length", 0))).decode()
        if self.server.down:
            self.close_connection = True
            return
        service, action = self.headers["SOAPACTION"].strip('"').split("#")
        args = {k: html.unescape(v) for k, v in re.findall(r"<(\w+)(?: [^>]*)?>([^<]*)</\1>", said) if k != action}
        got = self.server.answer(action, args)
        if got is None:
            return self.say(500, '<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><s:Fault><faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring>'
                                 '<detail><UPnPError xmlns="urn:schemas-upnp-org:control-1-0"><errorCode>701</errorCode><errorDescription>Not now</errorDescription></UPnPError></detail></s:Fault></s:Body></s:Envelope>')  # fmt: skip
        inside = "".join(f"<{k}>{html.escape(str(v))}</{k}>" for k, v in got.items())
        self.say(200, f'<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:{action}Response xmlns:u="{service}">{inside}</u:{action}Response></s:Body></s:Envelope>')


class Server:
    def __init__(self, name: str, command: str, work: Path, source: Path, port: int, door: int, with_player: bool = False, online: bool = False):
        self.name, self.port, self.door, self.online = name, port, door, online
        self.root = work / "run" / name  # "one" and "two": paths of the same length, so that lengths of answers agree
        shutil.copytree(source, self.root / "music")
        for sub in ("data", "home", "tmp"):
            (self.root / sub).mkdir()
        self.log = self.root / "said.txt"
        self.vars: dict = {}  # what the next requests need
        self.secrets: dict = {}  # of those, the ones that differ between the servers: replaced by their name
        self.turns: dict = {}  # change numbers of /api/player: number -> how many there were before
        self.asked_again: collections.Counter = collections.Counter()  # lines of the log from requests that only waited
        self.player = Player() if with_player else None
        if self.player:
            at = f"http://127.0.0.1:{self.player.server_address[1]}/description.xml"
            (self.root / "data/settings.json").write_text(json.dumps({"renderer_location": at, "renderer_udn": "uuid:00000000-0000-0000-0000-00000000face"}))
        argv = shlex.split(command)
        argv += ["--music", str(self.root / "music"), "--data", str(self.root / "data"), "--port", str(port), *([] if online else ["--offline"])]
        profile = work / "run" / "local-only.sb"
        profile.write_text(SANDBOX)
        env = {"PATH": os.environ["PATH"], "HOME": str(self.root / "home"), "TMPDIR": str(self.root / "tmp"), "OUTSIDE_PORT": str(door), **SETTINGS}
        if self.player:
            env |= {"RENDERER_FILTER": "", "PUBLIC_HOST": "127.0.0.1"}
        if online:  # it may look for others, and finds nobody: `probe_sandbox` has made sure of that
            env |= {"METADATA_ONLINE": "1"}
        self.how = argv if LINUX else ["/usr/bin/sandbox-exec", "-f", str(profile), *argv], env  # on Linux `probe_sandbox` has looked
        self.start()

    def start(self) -> None:
        with self.log.open("ab") as out:
            self.proc = subprocess.Popen(self.how[0], cwd=PROJECT, env=self.how[1], stdin=subprocess.DEVNULL, stdout=out, stderr=subprocess.STDOUT)
        self.rusage = None

    def stop(self) -> None:
        if self.rusage or self.proc.returncode is not None:
            return
        self.proc.terminate()  # by its own process id
        until = time.monotonic() + 8
        while time.monotonic() < until:
            pid, status, rusage = os.wait4(self.proc.pid, os.WNOHANG)
            if pid:
                self.proc.returncode, self.rusage = os.waitstatus_to_exitcode(status), rusage
                return
            time.sleep(0.02)
        self.proc.kill()
        _, status, self.rusage = os.wait4(self.proc.pid, 0)
        self.proc.returncode = os.waitstatus_to_exitcode(status)
        print(f"{self.name}: did not stop when asked, killed")

    def usage(self) -> tuple[float, float]:
        """Memory (MB) and processor time (s) of the server itself, now; its ffmpeg runs are counted at the end."""
        if LINUX:
            try:
                took = Path(f"/proc/{self.proc.pid}/stat").read_text().rpartition(")")[2].split()
            except OSError:
                return 0.0, 0.0
            return int(took[21]) * os.sysconf("SC_PAGESIZE") / 1048576, (int(took[11]) + int(took[12])) / os.sysconf("SC_CLK_TCK")
        out = subprocess.run(["ps", "-o", "rss=,time=", "-p", str(self.proc.pid)], capture_output=True, text=True).stdout.split()
        if len(out) != 2:
            return 0.0, 0.0
        seconds = 0.0
        for part in out[1].split(":"):
            seconds = seconds * 60 + float(part)
        return int(out[0]) / 1024, seconds

    def plain(self, text: str) -> str:
        """This server's answer without what is its own: its folder, its ports, the ids and tokens it made up."""
        for path in sorted({str(self.root), str(self.root.resolve())}, key=len, reverse=True):
            text = text.replace(path, "<RUN>").replace(urllib.parse.quote(path, safe=""), "<RUN>")
        for name, value in sorted(self.secrets.items(), key=lambda kv: -len(str(kv[1]))):
            text = text.replace(str(value), f"<{name}>")
        for port, name in ((self.port, "port"), (self.door, "door"), *(((self.player.server_address[1], "player"),) if self.player else ())):
            text = re.sub(rf"(:|_|\"(?:port|home_port)\": ){port}(?!\d)", rf"\g<1><{name}>", text)
        return text

    def fill(self, value):
        """{name} in a request becomes what this server gave for that name."""
        if isinstance(value, dict):
            return {self.fill(k): self.fill(v) for k, v in value.items()}
        if isinstance(value, list):
            return [self.fill(v) for v in value]
        if isinstance(value, str):
            if (m := re.fullmatch(r"\{(\w+)\}", value)) and m[1] in self.vars:
                return self.vars[m[1]]
            return re.sub(r"\{(\w+)\}", lambda m: str(self.vars.get(m[1], m[0])), value)
        return value


class Response:
    def __init__(self, raw: bytes, seconds: float, method: str):
        self.raw, self.seconds, self.method = raw, seconds, method
        head, sep, self.sent = raw.partition(b"\r\n\r\n")
        if not sep:
            head, self.sent = b"", raw  # HTTP/0.9, or nothing at all
        lines = head.decode("latin-1").split("\r\n")
        self.first = lines[0]
        m = re.match(r"HTTP/\S+ (\d+)", self.first)
        self.status = int(m[1]) if m else 0
        self.headers = [(k, v.strip()) for k, _, v in (line.partition(":") for line in lines[1:])]
        self.moved = self.size_moves = False
        self.more = None  # a second answer on the same connection, after the end of this one
        length = self.header("Content-Length")
        if length.isdigit() and method != "HEAD" and self.sent[int(length) :].startswith(b"HTTP/"):
            self.sent, rest = self.sent[: int(length)], self.sent[int(length) :]
            self.more = Response(rest, 0.0, method)
        self.body = self.sent
        if self.header("Content-Encoding") == "gzip" and self.sent:
            try:
                self.body = gzip.decompress(self.sent)
            except (OSError, EOFError):
                self.body = b"<not gzip> " + self.sent
        self.asked, self.door = b"", False  # the request, as far as `Run.req` made it
        self.whole = self.body  # `body` loses what is not compared; the answer's name and whether two are the same go by this

    def header(self, name: str) -> str:
        return next((v for k, v in self.headers if k.lower() == name.lower()), "")

    @property
    def json(self):
        try:
            return json.loads(self.body)
        except (ValueError, UnicodeDecodeError):
            return {}


def exchange(port: int, data: bytes, until: bytes = b"", half: bool = False, timeout: float = 8.0) -> bytes:
    """Sends these bytes and reads what comes until the server closes (or `until` came)."""
    got = b""
    with socket.create_connection(("127.0.0.1", port), timeout=timeout) as s:
        try:
            s.sendall(data)
            if half:
                s.shutdown(socket.SHUT_WR)
            while chunk := s.recv(65536):
                got += chunk
                if until and until in got.partition(b"\r\n\r\n")[2]:
                    break
        except TimeoutError:
            got += b"<no end within the time>"
        except OSError:  # reset: what was sent and not read
            pass
    return got


def listens(port: int) -> bool:
    with socket.socket() as s:
        return s.connect_ex(("127.0.0.1", port)) == 0


def at(value, path: str):
    """at(answer, "albums.0.id"); a part "key=value" picks from a list."""
    for part in path.split("."):
        if "=" in part:
            key, _, want = part.partition("=")
            value = next(x for x in value if unicodedata.normalize("NFC", str(x.get(key))) == want)
        elif isinstance(value, list):
            value = value[int(part)]
        else:
            value = value[part]
    return value


# ── comparing ────────────────────────────────────────────


class Run:
    def __init__(self, servers: list[Server], quiet: bool):
        self.a, self.b = servers
        self.servers = servers
        self.quiet = quiet
        self.began = time.time() - 5
        self.steps = 0
        self.differences = 0
        self.routes: set[str] = set()
        self.refused: list[str] = []  # the steps that both refused
        self.times = collections.defaultdict(lambda: ([], []))
        self.section = ""
        self.label = ""
        self.crowded = False  # several asked at once

    def differs(self, where: str, one, two) -> None:
        self.differences += 1
        if self.differences > 60:
            return

        a, b = (x if isinstance(x, str) else repr(x) for x in (one, two))
        skip = max(0, next((i for i, (p, q) in enumerate(zip(a, b, strict=False)) if p != q), 0) - 60)  # long ones: from where they part

        def short(text):
            text = ("..." if skip else "") + text[skip:]
            return text if len(text) <= 150 else text[:150] + "..."

        print(f"DIFF step {self.steps} [{self.section}] {self.label}\n  {where}\n  one: {short(a)}  |  two: {short(b)}")

    def now(self, value) -> bool:
        return isinstance(value, (int, float)) and not isinstance(value, bool) and self.began <= value <= time.time() + 40 * 86400

    def normal_text(self, server: Server, text: str) -> str:
        """`Server.plain`, and the times and change numbers under their names."""
        text = server.plain(text)
        if server.online:  # it looks for words about the albums in the background, and finds nobody: how far it has come is a matter of moments
            text = re.sub(r'"album_info": \{[^{}]*\}', '"album_info": <looked for>', text)
        if self.crowded:  # many at once: the number of a queue's line says who came first. Which is before which in one queue stays
            lists = [[int(n) for n in re.findall(r"\d+", m[1])] for m in re.finditer(r'"entries": \[([\d, \n]*)\]', text)]
            found = sorted({int(m[1]) for m in re.finditer(r'"entry": (\d+)', text)} | {n for some in lists for n in some})
            text = re.sub(r'"entry": (\d+)', lambda m: f'"entry": {found.index(int(m[1]))}', text)
            text = re.sub(r'"entries": \[([\d, \n]*)\]', lambda m: '"entries": ' + str([found.index(int(n)) for n in re.findall(r"\d+", m[1])]), text)
        def time_or_not(m):
            value = float(m[2])
            # "ends", "until" and the like lie ahead of now; a few seconds of difference say nothing
            return f'"{m[1]}": <now>' if self.now(value) else m[0]

        # "clock" of /api/player: where the server's own clock puts what plays at this very moment, and how sure it is
        text = re.sub(
            r'"clock": \{"position": [\d.]+, "at": ([\d.]+), "spread": [\d.]+\}', r'"clock": {"position": <clock>, "at": \1, "spread": <clock>}', text
        )
        text = re.sub(r'"(\w+)": (\d{9,11}(?:\.\d+)?)(?=[,}\]\s])', lambda m: time_or_not(m) if m[1] in TIME_KEYS else m[0], text)

        def turn(m):
            seen = server.turns.setdefault(m[1], {})
            return f'"{m[1]}": <change {seen.setdefault(m[2], len(seen))}>'

        text = re.sub(r'"(library_turn|choices_turn|labels_turn)": (\d+)', turn, text)
        # the words that a jam gives its guests for songs, covers and lines of the queue, made by chance: which one it is, by the order they came
        text = re.sub(r'"(song|cover|item)": "([\w-]{16})"', lambda m: f'"{m[1]}": "<{m[1]} {server.turns.setdefault(m[1], {}).setdefault(m[2], len(server.turns[m[1]]))}>"', text)
        # the folder of a removal in the trash is named by its second
        text = re.sub(r"\b(20\d\d-\d\d-\d\d) \d{6}\b", r"\1 <time>", text)
        # how often a pause was asked for again before it was so, or given up: a matter of moments
        text = re.sub(r"refused (?:once|\d+ times)", "refused <so often>", text)
        # seconds of a track that the server counted by its own clock: a "position", "heard" or "listened" with a long fraction (what a page says is short)
        text = re.sub(r'"(position|heard|listened)": \d+\.\d{5,}', r'"\1": <played>', text)
        # what is left of the wait after too many wrong PINs, in whole seconds
        text = re.sub(r"try again in \d+ seconds|\"wait\": [1-9]\d*|^retry-after: (?:29|30|59|60)$", lambda m: re.sub(r"\d+", "<wait>", m[0]), text)
        # the line of the start about the library: "not set up yet" until the first scan has read a track, a matter of moments
        text = re.sub(r"library: (<RUN>/music|not set up yet, open the web UI)", "library: <either>", text)
        # the size of a backup, which holds times written in full
        text = re.sub(r'("last_size": |zip", "size": )\d+', r"\1<size of a backup>", text)
        # the page's mark while the port for outside is open, made by chance
        text = re.sub(r'data-outside="[0-9a-f]{12}"', 'data-outside="<random>"', text)
        # "completion" of the statistics is made of those
        text = re.sub(r'"completion": \d+\.\d{5,}', '"completion": <played>', text)
        # the number of a like said with what plays ("likes": [{"n": ..., "kind": ...}]): the milliseconds of that moment
        text = re.sub(r'\{"n": \d{13}, "kind": ', '{"n": <ms>, "kind": ', text)
        text = re.sub(r"wax-player-(backup|before-restore|before-update)-\d{8}-\d{6}", r"wax-player-\1-<stamp>", text)
        return text

    def first_difference(self, one, two, where="body"):
        if type(one) is not type(two):
            return where, one, two
        if isinstance(one, dict):
            if list(one) != list(two):
                if set(one) != set(two):
                    return f"{where}: keys", sorted(set(one) - set(two)), sorted(set(two) - set(one))
                return f"{where}: order of keys", list(one), list(two)
            for key in one:
                if found := self.first_difference(one[key], two[key], f"{where}.{key}"):
                    return found
        elif isinstance(one, list):
            if len(one) != len(two):
                return f"{where}: length", f"{len(one)} {one}", f"{len(two)} {two}"
            for n, (x, y) in enumerate(zip(one, two, strict=False)):
                if found := self.first_difference(x, y, f"{where}[{n}]"):
                    return found
        elif one != two:
            return where, one, two
        return None

    def compare_bytes(self, where: str, x: bytes, y: bytes) -> None:
        """Two bodies or files, already without what is each server's own when they are text."""
        if x == y:
            return
        try:
            found = self.first_difference(json.loads(x), json.loads(y), where)
        except (ValueError, UnicodeDecodeError):
            found = None
            try:  # json.loads does not read <now>: look with the marks as words
                mark = lambda b: json.loads(re.sub(rb": (<[^>\"]*>)", rb': "\1"', b))  # noqa: E731
                found = self.first_difference(mark(x), mark(y), where)
            except (ValueError, UnicodeDecodeError):
                pass
        if not found:
            n = next((i for i, (p, q) in enumerate(zip(x, y, strict=False)) if p != q), min(len(x), len(y)))
            found = f"{where}: from byte {n} (lengths {len(x)} and {len(y)})", x[max(0, n - 30) : n + 60], y[max(0, n - 30) : n + 60]
        self.differs(*found)

    def normal_body(self, server: Server, r: Response) -> bytes:
        kind = r.header("Content-Type")
        if r.body[:2] == b"PK" and "zip" in kind:
            return self.zip_text(server, r.body)
        if "audio" in kind or kind.startswith(("image/", "font/")):
            return r.body
        try:
            return self.normal_text(server, r.body.decode()).encode()
        except UnicodeDecodeError:
            return r.body

    def compare(self, ra: Response, rb: Response, skip_body: bool = False) -> None:
        if ra.status != rb.status:
            self.differs("status", f"{ra.status} {ra.body[:100]!r}", f"{rb.status} {rb.body[:100]!r}")
            return
        if (kept := new_features.without(rb.body, rb.asked, rb.door, ra.body)) != rb.body:  # what only Kotlin has, on purpose: tools/new.txt
            rb.body, rb.moved = kept, True
        bodies = [self.normal_body(s, r) for s, r in zip(self.servers, (ra, rb), strict=True)]
        raw_equal = ra.whole == rb.whole
        if ra.first != rb.first:
            self.differs("first line", ra.first, rb.first)
        heads = []
        for server, r in zip(self.servers, (ra, rb), strict=True):
            seen = []
            for name, value in r.headers:
                low = name.lower()
                if low == "date":
                    value = "<date>" if email.utils.parsedate_tz(value) else value
                elif low == "server":
                    value = "wax-player <version word>" if value.startswith("wax-player") else value
                elif low == "content-length":
                    whole = r.method != "HEAD" and r.status != 304
                    if whole and value.isdigit() and int(value) != len(r.sent):
                        self.differs(f"{server.name}: Content-Length is not the length of what came", value, len(r.sent))
                    # its length says nothing more when the bytes differ only in named places, or are compressed by another packer
                    if r.size_moves or whole and (r.moved or r.header("Content-Encoding") == "gzip" or (not raw_equal and bodies[0] == bodies[1])):
                        value = "<checked against its body>"
                elif low == "etag" and (m := re.fullmatch(r'W/"([0-9a-f]{32})"', value)) and r.body and not raw_equal:
                    if m[1] == hashlib.sha256(r.whole).hexdigest()[:32]:  # a tagged answer is named after its own bytes
                        value = "<sha256 of its body>"
                elif low == "content-disposition":
                    value = re.sub(r"log-\d{4}-\d\d-\d\d-\d{4}", "log-<stamp>", value)
                seen.append(self.normal_text(server, f"{low}: {value}"))
            heads.append(sorted(seen))
        if heads[0] != heads[1]:
            x, y = collections.Counter(heads[0]), collections.Counter(heads[1])
            self.differs("headers", sorted((x - y).elements()), sorted((y - x).elements()))
        if not skip_body:
            self.compare_bytes("body", bodies[0], bodies[1])
        if ra.more and rb.more:
            self.compare(ra.more, rb.more)
        elif ra.more or rb.more:
            self.differs("a second answer on the same connection", ra.more and ra.more.raw[:100], rb.more and rb.more.raw[:100])

    def zip_text(self, server: Server, data: bytes) -> bytes:
        """A backup: its names and what is in each, the databases as their tables."""
        out = []
        try:
            with zipfile.ZipFile(io.BytesIO(data)) as z:
                for name in sorted(z.namelist(), key=server.plain):
                    inside = z.read(name)
                    if name.endswith(".db"):
                        tmp = server.root / "tmp" / "zip.db"
                        tmp.write_bytes(inside)
                        inside = json.dumps(self.tables(server, tmp), ensure_ascii=False).encode()
                        tmp.unlink()
                    out.append(f"== {server.plain(name)}\n{self.file_text(server, name, inside)}")
        except zipfile.BadZipFile:
            return data
        return "\n".join(out).encode()

    # ── what they kept ──

    def file_text(self, server: Server, name: str, data: bytes) -> str:
        try:
            text = data.decode()
        except UnicodeDecodeError:
            return f"{len(data)} bytes, sha256 {hashlib.sha256(data).hexdigest()}"
        if name.endswith("manifest.json"):  # of a backup
            text = re.sub(r'"(made|created|when)": *"[^"]*"', r'"\1": "<now>"', text)
        if name.endswith("admin.json"):
            for key in ("salt", "pin"):
                text = re.sub(rf'"{key}": "[0-9a-f]+"', f'"{key}": "<random>"', text)
            text = re.sub(r'"[0-9a-f]{64}": \d+', '"<hash of a token>": <now>', text)
        if name.endswith(("devices.json", "google-signin.json")):
            text = re.sub(r'"[0-9a-f]{64}"', '"<hash of a key>"', text)
            text = re.sub(r'"(opened|shared|id)": "[0-9a-f]+"', r'"\1": "<random>"', text)
        return self.normal_text(server, text)

    def two_sqlites(self) -> bool:
        """Whether the two libraries were written by different versions of SQLite: each file tells, at byte 96, the version that wrote it last."""
        return len({(s.root / "data/library.db").read_bytes()[96:100] for s in self.servers}) > 1

    def tables(self, server: Server, db: Path) -> dict:
        c = sqlite3.connect(db)
        try:
            out = {"schema": sorted(f"{t} {n}: {s}" for t, n, s in c.execute("SELECT type, name, sql FROM sqlite_master"))}
            for (table,) in c.execute("SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name").fetchall():
                cursor = c.execute(f'SELECT * FROM "{table}"')
                names = [d[0] for d in cursor.description]
                rows = []
                for row in cursor:
                    cells = []
                    for column, value in zip(names, row, strict=True):
                        if column in TIME_COLUMNS and self.now(value):
                            value = "<now>"
                        elif column in ("position", "heard", "listened") and isinstance(value, float) and len(repr(value).partition(".")[2]) >= 5:
                            value = "<played>"
                        elif isinstance(value, str):
                            value = self.normal_text(server, value)
                        elif isinstance(value, bytes):
                            value = value.hex()
                        cells.append(f"{column}={value!r}")
                    told = ", ".join(cells)
                    if table == "tracks_fts_data" and self.two_sqlites():
                        # FTS5's structure record begins with its configuration cookie, a count of how often the index's settings were written, and SQLite 3.55
                        # counts at other moments than 3.46 or 3.51. It only says whether to read the settings anew. With the same SQLite in both it has to agree
                        told = re.sub(r"^(id=10, block=')[0-9a-f]{8}", r"\1<cookie>", told)
                    rows.append(told)
                out[table] = sorted(rows)
        finally:
            c.close()
        return out

    def data_folder(self, server: Server) -> dict:
        root, found, caches = server.root / "data", {}, collections.defaultdict(list)
        for path in sorted(root.rglob("*")):
            rel = path.relative_to(root).as_posix()
            top = rel.split("/")[0]
            if path.is_dir():
                if top not in BY_CONTENT:
                    found[self.normal_text(server, rel) + "/"] = "folder"
                continue
            if rel.endswith(("-wal", "-shm", "-journal")) or top == "log":
                continue
            name = self.normal_text(server, rel)
            if rel.endswith(".db"):
                for table, rows in self.tables(server, path).items():
                    if table != "album_info" or not server.online:  # as in `normal_text`
                        found[f"{name}: {table}"] = rows
            elif rel.endswith(".zip"):
                found[name] = self.zip_text(server, path.read_bytes()).decode(errors="replace").split("\n")
            elif top in BY_CONTENT:
                caches[top].append(self.file_text(server, rel, path.read_bytes()))
            else:
                found[name] = self.file_text(server, rel, path.read_bytes()).split("\n")
        # which contents are there, not how often: what is made ahead of time can be made once more for a copy, or not
        return found | {f"{top}/ (by content)": sorted(set(files)) for top, files in caches.items()}

    def said(self, server: Server) -> collections.Counter:
        lines = []
        for line in server.log.read_text(errors="replace").split("\n"):
            line = re.sub(r"\b\d\d:\d\d:\d\d +", "", self.normal_text(server, line))
            line = re.sub(r"\(on your network: [^)]*\)", "(on your network: <address>)", line)
            line = re.sub(r"(for|in|at) \d+(\.\d+)? ?s\b", "<seconds>", line)
            if line.strip():
                lines.append(line)
        again = collections.Counter()
        for line, n in server.asked_again.items():
            again["  " + self.normal_text(server, line)] += n
        return collections.Counter(lines) - again

    def kept(self) -> None:
        self.section = "what they kept"
        one, two = (self.data_folder(s) for s in self.servers)
        for name in sorted(set(one) | set(two)):
            self.steps += 1
            self.label = f"data: {name}"
            x, y = one.get(name), two.get(name)
            if x is None and y is not None and name in new_features.FILES:  # tools/new.txt: only Kotlin keeps it
                continue
            if x != y:
                found = self.first_difference(x, y, name)
                self.differs(*found)
        self.steps += 1
        self.label = "the log"
        x, y = self.said(self.a), self.said(self.b)
        if x != y:
            # the server's own words first, then the lines about requests
            only = [sorted((p - q).elements(), key=lambda line: ("  ->  " in line, line)) for p, q in ((x, y), (y, x))]
            some = [lines[:3] + ([f"and {len(lines) - 3} more"] if len(lines) > 3 else []) for lines in only]
            self.differs("lines that only one said (the order is not compared)", *some)

    # ── a step ──

    def req(
        self,
        method,
        path,
        body=None,
        headers=None,
        *,
        ctype="application/json",
        door=False,
        wait=None,
        keep=None,
        secret=None,
        until=b"",
        raw=None,
        half=False,
        skip_body=False,
        host=True,
        moving=(),
        within=12.0,
        size_moves=False,
        at_once=False,
    ):
        """One step: the same request to both, their answers compared.

        wait(response): asked again until it says yes (for what is made in the background). keep/secret {name: path or function}: taken
        from each server's answer for its next requests; those of `secret` differ between servers and are replaced by their name.
        moving: keys of the answer that hold how far something in the background is at this moment: only that they are there is compared.
        size_moves: the length of the answer is not compared (a HEAD of a backup).
        at_once: both are asked at the same moment, for the rare step that takes seconds.
        raw: these bytes instead of a request; {port} in them is the server's port.
        """
        self.steps += 1
        shown = raw[:60] if raw else f"{method} {path}"
        self.label = f"{shown!s}"[:110]
        route = self.route(method, path) if raw is None else "(bytes on the line)"
        self.routes.add(route)

        def ask(n: int) -> Response:
            server = self.servers[n]
            port = server.door if door else server.port
            if raw is not None:
                data = raw.replace(b"{port}", str(port).encode())
            else:
                sent = {"Host": f"127.0.0.1:{port}"} if host else {}
                content = b""
                if body is not None:
                    content = body if isinstance(body, bytes) else body.encode() if isinstance(body, str) else json.dumps(server.fill(body)).encode()
                    sent["Content-Type"] = ctype
                    sent["Content-Length"] = str(len(content))
                sent |= server.fill(headers or {})
                target = urllib.parse.quote(server.fill(path), safe="/?&=%:+,;@-._~!$'()*#[]")
                head = f"{method} {target} HTTP/1.1\r\n" + "".join(f"{k}: {v}\r\n" for k, v in sent.items() if v is not None)
                data = head.encode("latin-1", "replace") + b"\r\n" + content
            if raw is not None:
                target = ""
            began = time.monotonic()
            while True:
                t0 = time.perf_counter()
                try:
                    r = Response(exchange(port, data, until=until, half=half), time.perf_counter() - t0, method)
                except OSError as e:
                    r = Response(f"<could not connect: {type(e).__name__}>".encode(), 0.0, method)
                if not wait or wait(r):
                    break
                if time.monotonic() - began > within:
                    print(f"step {self.steps} [{self.section}] {self.label}: {server.name} never got there ({r.status} {r.body[:120]!r})")
                    break
                server.asked_again[f"{method:6s} {target}  ->  {r.status}"] += 1
                time.sleep(0.15)
            self.times[route][n].append(r.seconds)
            for store, names in ((server.vars, keep or {}), (server.secrets, secret or {})):
                for name, how in names.items():
                    try:
                        value = how(r) if callable(how) else at(r.json, how)
                    except (KeyError, IndexError, StopIteration, TypeError, ValueError, AttributeError):
                        continue
                    store[name] = value
                    server.vars[name] = value
            r.asked, r.door = data, door
            for key in moving:
                if key in r.json:
                    r.body = json.dumps(r.json | {key: "<moving>"}, ensure_ascii=False).encode()
                    r.moved = True
            r.size_moves = size_moves
            return r

        if at_once:
            with concurrent.futures.ThreadPoolExecutor(2) as pool:
                answers = list(pool.map(ask, (0, 1)))
        else:
            answers = [ask(0), ask(1)]
        if raw is None:
            routes.note(route, *(r.status for r in answers))
            if all(r.status >= 400 for r in answers):  # they agree, and nothing but the refusal was compared
                said = answers[0].json.get("error") if isinstance(answers[0].json, dict) else None
                asked = "" if not body else repr(body)[:120] if isinstance(body, (bytes, str)) else json.dumps(body, ensure_ascii=False)[:120]
                self.refused.append(f"{answers[0].status} [{self.section}] {self.label} {asked}: {said or '-'}")
        self.compare(*answers, skip_body=skip_body)
        return answers[0]

    @staticmethod
    def route(method: str, path: str) -> str:
        path = path.split("?")[0]
        path = re.sub(r"\{\w+\}|(?<=/)\d+(?=/|\.|$)", "<id>", path)
        path = re.sub(r"^(/art|/static|/devicetest|/jam/cover)/.*", r"\1/<file>", path)
        path = re.sub(r"(/api/(?:playlists|sets|profiles|backup/download))/(?!suggestions|draft|refuse|allow)[^/]+", r"\1/<id>", path)
        return f"{method} {path}"

    def get(self, path, **kw):
        return self.req("GET", path, **kw)

    def post(self, path, body=None, **kw):
        return self.req("POST", path, {} if body is None else body, **kw)


# ── the steps ────────────────────────────────────────────

BAD_JSON = ("{", "[1]", '"x"', "null", '{"a":}', "\xff")
CLIENT = "browser-aaaa1111"
ME = {"X-Wax-Client": CLIENT, "X-Wax-Zone": f"browser:{CLIENT}"}


def coloured(r: Response) -> bool:
    """The colour of the cover is found in the background."""
    return not r.json.get("art_hash") or r.json.get("cover_color") is not None


def scanned(r: Response) -> bool:
    scan = r.json.get("scan") or {}
    return scan.get("running") is False and bool(scan.get("finished_at")) and not r.json.get("box_sets", {}).get("running")


def far_from_now() -> str:
    """A time of day for the daily backup that does not come while this runs (the servers count in UTC)."""
    return f"{(time.gmtime().tm_hour + 3) % 24:02d}:59" if time.gmtime().tm_hour < 21 else "23:59"


def setup(t: Run) -> None:
    """Waits for both, then learns the ids that the other parts use."""
    for server in t.servers:
        until = time.monotonic() + 20
        while time.monotonic() < until:
            if server.proc.poll() is not None:
                die(f"{server.name} ended at once:\n{server.log.read_text(errors='replace')[-1500:]}")
            try:
                answer = Response(exchange(server.port, b"GET /api/status HTTP/1.0\r\n\r\n"), 0, "GET")
                if answer.status:
                    server.asked_again[f"GET    /api/status  ->  {answer.status}"] += 1
                status = json.loads(answer.body)
                if status["scan"]["running"] is False and status["scan"]["finished_at"] and status["tracks"]:
                    break
            except (OSError, ValueError, KeyError):
                pass
            time.sleep(0.1)
        else:
            die(f"{server.name} did not finish its first scan:\n{server.log.read_text(errors='replace')[-1500:]}")
    time.sleep(1.0)  # what runs after a scan: cover colours, box sets
    t.get("/api/hello", secret={"library": "library", "server": "server"})
    t.get("/api/status", wait=scanned)
    # else the daily backup is due at once, or not, by the hour of the day, and is made while other steps run
    t.post("/api/backup/settings", {"time": far_from_now()})
    albums = {
        "lantern": "Lantern Weather", "tin": "Tin Orchard", "copper": "Copper Tides", "north": "Harbour North", "south": "Harbour South",
        "west": "Harbour West", "crossings": "Various Crossings", "wave": "Plain Wave", "aiff": "Aiff Garden", "rooms": "Small Rooms",
        "ete": "Été Brûlé", "deja": "Déjà Rêvé", "side": "One Long Side",
    }  # fmt: skip
    t.get("/api/albums", keep={f"al_{k}": f"title={v}.id" for k, v in albums.items()} | {"al_any": "0.id", "art": f"title={albums['lantern']}.art_hash"})
    for name, album in (("t", "lantern"), ("m", "tin"), ("w", "wave"), ("f", "aiff"), ("a", "rooms")):
        t.get(f"/api/albums/{{al_{album}}}", keep={f"{name}1": "tracks.0.id", f"{name}2": "tracks.1.id"}, wait=coloured)


def library(t: Run) -> None:
    t.get("/api/albums", headers={"Accept-Encoding": "gzip"})
    for name in "lantern tin copper north south west crossings wave aiff rooms ete deja side".split():
        t.get(f"/api/albums/{{al_{name}}}")
    for bad in ("999999", "0", "-1", "abc", "1.5", "99999999999999999999"):
        t.get(f"/api/albums/{bad}")
    t.get("/api/tracks")
    for sort in "title artist album year duration added plays played quality nonsense".split():
        t.get(f"/api/tracks?sort={sort}")
        t.get(f"/api/tracks?sort={sort}&desc=1&limit=5&offset=3")
    for query in ("q=paper", "q=ferry%20vale", "offset=-1&limit=abc", "limit=0", "offset=10000", "desc=0", "q=%ff", "limit=100000000000"):
        t.get(f"/api/tracks?{query}")
    words = ["paper", "vale", "Mira%20Vale", "tide%20kettles", "", "zzzz", "%C3%A9t%C3%A9", "ete", "creme", "NOEL", "foret%20brule", "ile",
             "%22quote", "a%25", "_", "song%20harbour", "untitled", "part", "%e2%80%99", "x" * 500]  # fmt: skip
    for q in words:
        t.get(f"/api/search?q={q}")
    t.get("/api/search")
    t.get("/api/search?q=paper&liked=1")
    t.get("/api/search?q=&tag=nothing")
    for p in ("labels", "tags", "liked/tracks", "libraries", "library/duplicates", "library/moved", "library/trash", "setup", "settings", "playing",
              "renderers", "discogs", "update", "update/notes", "stats", "stats/library", "stats/listening", "history",
              "history/usage", "podcasts"):  # fmt: skip
        # the search for devices that begins at the start may still run in one of the two
        t.get(f"/api/{p}", wait=(lambda r: not r.json.get("searching")) if p == "renderers" else None, within=20)
    t.get("/api/catalog", secret={"etag": lambda r: r.header("ETag")}, headers={"Accept-Encoding": "gzip"})
    t.get("/api/catalog", headers={"If-None-Match": "{etag}"})
    t.get("/api/catalog", headers={"If-None-Match": 'W/"nothing"'})
    t.req("HEAD", "/api/catalog")
    t.req("HEAD", "/api/albums")
    t.get("/api/status", headers={"Accept-Encoding": "br, GZIP;q=0.5"})
    t.get("/api/fs")
    t.get("/api/fs?path=/nonexistent/at/all")
    t.get("/api/fs?path=relative")
    for server in t.servers:
        server.vars["music"] = str(server.root / "music")
    t.get("/api/fs?path={music}")
    t.get("/api/fs?path={music}/Mira%20Vale")


def media(t: Run) -> None:
    for name in ("t1", "m1", "w1", "f1", "a1"):
        for method in ("GET", "HEAD"):
            t.req(method, f"/media/{{{name}}}.x")
            t.req(method, f"/api/files/{{{name}}}.x", keep={f"v_{name}": lambda r: r.header("ETag")})
        t.get(f"/media/{{{name}}}", headers={"Range": "bytes=100-199"})
        t.get(f"/api/files/{{{name}}}", headers={"Range": "bytes=-500"})
        t.get(f"/api/files/{{{name}}}", headers={"If-None-Match": f"{{v_{name}}}"})
        t.get(f"/api/tracks/{{{name}}}/waveform", wait=lambda r: r.status != 503)
        t.get(f"/api/tracks/{{{name}}}/meters", wait=lambda r: r.status == 200)
    for rng in ("bytes=0-", "bytes=0-0", "bytes=999999999-", "bytes=10-5", "bytes=-0", "bytes=a-b", "bytes=0-1,4-5", "items=0-1", "bytes=-99999999"):
        t.get("/media/{t1}.flac", headers={"Range": rng})
        t.get("/api/files/{t1}.flac", headers={"Range": rng})
    for npt in ("npt=1-", "npt=0:00:02.500-", "npt=1-3", "npt=999-", "npt=abc", "npt=1..2-"):
        for name in ("t1", "m1", "w1", "f1", "a1"):
            if name == "t1" or npt in ("npt=1-", "npt=999-"):
                t.get(f"/media/{{{name}}}", headers={"TimeSeekRange.dlna.org": npt})
    t.get("/api/files/{t1}", headers={"If-Match": '"other"'})
    t.get("/api/files/{t1}", headers={"If-Match": "{v_t1}", "If-Range": "{v_t1}", "Range": "bytes=5-9"})
    t.get("/api/files/{t1}", headers={"If-Range": '"other"', "Range": "bytes=5-9"})
    t.get("/api/files/{t1}", headers={"If-None-Match": "*"})
    for name in ("t1", "w1", "f1", "a1"):
        t.get(f"/api/files/{{{name}}}.m4a?small=1", wait=lambda r: r.status != 503)
        t.req("HEAD", f"/api/files/{{{name}}}.m4a?small=1")
    t.get("/api/files/{m1}.m4a?small=1")
    t.get("/api/files/{t1}.mp3?stream=1", wait=lambda r: r.status != 503)
    t.req("HEAD", "/api/files/{t1}.mp3?stream=1")
    t.get("/api/files/{t1}.mp3?stream=1", headers={"Range": "bytes=0-99"}, wait=lambda r: r.status != 503)
    t.get("/api/files/{m1}.mp3?stream=1")
    for bad in ("999999", "abc", "1/2", "..%2f..%2fserver.py"):
        t.get(f"/media/{bad}")
        t.get(f"/api/files/{bad}")
    t.get("/api/files/999999?small=1")
    t.get("/api/files/999999?stream=1")
    t.get("/api/tracks/999999/waveform")
    t.get("/api/tracks/999999/meters")
    t.get("/api/tracks/1000000000000001/meters")
    t.get("/art/{art}-300.jpg")
    t.get("/art/{art}-800.jpg")
    t.req("HEAD", "/art/{art}-300.jpg")
    for bad in ("{art}-301.jpg", "0000000000000000-300.jpg", "..%2f..%2fuser.db", "x"):
        t.get(f"/art/{bad}")


def static(t: Run) -> None:
    files = sorted(p.relative_to(PROJECT / "static").as_posix() for p in (PROJECT / "static").rglob("*") if p.is_file() and not p.name.startswith("."))
    one_each = {Path(f).suffix: f for f in files}
    t.get("/", keep={"page_etag": lambda r: r.header("ETag")}, headers={"Accept-Encoding": "gzip"})
    t.get("/", headers={"If-None-Match": "{page_etag}"})
    t.get("/index.html")
    t.req("HEAD", "/")
    for f in one_each.values():
        t.get(f"/static/{f}", keep={"s_etag": lambda r: r.header("ETag")}, headers={"Accept-Encoding": "gzip"})
        t.get(f"/static/{f}", headers={"If-None-Match": "{s_etag}"})
        t.req("HEAD", f"/static/{f}")
    for path in ("/static/lab", "/static/lab/", "/static/", "/static/nothing.js", "/static/../server.py", "/static/%2e%2e/server.py",
                 "/static/..%2f..%2fserver.py", "/static/index.html", "/static/js/api.js?v=wrong", "/favicon.ico",
                 "/static/js", "//static//js/api.js"):  # fmt: skip
        t.get(path)


def odd(t: Run) -> None:
    for path in ("/nothing", "/api", "/api/", "/api/nothing", "/api//albums", "/api/albums/", "/API/albums", "/api/albums#x", "/api/%61lbums",
                 "/api/albums?profile=nobody", "/api/status?client=bad&zone=bad", "/api/status;x=1", "/media", "/art",
                 "/%00", "/api/tags/../status"):  # fmt: skip
        t.get(path)
    t.get("/api/status", headers={"X-Wax-Profile": "x" * 300})
    t.get("/api/status", headers={"Host": "evil.example.com"})
    t.get("/api/status", headers={"Host": "evil.example.com", "Sec-Fetch-Site": "same-origin"})
    t.get("/api/status", headers={"Host": "nas.local:1234"})
    t.get("/api/status", host=False)
    t.get("/api/status", headers={"X-Forwarded-For": "8.8.8.8"})
    for path in ("/api/fs", "/api/log", "/api/settings/jam", "/api/outside"):
        t.get(path, headers={"X-Forwarded-For": "8.8.8.8"})
    for method in ("PUT", "DELETE", "OPTIONS", "PATCH", "BREW"):
        t.req(method, "/api/albums")
    t.req("POST", "/api/like")
    t.post("/api/like", ctype="text/plain")
    t.post("/api/like", ctype="application/x-www-form-urlencoded")
    t.post("/api/nothing")
    t.post("/nothing")
    for bad in BAD_JSON:
        t.post("/api/like", bad.encode("latin-1"))
    t.post("/api/like", b"{}", ctype="Application/JSON; charset=utf-8")
    t.post("/api/like", b'{"kind":"track","id":' + b"[" * 30000 + b"}")
    t.post("/api/like", {"kind": "x" * (64 * 1024 - 20)})  # just under the limit, and read
    t.post("/api/player/play", {"track_ids": [], "x": "y" * 65536}, headers=ME)  # a queue may be larger
    # too large: only said, not sent, as the server closes without reading and the answer could be lost on the way
    for path, size in (("/api/like", 64 * 1024 + 1), ("/api/player/play", 1024 * 1024 + 1), ("/api/playlists", 1024 * 1024 + 1)):
        t.post(path, b"", headers={"Content-Length": str(size)})
    for length in ("abc", "-5", "1e3", "99999999999"):
        t.post("/api/like", b"{}", headers={"Content-Length": length}, skip_body=False)
    head = b"POST /api/like HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: application/json\r\n"
    cases = [
        b"GET /api/tags HTTP/1.1\r\nHost: 127.0.0.1",  # the line stops in the headers
        head + b'Content-Length: 100\r\n\r\n{"kind": "tr',  # and in the body
        head + b'Content-Length: 4\r\n\r\n{"kind": 1}',
        b"GET /api/tags HTTP/1.1\r\nHost: a\r\n\r\nGET /api/labels HTTP/1.1\r\nHost: a\r\n\r\n",  # two at once
        b"GET /api/tags HTTP/1.1\r\nHost: a\r\nConnection: keep-alive\r\n\r\n",
        b"GET /api/tags HTTP/1.0\r\n\r\n",
        b"GET /api/tags\r\n\r\n",
        b"GARBAGE\r\n\r\n",
        b"GET /a b c HTTP/1.1\r\n\r\n",
        b"GET /api/tags HTTP/1.1\r\nHost: a\nX-A: b\r\n\r\n",  # lines that end in two ways
        b"GET /api/tags HTTP/1.1\r\nno header\r\nHost: a\r\n\r\n",
        b"GET /api/tags HTTP/1.1\r\nX-A: a\rX-B: b\r\n\r\n",
        b"GET /api/tags HTTP/1.1\r\nContent-Type: message/external-body\r\n\r\n",
        b"GET /api/tags HTTP/1.1\r\nContent-Type: multipart/form-data; boundary=x\r\n\r\n",
        b"GET /api/tags HTTP/1.0\nX-A: a\n\n",
        b"GET / HTTP/9.9\r\n\r\n",
        b"GET /api/tags HTTP/abc\r\n\r\n",
        b"\r\n",
        b"",
        b"GET /" + b"a" * 70000 + b" HTTP/1.1\r\n\r\n",
        b"GET /api/tags HTTP/1.1\r\nX: " + b"a" * 70000 + b"\r\n\r\n",
        b"GET /api/tags HTTP/1.1\r\n" + b"X-A: 1\r\n" * 120 + b"\r\n",
    ]
    for data in cases:
        t.req("RAW", "", raw=data, half=True)


def edits(t: Run) -> None:
    """Tags, likes, corrections, covers."""
    for tags in (["calm", "Road Trip", "calm", " été "], ["calm"], []):
        t.post("/api/albums/{al_lantern}/tags", {"tags": tags})
    t.post("/api/albums/{al_tin}/tags", {"tags": ["calm", "late", "x" * 300]})
    for body in ({}, {"tags": "calm"}, {"tags": [1, None, {"a": 1}]}, {"tags": None}):
        t.post("/api/albums/{al_wave}/tags", body)
    t.post("/api/albums/999999/tags", {"tags": ["a"]})
    t.get("/api/tags")
    t.get("/api/search?q=&tag=calm")
    for body in ({"kind": "album", "id": "{al_lantern}", "liked": True}, {"kind": "track", "id": "{t1}", "liked": True},
                 {"kind": "track", "id": "{m1}", "liked": True}, {"kind": "track", "id": "{m1}", "liked": False},
                 {"kind": "track", "id": "{t1}", "liked": True},
                 {"kind": "album", "id": 999999, "liked": True}, {"kind": "disc", "id": 1, "liked": True}, {"kind": "track", "id": "x", "liked": True},
                 {"kind": "track", "id": None}, {"kind": "episode", "id": 1, "liked": True}, {}):  # fmt: skip
        t.post("/api/like", body)
    t.get("/api/liked/tracks")
    t.get("/api/search?q=&liked=1")
    t.get("/api/albums/{al_tin}/details")
    t.get("/api/albums/{al_tin}/details?names=1")
    t.get("/api/albums/999999/details")
    for body in ({"title": "Tin Orchard (New)", "artist": "O. Lind", "year": 2005, "genre": "Blues"}, {"year": "abc"}, {"year": -3}, {"title": ""},
                 {"title": 5}, {"nothing": 1}, {"title": None, "artist": None, "year": None, "genre": None}):  # fmt: skip
        t.post("/api/albums/{al_tin}/details", body)
        t.get("/api/albums/{al_tin}", wait=coloured)
    t.post("/api/albums/999999/details", {"title": "x"})
    t.get("/api/albums/{al_tin}/covers")
    for source in ("files", "musicbrainz", "apple", "deezer", "discogs", "nothing"):
        t.get(f"/api/albums/{{al_lantern}}/covers?source={source}&q=lantern", keep={"digest": "candidates.0.digest"} if source == "files" else None)
    t.get("/api/albums/999999/covers")
    t.get("/api/covers/image?u=https://coverartarchive.org/x.jpg")
    t.get("/api/covers/image?u=http://127.0.0.1/x.jpg")
    t.get("/api/covers/image")
    image = (t.a.root / "music/Wave Room/Plain Wave/cover.png").read_bytes()
    t.req("POST", "/api/albums/{al_tin}/cover/upload", image, ctype="image/png")
    t.get("/api/albums/{al_tin}", wait=coloured, keep={"up": "art_hash"})
    t.get("/art/{up}-300.jpg")
    t.req("POST", "/api/albums/{al_tin}/cover/upload", b"not a picture", ctype="image/jpeg")
    t.req("POST", "/api/albums/{al_tin}/cover/upload", b"", ctype="image/jpeg")
    t.req("POST", "/api/albums/{al_tin}/cover/upload", image, ctype="image/gif")
    t.req("POST", "/api/albums/999999/cover/upload", image, ctype="image/png")
    t.req("POST", "/api/albums/{al_tin}/cover/upload", b"x", ctype="image/png", headers={"Content-Length": "20000000"})
    t.req("POST", "/api/albums/{al_tin}/cover/upload", b"{}")
    for body in ({"digest": "{digest}", "source": "files"}, {"digest": "nothing"}, {"url": "http://127.0.0.1:1/a.jpg", "source": "apple"},
                 {"url": "https://coverartarchive.org/a.jpg", "source": "musicbrainz"}, {}):  # fmt: skip
        t.post("/api/albums/{al_tin}/cover", body)
    t.post("/api/albums/{al_tin}/cover/reset")
    t.get("/api/albums/{al_tin}", wait=coloured)
    t.post("/api/albums/999999/cover/reset")
    t.post("/api/albums/{al_tin}/titles/find", {"title": "Tin Orchard", "artist": "Oskar Lind"})
    t.post("/api/albums/{al_tin}/titles", {"files": True})
    t.post("/api/albums/{al_tin}/titles", {"undo": True})
    t.post("/api/albums/{al_tin}/titles", {"edition": "nothing", "tracks": [1]})
    t.post("/api/albums/999999/titles", {"undo": True})
    t.post("/api/albums/{al_tin}/info/refresh", at_once=True)  # some seconds: offline it tries again and again
    t.post("/api/albums/999999/info/refresh")


def playlists(t: Run) -> None:
    t.get("/api/playlists")
    for n, body in enumerate(
        ({"name": "Morning"}, {"name": "  Ferry\n list ", "track_ids": ["{t1}", "{m1}", "{t2}"]}, {"name": "Box", "album_id": "{al_copper}"})
    ):
        t.post("/api/playlists", body, secret={f"pl{n}": "id"})
    for body in ({}, {"name": ""}, {"name": 5}, {"name": "x" * 201}, {"name": "a", "track_ids": "x"}, {"name": "a", "track_ids": [999999]},
                 {"name": "a", "album_id": 999999}, {"name": "a", "id": "short"}, {"name": "a", "once": "!!"}):  # fmt: skip
        t.post("/api/playlists", body, secret={f"pl_{len(t.a.secrets)}": "id"})  # some of these are taken all the same
    chosen = "0123456789abcdef-pl"
    t.post("/api/playlists", {"name": "Chosen id", "id": chosen, "track_ids": ["{w1}"]})
    t.post("/api/playlists", {"name": "Chosen id", "id": chosen, "track_ids": ["{w1}"]})
    t.get("/api/playlists")
    t.get("/api/playlists?track={t1}")
    t.get("/api/playlists/{pl1}", keep={"item0": "items.0.item", "item1": "items.1.item", "rev": "rev"}, secret={})
    t.post("/api/playlists/{pl1}/add", {"track_ids": ["{f1}", "{a1}", 999999]})
    t.post("/api/playlists/{pl1}/add", {"track_ids": ["{f1}"], "once": "once-0123456789abcdef"})
    t.post("/api/playlists/{pl1}/add", {"track_ids": ["{f1}"], "once": "once-0123456789abcdef"})
    t.post("/api/playlists/{pl1}/add", {"album_id": "{al_side}"})
    t.post("/api/playlists/{pl1}/move", {"items": ["{item0}"], "after": "{item1}"})
    t.post("/api/playlists/{pl1}/move", {"items": ["{item0}"], "after": None})
    t.post("/api/playlists/{pl1}/move", {"items": [999999], "after": None})
    t.post("/api/playlists/{pl1}/remove", {"items": ["{item0}", "{item1}"]})
    t.post("/api/playlists/{pl1}/put_back", {"items": ["{item0}"]})
    t.post("/api/playlists/{pl1}/rename", {"name": "Evening"})
    t.post("/api/playlists/{pl1}/rename", {"name": ""})
    t.post("/api/playlists/{pl1}/rename", {"name": "Old", "rev": 0})
    for what in ("add", "remove", "move", "put_back"):
        t.post(f"/api/playlists/{{pl1}}/{what}", {"items": "x", "track_ids": "x"})
    t.get("/api/playlists/{pl1}", headers={"Accept-Encoding": "gzip"}, secret={"ple": lambda r: r.header("ETag")})
    t.get("/api/playlists/{pl1}", headers={"If-None-Match": "{ple}"})
    t.post("/api/playlists/{pl0}/delete")
    t.post("/api/playlists/{pl0}/delete")
    t.get("/api/playlists")
    t.get("/api/playlists?deleted=1")
    t.get("/api/playlists/{pl0}")
    t.post("/api/playlists/{pl0}/restore")
    t.post("/api/playlists/{pl0}/purge")
    t.post("/api/playlists/{pl0}/delete")
    t.post("/api/playlists/{pl0}/purge")
    t.get("/api/playlists/{pl0}")
    t.get("/api/playlists/nothing")
    t.get("/api/playlists/0000000000000000000")
    t.post("/api/playlists/0000000000000000000/rename", {"name": "x"})
    t.post("/api/playlists/{pl1}/explode")
    t.get("/api/playlists")


def profiles(t: Run) -> None:
    t.get("/api/profiles")
    made = lambda r: at(r.json, "made")  # noqa: E731
    t.post("/api/profiles", {"name": "Sam"}, secret={"sam": made})
    t.post("/api/profiles", {"name": "Kit", "color": "rose", "admin": False}, secret={"kit": made})
    for body in ({"name": "Sam"}, {"name": ""}, {"name": "x" * 99}, {"name": "Z", "color": "puce"}, {"name": "Y", "admin": "yes"}, {}):
        t.post("/api/profiles", body)
    t.post("/api/profiles/{sam}", {"name": "Samira", "color": "mint"})
    t.post("/api/profiles/{sam}", {"color": "puce"})
    t.post("/api/profiles/main", {"admin": False})
    t.post("/api/profiles/nobody", {"name": "a"})
    for ids in (["{kit}", "main", "{sam}"], ["{kit}", "main", "{sam}"], ["{kit}", "main"], ["{kit}", "{kit}", "main"], [], "main", [1], None):
        t.post("/api/profiles/order", {"ids": ids})
    t.get("/api/profiles")
    t.post("/api/profiles/{kit}/remove")
    t.post("/api/profiles/nobody/remove")
    t.post("/api/profiles/main/remove")
    sam = {"X-Wax-Profile": "{sam}"}
    t.post("/api/like", {"kind": "track", "id": "{w1}", "liked": True}, headers=sam)
    t.get("/api/liked/tracks", headers=sam)
    t.get("/api/liked/tracks")
    t.get("/api/liked/tracks?profile={sam}")
    t.get("/api/playlists", headers=sam)
    t.get("/api/status", headers=sam)
    t.post("/api/profiles/{sam}/remove")
    t.post("/api/settings/theme", {"theme": "blue-glow"}, headers=sam)
    t.get("/api/status", headers=sam)
    t.get("/api/status")


def settings(t: Run) -> None:
    for body in ({"theme": "blue-glow"}, {"theme": "silver-hifi", "meters": "light", "cover_colors": "more"}, {"meters": "dark"}, {"theme": "nothing"},
                 {"meters": "x"}, {"cover_colors": 3}, {}, {"theme": "black-hifi", "cover_colors": "slight"}):  # fmt: skip
        t.post("/api/settings/theme", body)
    for mode in ("shared", "device", "auto", "nothing", ""):
        t.post("/api/settings/queue_mode", {"mode": mode})
    for path in ("podcasts", "small_stream", "jam"):
        for body in ({"on": True}, {"on": False}, {"on": "yes"}, {}):
            t.post(f"/api/settings/{path}", body)
        t.get(f"/api/settings/{path}")
    for minutes in (5, 7, "x", None, 0):
        t.post("/api/settings/scan_check", {"minutes": minutes})
    for mb in (10, 25, 3, "x", 0):
        t.post("/api/history/limit", {"mb": mb})
    t.get("/api/history/usage")
    t.post("/api/history/limit", {"mb": 100}, headers={"X-Forwarded-For": "8.8.8.8"})
    t.post("/api/history/limit", {"mb": 100})
    t.post("/api/update/settings", {"check": True})
    t.post("/api/update/check")
    t.post("/api/update/check", {"opened": True})
    t.post("/api/update", {"version": "99.1", "confirm": "99.1"})
    t.post("/api/update/back", {"version": "1.0", "confirm": "x"})
    t.post("/api/update/auto", {"on": True, "time": "04:00"})
    t.post("/api/update/auto", {"time": "99:99"})
    t.post("/api/update/auto/not", {"version": "99.1"})
    t.post("/api/update/nothing")
    for body in ({"token": ""}, {"token": "not a token!"}):
        t.post("/api/discogs/token", body)
    t.post("/api/discogs/token", {"token": "x" * 20}, headers={"X-Forwarded-For": "8.8.8.8"})
    t.post("/api/discogs/forget")
    t.post("/api/discogs/nothing")
    t.post("/api/setup/finish", {"metadata_online": False})
    t.post("/api/setup/finish", {"metadata_online": "x"})
    t.get("/api/setup")
    t.get("/api/settings")
    t.post("/api/renderers/search", moving=("searching",))
    t.post("/api/jam/start", {"name": "Host"})
    t.get("/api/jam")
    t.post("/api/jam/nothing")


def player(t: Run) -> None:
    """A browser is the device: this tool is its page."""
    tab = {"client": CLIENT, "tab": "tab-1", "name": "Test browser"}
    fields = ("cmd", "uri", "load", "position", "next_uri", "want")

    def keep():
        return {f"b_{f}": f for f in fields} | {"b_seek": "seek.seq"}

    def sync(state="STOPPED", position=0.0, **more):
        report = {"state": state, "uri": "{b_uri}", "position": position, "duration": 8.0, "cmd": "{b_cmd}", "load": "{b_load}", "seek": "{b_seek}", **more}
        time.sleep(0.05)
        return t.post("/api/browser/sync", tab | {"report": report}, keep=keep(), headers=ME)

    def cmd(name, body=None):
        t.post(f"/api/player/{name}", body, headers=ME)

    def look():
        time.sleep(0.05)
        t.get("/api/player", headers=ME, wait=lambda r: r.json.get("transport") != "TRANSITIONING", within=3.0)

    def obey(position=0.0):
        """The page does what it was told, and says so."""
        sync("STOPPED", position)
        state = t.a.vars.get("b_want", "STOPPED")
        sync(state, position)
        look()

    for server in t.servers:
        server.vars |= {"b_cmd": 0, "b_uri": "", "b_load": 0, "b_seek": 0}
    t.get("/api/player", moving=("scan",))
    t.get("/api/player/queue")
    t.post("/api/browser/sync", tab | {"report": {}}, keep=keep(), headers=ME)
    t.post("/api/browser/select", tab, keep=keep(), headers=ME)
    obey()
    t.get("/api/renderers", headers=ME)
    t.get("/api/events", headers=ME, until=b"\n\n")
    t.get("/api/events?every=5", headers=ME, until=b"\n\n")
    t.req("HEAD", "/api/events", headers=ME)
    t.get("/api/player/art", headers=ME)
    cmd("play", {"album_id": "{al_lantern}", "index": 0})
    obey()
    sync("PLAYING", 1.0)
    look()
    t.get("/api/player/queue", headers=ME)
    t.get("/api/playing")
    for name in ("pause", "resume"):
        cmd(name)
        obey(1.0)
    cmd("seek", {"position": 3.0})
    obey(3.0)
    cmd("jump", {"seconds": -2})
    obey(1.0)
    cmd("volume", {"volume": 40})
    obey(1.0)
    for name, body in (("next", {}), ("next", {"skipped": True}), ("previous", {}), ("queue/jump", {"pos": 2}), ("queue/remove", {"pos": 0}),
                       ("queue/move", {"pos": 2, "to": 1}), ("queue/add", {"track_ids": ["{m1}", "{w1}"], "where": "next"}),
                       ("queue/add", {"album_id": "{al_side}"}), ("queue/add", {"playlist": "nothing-nothing-nothing"}), ("queue/clear", {})):  # fmt: skip
        cmd(name, body)
        obey()
        t.get("/api/player/queue", headers=ME)
    cmd("play", {"track_ids": ["{t1}", "{m1}", "{w1}", "{f1}", "{a1}", "{f2}"], "index": 1})
    obey()
    for mode in ("all", "one", "off", "nothing"):
        cmd("repeat", {"mode": mode})
        look()
    for on in (True, False):
        cmd("shuffle", {"on": on})
        # the order of a shuffled queue is drawn by chance: only that it was done is compared, and the queue once it is off again
        if not on:
            t.get("/api/player/queue", headers=ME)
            look()
    cmd("incognito", {"on": True})
    look()
    cmd("incognito", {"on": False})
    for body in ({"minutes": 30}, {"after": "track"}, {"after": "album"}, {}, {"minutes": "x"}, {"after": "never"}, {"minutes": -1}):
        cmd("sleep", body)
        look()
    cmd("play", {"track_ids": ["{t1}", "{m1}"], "index": 0})
    obey()
    # the page plays on to the next track by itself
    sync("PLAYING", 7.5)
    t.post(
        "/api/browser/sync",
        tab | {"report": {"state": "PLAYING", "uri": "{b_next_uri}", "position": 0.5, "duration": 4.0, "cmd": "{b_cmd}"}},
        keep=keep(),
        headers=ME,
    )
    look()
    t.post(
        "/api/browser/sync", tab | {"report": {"state": "ENDED", "uri": "{b_uri}", "position": 4.0, "duration": 4.0, "cmd": "{b_cmd}"}}, keep=keep(), headers=ME
    )
    look()
    t.post("/api/browser/sync", {**tab, "tab": "tab-2", "report": {}}, headers=ME)
    for name, body in (("play", {}), ("play", {"album_id": 999999}), ("play", {"track_ids": [999999]}), ("play", {"track_ids": "x"}),
                       ("play", {"episode": 1}), ("play", {"playlist": "nothing-nothing-nothing"}), ("play", {"album_id": "x"}), ("seek", {"position": "x"}),
                       ("volume", {"volume": "x"}), ("jump", {}), ("queue/move", {}), ("queue/jump", {"pos": 999}), ("queue/remove", {}),
                       ("queue/add", {}), ("stop", {}), ("next", {}), ("nothing", {})):  # fmt: skip
        cmd(name, body)
    t.post("/api/browser/sync", {"client": "no", "report": {}})
    t.post("/api/browser/sync", tab | {"report": "x"}, headers=ME)
    t.post("/api/browser/select", {})
    for udn in (f"browser:{CLIENT}", "uuid:nothing", "browser:somebody-else-1", ""):
        t.post("/api/renderers/select", {"udn": udn}, headers=ME)
    for path, body in (("max_volume", {"max_volume": 50}), ("power", {"on": True}), ("idle_sleep", {"minutes": 10}), ("levelling", {"on": True}),
                       ("levelling", {"on": False}), ("meters", {"delay_ms": 100, "power_w": 50, "sensitivity": 1}), ("meters", {"delay_ms": "x"}),
                       ("volume_again", {})):  # fmt: skip
        for udn in (f"browser:{CLIENT}", "uuid:nothing"):
            t.post(f"/api/renderers/{path}", {"udn": udn, **body}, headers=ME)
    t.post("/api/renderers/max_volume", {})
    t.post("/api/renderers/meters", {"udn": "browser:somebody-else-1"}, headers=ME)
    t.get("/api/renderers", headers=ME)
    t.get("/api/settings", headers=ME)


def calibration(t: Run) -> None:
    t.post("/api/browser/select", {"client": CLIENT, "tab": "tab-1", "name": "Test browser"}, headers=ME)
    t.get("/calibration/clicks.wav")
    t.req("HEAD", "/calibration/clicks.wav")
    t.get("/calibration/clicks.wav", headers={"Range": "bytes=0-43"})
    t.get("/api/calibration?token=nothing", headers=ME)
    t.post("/api/calibration/start", headers=ME, secret={"cal": "token"})
    t.get("/api/calibration?token={cal}", headers=ME)
    t.post("/api/calibration/start", headers=ME)
    t.post("/api/calibration/tap", {"token": "{cal}", "at": 1.0}, headers=ME)
    t.post("/api/calibration/tap", {"token": "{cal}", "at": time.time()}, headers=ME)
    t.post("/api/calibration/tap", {"token": "nothing", "at": 1.0}, headers=ME)
    t.post("/api/calibration/tap", {"token": "{cal}"}, headers=ME)
    t.post("/api/calibration/save", {"token": "{cal}"}, headers=ME)
    t.post("/api/calibration/finish", {"token": "{cal}"}, headers=ME)
    t.post("/api/calibration/finish", {"token": "nothing"}, headers=ME)
    t.post("/api/calibration/start", headers={"X-Wax-Client": "other-client-22"})


def devicetest(t: Run) -> None:
    _here(t)
    for udn in ("uuid:nothing", f"browser:{CLIENT}"):
        t.get(f"/api/devicetest?udn={udn}&token=x")
        for cmd, body in (("start", {}), ("start", {"step": "seek"}), ("answer", {"token": "x", "ask": "a", "value": "yes"}), ("answer", {}),
                          ("stop", {"token": "x"}), ("report", {"firmware": "1.0"}), ("reported", {}), ("later", {})):  # fmt: skip
            t.post(f"/api/devicetest/{cmd}", {"udn": udn, **body})
    t.post("/api/devicetest/start", {})
    t.post("/api/devicetest/start", {"udn": "x"}, headers={"X-Forwarded-For": "8.8.8.8"})
    t.get("/api/devicetest")
    for f in ("nothing.flac", "..%2fuser.db", "test.flac"):
        t.get(f"/devicetest/{f}")
        t.req("HEAD", f"/devicetest/{f}")


def podcasts(t: Run) -> None:
    """A feed is read over https from a public address only, so none can be given here: only what is answered without one."""
    for on in (False, True):
        t.post("/api/settings/podcasts", {"on": on})
        for path in ("", "/1", "/1?start=5&new=1", "/episodes/1", "/liked", "/liked?start=x", "/nothing"):
            t.get(f"/api/podcasts{path}")
        for link in ("http://127.0.0.1/feed", "https://127.0.0.1/feed", "https://podcast.invalid/feed", "nonsense", "", None, 5):
            t.post("/api/podcasts/look", {"link": link})
        t.post("/api/podcasts/add", {"found": "nothing"})
        t.post("/api/podcasts/add")
        t.post("/api/podcasts/check")
        t.post("/api/podcasts/1/remove")
        t.post("/api/podcasts/1/restore")
        t.post("/api/podcasts/episodes/1", {"played": True})
        t.post("/api/podcasts/bookmark", {"id": "Mark0123456789abcdef0123456789ab", "episode": 1, "position": 5, "color": "sky", "comment": "here"})
        t.post("/api/podcasts/bookmark", {"id": "Mark0123456789abcdef0123456789ab", "gone": True})
        t.post("/api/podcasts/nothing")
        t.post("/api/like", {"kind": "episode", "id": 1, "liked": True})
    t.get("/media/1000000000000001.mp3")
    t.get("/api/files/1000000000000001.mp3?small=1")
    t.get("/api/files/1000000000000001.mp3?stream=1")
    t.post("/api/settings/podcasts", {"on": False})


def history(t: Run) -> None:
    """What was heard, told later by a client, then the statistics over it."""
    then = int(time.time()) - 5000
    base = {"profile": "main", "track": "Mira Vale/Lantern Weather/01 Paper Boats.flac", "album": "x"}
    lines = [
        {"id": "line-00000000000001", "what": "listen", "at": then, "ended": then + 8, "position": 8, "heard": 8, "outcome": "finished", **base},
        {"id": "line-00000000000002", "what": "listen", "at": then + 100, "ended": then + 101, "position": 1, "heard": 1, "outcome": "skipped", **base,
         "track": "Oskar Lind/Tin Orchard/01 Rust Apple.mp3", "device": "Phone"},
        {"id": "line-00000000000003", "what": "like", "at": then, "kind": "track", "key": base["track"], "on": True, "profile": "main"},
        {"id": "line-00000000000004", "what": "tag", "at": then, "album": "nothing", "tag": "later", "on": True, "profile": "main"},
        {"id": "line-00000000000005", "what": "dance", "at": then, "profile": "main"},
        {"id": "line-00000000000006", "what": "listen", "at": then, "profile": "nobody"},
        {"id": "x", "what": "listen"},
    ]  # fmt: skip
    told = {"server": "{server}", "now": int(time.time()), "before": None, "lines": lines}
    t.post("/api/outbox", told)
    t.post("/api/outbox", told)
    t.post("/api/outbox", told | {"before": "line-never-sent-0001"})
    for body in ({}, told | {"server": "other"}, told | {"lines": "x"}, told | {"lines": lines * 20}):
        t.post("/api/outbox", body)
    t.get("/api/history", keep={"h0": "items.0.id"})
    for query in ("limit=1", "limit=abc", "before=1", "before=x&limit=0", "limit=100000"):
        t.get(f"/api/history?{query}")
    for query in ("", "?days=1", "?days=365", "?days=-1", "?days=x"):
        t.get(f"/api/stats{query}")
    for query in ("", "?days=7", "?days=30&zone=Europe/Paris", "?zone=Nowhere/No&tz=120", "?tz=-99999", "?tz=abc&days=0"):
        t.get(f"/api/stats/listening{query}")
    t.get("/api/stats/library")
    t.get("/api/tracks?sort=played&desc=1&limit=3")
    t.get("/api/tracks?sort=plays&desc=1&limit=3")
    t.get("/api/history/usage")
    t.post("/api/history/999999/play", headers=ME)
    t.post("/api/history/{h0}/play", {"resume": False}, headers=ME)
    t.post("/api/history/{h0}/play", {"resume": True}, headers=ME)


def sets(t: Run) -> None:
    t.get("/api/sets/suggestions")
    ids = "{al_north},{al_south},{al_west}"
    t.get(f"/api/sets/draft?albums={ids}", keep={"ref0": "discs.0.ref"})
    t.get(f"/api/sets/draft?albums={ids}&alone=1")
    t.get("/api/sets/draft?albums={al_north}&alone=1")
    for albums in ("", "999999", "x,y", "{al_north}"):
        t.get(f"/api/sets/draft?albums={albums}")
    discs = [{"id": "{al_north}", "name": "North"}, {"id": "{al_south}", "name": "South"}, {"id": "{al_west}", "name": "West"}]
    for body in ({}, {"title": "x"}, {"title": "x", "discs": "y"}, {"title": "x", "discs": discs[:1]}, {"title": "x", "discs": [{"id": 999999}] * 2}):
        t.post("/api/sets", body)
    t.post("/api/sets", {"title": "The Harbour Box", "artist": "Pell Ashby", "year": 2011, "discs": discs}, keep={"set_album": "album"})
    t.get("/api/albums/{set_album}", secret={"set": "set_id"}, wait=coloured)
    t.get("/api/albums")
    t.get("/api/albums/{al_north}")
    t.get("/api/search?q=north")
    t.post("/api/sets/{set}", {"title": "Harbour, all", "artist": "Pell Ashby", "discs": [{"ref": "{ref0}"}], "merged": True})
    t.post("/api/sets/{set}/ungroup")
    t.get("/api/albums")
    t.post("/api/sets/{set}/restore")
    t.post("/api/sets/{set}/ungroup")
    t.post("/api/sets/{set}/nothing")
    t.post("/api/sets/00000000000000000000000000000000", {"title": "x"})
    t.post("/api/sets/00000000000000000000000000000000/ungroup")
    t.post("/api/sets/short")
    t.post("/api/sets/refuse", {"place": "Pell Ashby/The Harbour Box"})
    t.get("/api/sets/suggestions")
    t.post("/api/sets/allow", {"place": "Pell Ashby/The Harbour Box"})
    t.post("/api/sets/refuse", {})


def files(t: Run) -> None:
    """Scans, folders, removing a duplicate: this changes the music of the run."""

    def rescan():
        t.post("/api/scan", moving=("scan",))
        time.sleep(0.5)
        t.get("/api/status", wait=scanned)

    for server in t.servers:
        server.vars["music"] = str(server.root / "music")
        extra = server.root / "extra"
        shutil.copytree(server.root / "music/Wave Room", extra / "Wave Room Again")
        server.vars["extra"] = str(extra)
    for path, body in (
        ("add", {"path": "/nonexistent"}),
        ("add", {}),
        ("add", {"path": "{music}"}),
        ("add", {"path": "{extra}"}),
        ("add", {"path": "{extra}"}),
    ):
        t.post(f"/api/libraries/{path}", body, moving=("scan", "folders"))
    rescan()
    t.get("/api/libraries")
    t.get("/api/albums")
    t.get("/api/library/duplicates", keep={"dup_keep": "groups.0.albums.0.id", "dup_gone": "groups.0.albums.1.id"})
    t.post("/api/libraries/remove", {"name": "nothing"})
    t.post("/api/libraries/remove", {"name": "extra"}, moving=("scan", "folders"))
    rescan()
    t.get("/api/library/duplicates", keep={"dup_keep": "groups.0.albums.0.id", "dup_gone": "groups.0.albums.1.id"})
    for body in ({}, {"album_id": "x"}, {"album_id": "{dup_gone}", "keep_id": "{dup_gone}"}, {"album_id": 999999, "keep_id": 1}):
        t.post("/api/library/remove/plan", body)
    pair = {"album_id": "{dup_gone}", "keep_id": "{dup_keep}"}
    t.post("/api/library/remove/plan", pair)
    t.post("/api/library/remove", pair | {"confirm": "wrong"})
    t.post("/api/library/remove/batch/plan", {"items": [pair]}, keep={"word": "confirm"})
    for body in ({"items": "x"}, {"items": [1]}, {"items": []}):
        t.post("/api/library/remove/batch/plan", body)
    t.post("/api/library/remove/batch", {"items": [pair], "confirm": "no"})
    t.post("/api/library/remove", pair | {"confirm": "Tin Orchard"}, headers={"X-Forwarded-For": "8.8.8.8"})
    t.post("/api/library/remove", pair | {"confirm": "tin orchard"})
    rescan()
    t.get("/api/library/trash")
    t.get("/api/albums")
    t.post("/api/library/trash/empty", {"confirm": "no"})
    t.post("/api/library/trash/empty", {"confirm": "DELETE"})
    t.get("/api/library/trash")
    # new music, a rename, a file gone
    for server in t.servers:
        root = server.root / "music"
        os.rename(root / "Iris Fenn/Aiff Garden", root / "Iris Fenn/Aiff Garden Moved")
        (root / "lone song.flac").unlink(missing_ok=True)
        shutil.copy2(root / "Wave Room/Plain Wave/01 First Shore.wav", root / "new arrival.wav")
    rescan()
    t.get("/api/library/moved")
    t.get("/api/albums")
    t.get("/api/tracks?sort=title")
    t.get("/api/playlists")
    t.get("/api/liked/tracks")


def backup(t: Run) -> None:
    t.get("/api/backup")
    later = far_from_now()
    for body in ({"keep": 10, "time": later, "include_library": True}, {"keep": 7}, {"time": "x"}, {"keep": "x"}, {"dir": "relative"},
                 {"dir": "/nonexistent/x"}, {"local_on": True, "dir": "", "keep": 30, "drive_on": True, "drive_keep": 5}, {"drive_on": False}, {}):  # fmt: skip
        t.post("/api/backup/settings", body)
    t.post("/api/backup/settings", {"keep": 5}, headers={"X-Forwarded-For": "8.8.8.8"})
    t.get("/api/backup", headers={"X-Forwarded-For": "8.8.8.8"})
    t.post("/api/backup/now", keep={"bk": "backups.0.name"})
    t.get("/api/backup")
    t.get("/api/backup/download/{bk}")
    t.req("HEAD", "/api/backup/download/{bk}", size_moves=True)
    t.get("/api/backup/download/{bk}", headers={"X-Forwarded-For": "8.8.8.8"})
    t.get("/api/backup/download/nothing.zip")
    t.get("/api/backup/download/..%2fuser.db")
    t.post("/api/backup/link", {"name": "{bk}"}, secret={"key": lambda r: r.json["link"].split("key=")[1]})
    t.get("/api/backup/download/{bk}?key={key}")
    t.post("/api/backup/link", {"name": "nothing"})
    for body in ({"client_id": "", "client_secret": ""}, {"client_id": "x", "client_secret": "y"}):
        t.post("/api/backup/drive/client", body)
    t.post("/api/backup/drive/connect")
    t.post("/api/backup/drive/disconnect")
    t.post("/api/backup/nothing")
    t.post("/api/backup/restore", {"name": "{bk}"})
    t.post("/api/backup/restore", {"name": "nothing", "confirm": "RESTORE"})
    t.post("/api/backup/restore", {"where": "drive", "id": "x", "confirm": "RESTORE"})
    t.post("/api/like", {"kind": "track", "id": "{f2}", "liked": True})
    t.post("/api/backup/restore", {"name": "{bk}", "confirm": "RESTORE"})
    for server in t.servers:  # it starts again by itself
        until = time.monotonic() + 15
        while time.monotonic() < until and "starts again\n" not in server.log.read_text(errors="replace"):
            time.sleep(0.1)
        time.sleep(0.5)  # the old one's socket is closed when the new program begins
        while time.monotonic() < until and not listens(server.port):
            time.sleep(0.1)
    for server in t.servers:
        server.turns.clear()
    for server in t.servers:  # the library is the restored one: it has a new id
        server.secrets.pop("library", None)
    t.get("/api/hello", secret={"library": "library"})
    t.get("/api/status", wait=scanned)
    t.get("/api/liked/tracks")
    t.get("/api/playlists")
    t.get("/api/tags")
    t.get("/api/profiles")


def admin(t: Run) -> None:
    """The PIN, and what only an admin may do with it set. Taken away again at the end."""
    token = lambda r: r.json["token"]  # noqa: E731
    cookie = lambda r: r.header("Set-Cookie").split("=", 1)[1].split(";")[0]  # noqa: E731
    t.post("/api/admin/unlock", {"pin": "4821"})
    for pin in ("1111", "1234", "12", "abcd", 4821, None):
        t.post("/api/admin/pin", {"pin": pin})
    t.post("/api/admin/pin", {"pin": "4821"}, headers={"X-Forwarded-For": "8.8.8.8"})
    t.post("/api/admin/pin", {"pin": "4821"}, secret={"cookie": cookie})
    for path in ("/api/status", "/api/profiles", "/api/settings", "/api/setup", "/api/backup", "/api/outside", "/api/log", "/api/discogs", "/api/fs"):
        t.get(path)
    for path, body in (("/api/settings/podcasts", {"on": True}), ("/api/profiles", {"name": "Nope"}), ("/api/libraries/add", {"path": "/x"}),
                       ("/api/backup/now", {}), ("/api/library/trash/empty", {}), ("/api/history/limit", {"mb": 10}), ("/api/outside/switch", {"on": False}),
                       ("/api/like", {"kind": "track", "id": "{t1}", "liked": True}), ("/api/scan-nothing", {})):  # fmt: skip
        t.post(path, body)
    t.post("/api/admin/unlock", {"pin": "0000"})
    t.post("/api/admin/unlock", {"pin": "4821", "token": True}, secret={"token": token})
    admin = {"X-Wax-Admin": "{token}"}
    t.get("/api/status", headers=admin)
    t.get("/api/status", headers={"Cookie": "wax_admin_{myport}={cookie}; other=1"})
    t.get("/api/backup", headers=admin)
    t.get("/api/outside", headers=admin)
    t.get("/api/log", headers=admin, skip_body=True, size_moves=True)
    t.get("/api/log/file", headers=admin, skip_body=True, size_moves=True)
    t.post("/api/profiles", {"name": "Admin made"}, headers=admin, secret={"made2": "made"})
    t.post("/api/profiles/{made2}/remove", headers=admin)
    t.post("/api/admin/lock", headers=admin)
    t.get("/api/status", headers=admin)
    t.post("/api/admin/pin", {"pin": "5937"}, headers=admin)
    t.post("/api/admin/pin", {"pin": "5937", "current": "0000"})
    t.post("/api/admin/pin", {"pin": "59370", "current": "4821", "token": True}, secret={"token": token})
    for _ in range(7):
        t.post("/api/admin/unlock", {"pin": "0001"})
    t.post("/api/admin/unlock", {"pin": "59370"})
    t.post("/api/admin/pin", {"pin": "", "current": "59370"}, headers=admin)
    for server in t.servers:  # the wait after wrong PINs would stay: the file is the way back
        (server.root / "data/admin.json").unlink(missing_ok=True)
    t.get("/api/status")


def outside(t: Run) -> None:
    """The second port, as far as it opens without Google: a device that takes an invitation at home. It needs a PIN of its own part."""
    token = lambda r: r.json["token"]  # noqa: E731
    t.get("/api/outside")
    t.post("/api/outside/switch", {"on": True})
    t.post("/api/admin/pin", {"pin": "7391", "token": True}, secret={"token2": token})
    h = {"X-Wax-Admin": "{token2}"}

    def post(path, body=None, **kw):
        t.post(path, body, headers=h, **kw)

    t.get("/api/outside", headers=h)
    post("/api/outside/switch", {"on": True})
    for name in ("", "127.0.0.1", "nas.local", "music.example.com"):
        post("/api/outside/address", {"host": name})
    post("/api/outside/client", {"client_id": "x", "client_secret": "y"})
    post("/api/outside/client", {"client_id": "invented.apps.googleusercontent.com", "client_secret": "invented-secret"})
    post("/api/outside/people", {"address": "nobody", "profile": "main"})
    post("/api/outside/people", {"address": "friend@example.com", "profile": "nobody"})
    post("/api/outside/people", {"address": "friend@example.com", "profile": "main"})
    post("/api/outside/check")
    post("/api/outside/invite", {"profile": "main"})
    post("/api/outside/switch", {"on": True})
    t.get("/api/hello", door=True)
    for door_path in ("/", "/auth", "/auth/", "/auth/?why=not_listed", "/auth/?why=busy", "/api/status", "/api/albums", "/static/css/app.css", "/auth/me",
                      "/auth/device", "/auth/device?ask=x&device=y", "/auth/callback?state=x&code=y", "/auth/google",
                      "/jam", "/jam/now", "/nothing"):  # fmt: skip
        # the words of Google's sign-in and the question of a device hold random values: their status and headers only
        t.get(door_path, door=True, skip_body="google" in door_path, secret={"state": lambda r: re.search(r"state=([\w-]+)", r.header("Location"))[1],
              "nonce": lambda r: re.search(r"nonce=([\w-]+)", r.header("Location"))[1],
              "challenge": lambda r: re.search(r"code_challenge=([\w-]+)", r.header("Location"))[1],
              "start": lambda r: re.search(r"__Host-wax_start=([\w.-]+)", r.header("Set-Cookie"))[1]})  # fmt: skip
    t.req("HEAD", "/auth/", door=True)
    t.post("/auth/join", {}, door=True)
    t.post("/auth/join", {"secret": "x" * 43, "key": "y" * 43, "device": "Phone"}, door=True)
    t.post("/api/like", {}, door=True)
    t.post("/jam/join", {"code": "x", "name": "y"}, door=True)
    t.post("/api/outside/invite", {"profile": "nobody"}, headers=h)
    t.post("/api/outside/invite", {"profile": "main"}, headers=h, secret={
        "inv_id": "id", "inv_code": "code", "inv_text": "text", "inv_secret": lambda r: re.findall(r"[A-Za-z0-9_-]{43}", r.json["text"])[0]})  # fmt: skip
    key = "k" * 43
    hashed = hashlib.sha256(key.encode()).hexdigest()
    for server in t.servers:
        server.vars["inv_hash"] = hashlib.sha256(str(server.vars.get("inv_secret", "")).encode()).hexdigest()
    t.post("/api/outside/reserve", {"invitation": "x", "key": "y"})
    t.post("/api/outside/reserve", {"invitation": "0" * 64, "key": hashed, "device": "Phone"})
    t.post("/api/outside/reserve", {"invitation": "{inv_hash}", "key": hashed, "device": "Test phone"})
    t.post("/api/outside/reserve", {"code": "12", "invitation": "1" * 64, "key": "2" * 64})
    t.post("/api/outside/reserve", {"code": "00000000", "invitation": "1" * 64, "key": "2" * 64})
    t.post("/auth/join", {"secret": "{inv_secret}", "key": key, "device": "Test phone"}, door=True, secret={"dev": "device"})
    dev = {"X-Wax-Key": key}
    for path in ("/auth/me", "/api/status", "/api/albums", "/api/albums/{al_lantern}", "/api/tracks?limit=3", "/api/search?q=paper", "/api/catalog",
                 "/api/playlists", "/api/profiles", "/api/history?limit=2", "/api/stats", "/api/player", "/api/player/queue", "/api/renderers", "/api/setup",
                 "/api/tags", "/api/labels", "/api/liked/tracks", "/api/podcasts", "/media/{t1}.flac", "/api/files/{t1}.flac", "/art/{art}-300.jpg",
                 "/api/tracks/{t1}/waveform", "/api/settings", "/api/outside", "/api/log", "/api/fs", "/api/backup",
                 "/static/lab/index.html", "/"):  # fmt: skip
        t.get(path, door=True, headers=dev)
    t.post("/api/like", {"kind": "track", "id": "{t2}", "liked": True}, door=True, headers=dev)
    t.post("/api/settings/theme", {"theme": "blue-glow"}, door=True, headers=dev)
    t.post("/api/like", {"kind": "track", "id": "{t2}", "liked": True}, door=True, headers=dev | {"Sec-Fetch-Site": "cross-site"})
    t.get("/api/albums", door=True, headers={"X-Wax-Key": "z" * 43})
    t.post("/api/outside/prove", {"device": "{dev}", "random": "r" * 43, "at": "127.0.0.1:1"})
    t.post("/api/outside/device", {"id": "{dev}", "name": "Renamed"}, headers=h)
    t.post("/api/outside/device", {"id": "nothing", "name": "x"}, headers=h)
    t.get("/api/outside", headers=h)
    t.get("/api/status", headers={"Host": "music.example.com", "Sec-Fetch-Site": "same-origin"})
    t.get("/api/status", headers={"X-Forwarded-For": "8.8.8.8"})
    t.post("/auth/out", door=True, headers=dev)
    t.get("/api/albums", door=True, headers=dev)
    post("/api/outside/idle/remove", {"ids": []})
    post("/api/outside/idle/remove", {"ids": "x"})
    post("/api/outside/invite", {"take_back": "x"})
    post("/api/outside/browsers/remove", {"id": "x"})
    post("/api/outside/browsers/remove", {"all": True})
    post("/api/outside/device", {"remove": True, "id": "{dev}"})
    post("/api/outside/device", {"remove_all": True})
    post("/api/outside/people/remove", {"address": "friend@example.com"})
    post("/api/outside/nothing")
    post("/api/outside/switch", {"on": False})
    post("/api/admin/pin", {"pin": "", "current": "7391"})
    t.get("/api/outside")


def _told(t: Run, label: str) -> None:
    """What the two pretend players were told since the last time, once they are left alone."""
    until, seen = time.monotonic() + 5, None
    while time.monotonic() < until and seen != (seen := [len(s.player.told) + len(s.player.read) for s in t.servers]):
        time.sleep(0.3)
    t.label = label
    for what in ("told", "read"):
        one, two = ([x for x, _ in itertools.groupby(t.normal_text(s, x) for x in getattr(s.player, what))] for s in t.servers)  # said again each second: once
        for n, (x, y) in enumerate(itertools.zip_longest(one, two, fillvalue="nothing")):
            if x != y:
                t.differs(f"the player was {what}, {n + 1} of {len(one)} and {len(two)}", x, y)
                break
        for s in t.servers:
            getattr(s.player, what).clear()


def _settled(t: Run) -> None:
    """The loudness of what was played is measured in the background: until both have all of it."""
    until = time.monotonic() + 15
    while time.monotonic() < until:
        counts = []
        for s in t.servers:
            c = sqlite3.connect(f"file:{s.root}/data/user.db?mode=ro", uri=True)
            counts.append(c.execute("SELECT count(*) FROM album_loudness").fetchone()[0])
            c.close()
        if counts[0] == counts[1]:
            return
        time.sleep(0.5)


def _here(t: Run) -> None:
    """Until the pretend player is found, the search is over and its own description is read: that one in the background, a moment after it is found."""

    def known(r):
        mine = [d for d in r.json.get("renderers", []) if d.get("name", "").startswith("Pretend")]
        return any((d.get("capabilities") or {}).get("gapless") is not None for d in mine) and not r.json.get("searching")

    t.get("/api/renderers", wait=known, within=20, moving=("last_search",))


def device(t: Run) -> None:
    """A player in the house: what it is told, in which order, with which metadata; and what the page is told of it."""
    _here(t)
    udn = "uuid:00000000-0000-0000-0000-00000000face"
    t.post("/api/renderers/select", {"udn": udn})

    def each(**what):
        for s in t.servers:
            for k, v in what.items():
                setattr(s.player, k, v)

    def look(label, seconds=0.9, state=None, at=None):
        """`state`, and `at`, the place in the track: until both say so, 4 s at most; a server that never does says it here and differs."""
        time.sleep(seconds)  # the server looks at the player each second
        _told(t, label)

        def there(r):
            now = r.json.get("transport")
            return (now == state if state else now != "TRANSITIONING") and (at is None or (r.json.get("position") or 0) >= at)

        t.get("/api/player", wait=there, within=4.0)

    def cmd(name, body=None, label=""):
        t.post(f"/api/player/{name}", body)
        look(label or f"after {name} {json.dumps(body)}")

    look("at first")
    cmd("play", {"album_id": "{al_lantern}", "index": 0})
    t.get("/api/player/queue")
    each(rel=2)
    look("it goes on", at=2)
    for name, body in (("pause", {}), ("resume", {}), ("seek", {"position": 1}), ("jump", {"seconds": 1}), ("volume", {"volume": 33}), ("next", {}), ("next", {"skipped": True}),
                       ("previous", {}), ("queue/add", {"track_ids": ["{m1}", "{w1}"], "where": "next"}), ("queue/add", {"track_ids": ["{f1}"]}), ("queue/move", {"pos": 2, "to": 3}),
                       ("queue/remove", {"pos": 2}), ("repeat", {"mode": "one"}), ("repeat", {"mode": "all"}), ("repeat", {"mode": "off"})):  # fmt: skip
        cmd(name, body)
    for _ in range(3):  # gapless: it goes on by itself to what it was given
        each(rel=3)
        look("nearly over", at=3)
        for s in t.servers:
            s.player.finish()
        look("the next one by itself", 2, "PLAYING")  # that a track is over is noticed after up to 1.5 s, in both (measured 27 times in each)
    t.get("/api/player/queue")
    t.get("/api/history?limit=10")
    cmd("sleep", {"after": "track"})
    for s in t.servers:
        s.player.finish()
    look("asleep after the track", 2, "STOPPED")
    cmd("sleep", {})
    for mode in (True, False):
        t.post("/api/renderers/levelling", {"udn": udn, "on": mode})
        cmd("play", {"album_id": "{al_tin}", "index": 0}, f"levelling {mode}")
    t.post("/api/renderers/max_volume", {"udn": udn, "max_volume": 30})
    cmd("volume", {"volume": 80})
    for kind in ("wave", "aiff", "rooms", "side", "ete"):  # each kind of file, and its own metadata
        cmd("play", {"album_id": f"{{al_{kind}}}", "index": 0})
    for action in ("Play", "SetNextAVTransportURI", "Seek", "SetAVTransportURI", "Pause", "SetVolume"):
        each(refuses=action)
        cmd("play", {"album_id": "{al_copper}", "index": 0}, f"it refuses {action}")
        cmd({"Pause": "pause", "Seek": "seek", "SetVolume": "volume"}.get(action, "next"), {"position": 2, "volume": 21}, f"and then, with {action} refused")
        each(refuses="")
    cmd("play", {"album_id": "{al_lantern}", "index": 0})
    each(down=True)
    time.sleep(2)
    t.post("/api/player/pause")
    t.get("/api/player", moving=("error",))
    each(down=False)
    time.sleep(4)
    look("it is back")
    each(uri="http://192.168.1.77/else.mp3", meta="", next="", state="PLAYING", rel=5)
    look("somebody else plays there")
    t.get("/api/playing")
    cmd("pause")
    cmd("play", {"track_ids": ["{t1}"]})
    cmd("stop")
    t.get("/api/renderers", moving=("last_search",))
    t.get("/api/capabilities")
    _settled(t)


def jam(t: Run) -> None:
    """Guests at the port for outside, on the pretend player."""
    _here(t)
    t.post("/api/renderers/select", {"udn": "uuid:00000000-0000-0000-0000-00000000face"})
    t.post("/api/settings/jam", {"on": True})
    t.post("/api/admin/pin", {"pin": "7391", "token": True}, secret={"token2": lambda r: r.json["token"]})
    h = {"X-Wax-Admin": "{token2}"}
    for path, body in (("address", {"host": "music.example.com"}), ("client", {"client_id": "invented.apps.googleusercontent.com", "client_secret": "invented-secret"}),
                       ("people", {"address": "friend@example.com", "profile": "main"}), ("switch", {"on": True})):  # fmt: skip
        t.post(f"/api/outside/{path}", body, headers=h)
    t.get("/api/jam")
    t.post("/api/jam/start", {"name": "Sam"})
    t.post("/api/settings/jam", {"on": True}, headers=h)
    t.get("/api/jam")
    for path in ("/jam", "/jam/page.js", "/jam/page.css", "/jam/now", "/jam/search?q=paper", "/jam/font/michroma.woff2", "/jam/nothing"):
        t.get(path, door=True)
    t.post("/api/player/play", {"album_id": "{al_lantern}", "index": 0})
    time.sleep(1.5)
    clock = ("seconds", "code_seconds", "ends_in")
    code = {"jamcode": lambda r: r.json["address"].split("#")[1]}
    for name in ("", "x" * 21, "Sam \u202e", "Sam"):
        t.post("/api/jam/start", {"name": name}, secret=code, moving=clock)
    t.post("/api/jam/start", {"name": "Twice"}, moving=clock)
    t.get("/api/status", headers=h)

    def guest(n, method, path, body=None, **kw):
        time.sleep(0.55)  # a guest may add two songs a second
        t.req(method, path, body, door=True, headers={"Cookie": f"__Host-wax_jam={{pass{n}}}", "Sec-Fetch-Site": "same-origin"}, moving=clock, **kw)

    def now():
        time.sleep(1.2)
        for n in (1, 2):
            guest(n, "GET", "/jam/now", keep={f"i{k}": f"next.{k}.item" for k in range(6)} | {"playing": "now.item"})
        t.get("/api/jam", moving=clock)
        t.get("/api/player/queue")

    t.post("/jam/look", {"code": "x" * 43}, door=True)
    t.post("/jam/look", {"code": "{jamcode}"}, door=True)
    for n, name in ((1, "Kim"), (2, "Ada ❤"), (3, "Kim"), (4, ""), (5, "a" * 30)):
        t.post("/jam/join", {"code": "{jamcode}", "name": name}, door=True, secret={f"pass{n}": lambda r: re.search(r"__Host-wax_jam=([^;]+)", r.header("Set-Cookie"))[1]})  # fmt: skip
        time.sleep(0.5)
    now()
    words = {f"s{k}": f"songs.{k}.song" for k in range(5)}
    for text in ("", "a", "paper", "harbour", "%_", "été", "zzzz"):
        guest(1, "GET", f"/jam/search?q={text}", **({"keep": words | {"c0": "songs.0.cover"}} if text == "harbour" else {}))
    guest(1, "GET", "/jam/cover/{c0}")
    guest(1, "GET", "/jam/cover/0123456789abcdef")
    for n, song in ((1, "{s0}"), (2, "{s1}"), (1, "{s2}"), (1, "{s3}"), (2, "{s4}"), (2, "nothing"), (1, None), (4, "{s0}")):
        guest(n, "POST", "/jam/add", {"song": song})
    now()
    for s in t.servers:
        s.player.finish()
    time.sleep(2)  # noticed after up to 1.5 s, in both
    now()
    guest(2, "POST", "/jam/take", {"item": "{i0}"})  # whose it is decides
    guest(1, "POST", "/jam/take", {"item": "{i0}"})
    guest(1, "POST", "/jam/take", {"item": "nothing"})
    now()
    guest(1, "POST", "/jam/skip", {"item": "{playing}"})
    t.post("/api/jam/skip", {"on": True}, moving=clock)
    guest(1, "POST", "/jam/skip", {"item": "{playing}"})
    now()
    for path, body in (("name", {"name": "Samira"}), ("name", {"name": ""}), ("skip", {"on": "x"}), ("skip", {"on": False}), ("away", {"guest": 99}), ("away", {"guest": 2}), ("nothing", {})):  # fmt: skip
        t.post(f"/api/jam/{path}", body, secret=code, moving=clock)
    now()
    t.post("/jam/look", {"code": "{jamcode}"}, door=True)
    t.post("/api/jam/code", {}, secret=code, moving=clock)
    t.post("/api/jam/close", {}, moving=clock)
    guest(1, "POST", "/jam/leave", {})
    now()
    t.post("/api/jam/end")
    guest(1, "GET", "/jam/now")
    t.get("/api/player/queue")
    _told(t, "what the player was told during the jam")


def crowd(t: Run) -> None:
    """Twelve browsers at once at each server, each with its own queue, likes and searches; then what each of them has."""
    t.crowded = True
    clients = [f"browser-crowd{n:04d}" for n in range(12)]
    wrong: list = []

    def one(server: Server, n: int) -> None:
        me, rnd = clients[n], random.Random(n)
        ids = [server.vars[k] for k in ("t1", "t2", "m1", "m2", "w1", "w2", "f1", "f2", "a1", "a2")]

        def ask(path, body):
            content = json.dumps(body).encode()
            raw = f"POST {path} HTTP/1.1\r\nHost: 127.0.0.1:{server.port}\r\nX-Wax-Client: {me}\r\nX-Wax-Zone: browser:{me}\r\nContent-Type: application/json\r\nContent-Length: {len(content)}\r\n\r\n".encode() + content
            r = Response(exchange(server.port, raw), 0, "POST")
            server.asked_again[f"POST   {path}  ->  {r.status}"] += 1
            if r.status != 200:
                wrong.append(f"{server.name} {me} {path} {body}: {r.status} {r.body[:100]!r}")

        ask("/api/browser/select", {"client": me, "tab": "tab-1", "name": f"Browser {n}"})
        ask("/api/player/play", {"track_ids": ids, "index": n % len(ids)})
        for _ in range(25):
            what = rnd.randrange(6)
            pos, to = rnd.randrange(8), rnd.randrange(8)
            path, body = [("queue/add", {"track_ids": [rnd.choice(ids)], "where": "next"}), ("queue/add", {"track_ids": [rnd.choice(ids)]}), ("queue/move", {"pos": pos, "to": to}),
                          ("queue/jump", {"pos": pos}), ("repeat", {"mode": rnd.choice(("all", "off"))}), ("next", {})][what]  # fmt: skip
            ask(f"/api/player/{path}", body)
        ask("/api/player/pause", {})

    for server in t.servers:  # one after the other: each has the machine for itself
        people = [threading.Thread(target=one, args=(server, n)) for n in range(len(clients))]
        for p in people:
            p.start()
        for p in people:
            p.join()
    for line in wrong:
        t.differs("refused", line, "")
    for me in clients:
        h = {"X-Wax-Client": me, "X-Wax-Zone": f"browser:{me}"}
        t.get("/api/player/queue", headers=h, size_moves=True)
        t.get("/api/player", headers=h, size_moves=True)
    t.get("/api/playing")


def only_kotlin(t: Run) -> None:
    """What new.txt names: the words in hello, and its routes, which Python is not asked for."""
    t.get("/api/hello")
    two = t.servers[1]
    for name, path in new_features.plain_routes() if "server.py" not in shlex.join(two.how[0]) else ():
        status = Response(exchange(two.port, f"GET {path} HTTP/1.0\r\n\r\n".encode()), 0, "GET").status
        two.asked_again[f"GET    {path}  ->  {status}"] += 1
        if status == 200:
            new_features.TAKEN[f"{name}: GET {path}"] += 1
        else:
            t.differs(f"{path}, a route of new.txt", "(not asked)", status)


def episodes(t: Run) -> None:
    """Podcasts with contents: put into the databases while the servers stand still, as no feed can be read here.

    There are podcasts only on a server that may go online, so both may in this part (`main`), in a network where nobody can be reached. If they were off, both would
    answer 404 to all of it, and nothing would differ: so that is looked at first."""
    t.post("/api/settings/podcasts", {"on": True})
    for server in t.servers:
        if (status := Response(exchange(server.port, b"GET /api/podcasts HTTP/1.0\r\n\r\n"), 0, "GET").status) != 200:
            die(f"{server.name} has no podcasts ({status}): nothing of this part would be compared")
        server.asked_again["GET    /api/podcasts  ->  200"] += 1
    t.get("/api/podcasts")
    now = time.time()
    for server in t.servers:
        server.stop()
        c = sqlite3.connect(server.root / "data/user.db")
        for n, (title, author) in enumerate((("Night Drive", "Mira Vale"), ("Ünder the Wire — 東京", ""))):
            p = c.execute("INSERT INTO podcasts (feed, title, author, about, looked, due) VALUES (?, ?, ?, ?, ?, ?)",
                          (f"https://podcast.invalid/{n}", title, author, "About <it>\n\nmore", int(now) - 60.5, int(now) + 9e6)).lastrowid  # fmt: skip
            for k in range(45):
                e = c.execute("INSERT INTO podcast_episodes (podcast, key, url, title, notes, links, published, duration, seen, place) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                              (p, f"key-{k}", f"https://podcast.invalid/{n}/{k}.mp3", f"{title} {45 - k}: part {45 - k}", "One.\n\nTwo & three.", "https://example.com/a\nhttps://example.com/b",
                               1790000000 - 86400 * k, 0 if k % 7 == 0 else 1800 + k, int(now) - 1000.25, k)).lastrowid  # fmt: skip
                server.vars[f"e{n}_{k}"] = 100_000_000_000 + e  # an episode's number in the API (NUMBERS of server/podcasts.py)
            server.vars[f"p{n}"] = p
            c.execute("INSERT INTO podcast_follows (profile, podcast, since) VALUES ('main', ?, ?)", (p, int(now) - 5000.5))
        c.commit()
        c.close()
        server.start()
    for _ in t.servers:
        t.get("/api/status", wait=scanned, within=20)
    look = ("/api/podcasts", "/api/podcasts/{p0}", "/api/podcasts/{p1}?start=10", "/api/podcasts/{p0}?start=44", "/api/podcasts/{p0}?new=1", "/api/podcasts/{p0}?start=-1", "/api/podcasts/episodes/{e0_0}",
            "/api/podcasts/episodes/{e1_7}", "/api/podcasts/liked", "/api/playlists", "/api/tracks/{e0_0}/waveform", "/api/tracks/{e0_0}/meters")  # fmt: skip

    def all_of_it():
        for path in look:
            t.get(path, wait=lambda r: r.status != 503, within=2)

    all_of_it()
    for k in range(6):
        t.post("/api/like", {"kind": "episode", "id": f"{{e0_{k}}}", "liked": k != 2})
        t.post("/api/podcasts/episodes/{e1_%d}" % k, {"played": k % 2 == 0})
        t.post("/api/podcasts/bookmark", {"id": f"Mark{k:028d}", "episode": f"{{e0_{k % 2}}}", "position": 10.5 * k, "color": ("yellow", "pink", "", "nothing")[k % 4], "comment": "here ✓"})  # fmt: skip
    t.post("/api/podcasts/bookmark", {"id": f"Mark{1:028d}", "episode": "{e0_1}", "position": 99})
    t.post("/api/podcasts/bookmark", {"id": f"Mark{0:028d}", "gone": True})
    t.post("/api/podcasts/bookmark", {"id": "mark-0000000000-0001", "episode": "{e0_1}", "position": 99})  # no id
    only_kotlin(t)
    for server in t.servers:  # what was asked above was done, and not refused by both
        with contextlib.closing(sqlite3.connect(f"file:{server.root / 'data/user.db'}?mode=ro", uri=True)) as c:
            kept = [c.execute(f"SELECT COUNT(*) FROM {x}").fetchone()[0] for x in ("podcast_marks", "podcast_likes", "podcast_places")]
        if kept != [5, 6, 6]:  # one of six marks has a color that there is not; another one is a word that it was taken away
            t.differs(f"{server.name}: marks, likes and places that are kept", [5, 6, 6], kept)
    t.post("/api/playlists", {"name": "Mixed", "track_ids": ["{t1}", "{e0_3}", "{m1}", "{e1_5}"]}, secret={"list": "id"})
    t.get("/api/playlists/{list}")
    hello = json.loads(Response(exchange(t.a.port, b"GET /api/hello HTTP/1.0\r\n\r\n"), 0, "GET").body)
    for s in t.servers:
        s.asked_again["GET    /api/hello  ->  200"] += 1 if s is t.a else 0
    assert hello
    name = {"podcast": "Night Drive", "published": 1790000000 - 86400 * 4}
    lines = [
        {"id": "line-00000000000101", "what": "episode", "at": now - 500, "profile": "main", "podcast": "{p0}", "episode": "{e0_4}", "title": "Night Drive 41: part 41", "published": name["published"], "position": 321.5, "played": False},
        {"id": "line-00000000000102", "what": "like", "at": now - 400, "profile": "main", "kind": "episode", "podcast": "{p0}", "episode": "{e0_4}", "title": "Night Drive 41: part 41", "published": name["published"], "on": True},
        {"id": "line-00000000000103", "what": "bookmark", "at": now - 300, "profile": "main", "mark": "Mark0000000000000000000000000777", "podcast": "{p0}", "episode": "{e0_4}", "title": "Night Drive 41: part 41", "published": name["published"], "position": 12, "color": "blue"},
        {"id": "line-00000000000104", "what": "episode", "at": now - 200, "profile": "main", "podcast": "{p1}", "episode": "{e0_4}", "title": "wrong", "published": 5, "position": 1, "played": False},
    ]  # fmt: skip
    t.post("/api/outbox", {"server": "{server}", "now": now, "before": None, "lines": lines})
    tab = {"client": CLIENT, "tab": "tab-1", "name": "Test browser"}
    t.post("/api/browser/select", tab, headers=ME)
    for body in ({"episode": "{e0_6}"}, {"episode": 5}, {"playlist": "{list}"}, {"track_ids": ["{t1}", "{e1_9}"]}):
        t.post("/api/player/play", body, headers=ME, within=10)
        time.sleep(0.5)
        t.get("/api/player", headers=ME)
        t.get("/api/player/queue", headers=ME)
    for method in ("HEAD", "GET"):  # its publisher cannot be reached from here
        t.req(method, "/media/{e0_6}", headers=ME)
        t.req(method, "/api/files/{e0_6}", headers=ME)
    all_of_it()
    t.post("/api/podcasts/{p1}/remove")
    all_of_it()
    t.post("/api/podcasts/{p1}/restore")
    all_of_it()
    t.post("/api/settings/podcasts", {"on": False})
    all_of_it()


# The order matters: what changes the music or restarts the server comes last.
# And admin comes last: the wait after wrong PINs stays in the server's memory, and would keep `outside` from setting its PIN
SECTIONS = (library, media, static, odd, edits, playlists, profiles, settings, player, calibration, devicetest, podcasts, history, sets, files, backup,
            outside, admin)  # fmt: skip
ONLY_NAMED = (device, jam, crowd, episodes)


def probe_sandbox(work: Path) -> None:
    """The sandbox does what it says, or nothing is started."""
    if LINUX:
        if subprocess.run([sys.executable, "-I", str(HERE / "tools/shut.py"), "--look"], timeout=60).returncode:
            die("other machines can be reached here: start this by tools/shut.py")
        return
    code = """
import socket, sys
def refused(f):
    try:
        f()
    except OSError:
        return True
    return False
u = lambda to: socket.socket(socket.AF_INET, socket.SOCK_DGRAM).sendto(b"x", to)
s = socket.socket(); s.bind(("0.0.0.0", 0)); s.listen()
socket.create_connection(("127.0.0.1", s.getsockname()[1]), timeout=2); s.accept()
open_ = [name for name, f in [("multicast", lambda: u(("239.255.255.250", 1900))), ("mdns", lambda: u(("224.0.0.251", 5353))),
    ("home network", lambda: u(("192.168.1.1", 9))), ("internet", lambda: socket.create_connection(("1.1.1.1", 443), timeout=2)),
    ("names", lambda: socket.getaddrinfo("example.com", 443))] if not refused(f)]
sys.exit("the sandbox lets through: " + ", ".join(open_) if open_ else 0)
"""
    profile = work / "run" / "local-only.sb"
    profile.write_text(SANDBOX)
    done = subprocess.run(["/usr/bin/sandbox-exec", "-f", str(profile), sys.executable, "-I", "-c", code], capture_output=True, text=True, timeout=30)
    if done.returncode:
        die(f"the sandbox does not work, nothing was started: {done.stderr.strip()}")


def report_time(t: Run, rest: list, after: list) -> None:
    ms = lambda values: f"{statistics.median(values) * 1000:8.1f} {max(values) * 1000:8.1f}"  # noqa: E731
    print(f"\n{'route (ms)':44s} {'n':>4s} {'one mid':>8s} {'slowest':>8s} {'two mid':>8s} {'slowest':>8s}")
    for route, (one, two) in sorted(t.times.items()):
        print(f"{route[:44]:44s} {len(one):4d} {ms(one)} {ms(two)}")
    everything = [sum(times, []) for times in zip(*t.times.values(), strict=True)]
    print(f"{'all requests':44s} {len(everything[0]):4d} {ms(everything[0])} {ms(everything[1])}")
    for server, (mem0, cpu0), (mem1, cpu1) in zip(t.servers, rest, after, strict=True):
        u = server.rusage
        print(
            f"{server.name}: at rest {mem0:.0f} MB, {cpu0:.2f} s processor; after the run {mem1:.0f} MB, {cpu1:.2f} s"
            f" (with its ffmpeg runs {u.ru_utime + u.ru_stime:.2f} s, most memory of one process {u.ru_maxrss / (1e3 if LINUX else 1e6):.0f} MB)"
        )


def main() -> int:
    python = f"{shlex.quote(sys.executable)} server.py"
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--one", metavar="CMD", default=python, help="the command of the first server (default: the Python one)")
    p.add_argument("--two", metavar="CMD", default=python, help="the command of the second one (default: the Python one)")
    p.add_argument("--work", metavar="DIR", default=WORK, help=f"for the music and the runs (default {WORK})")
    p.add_argument("--steps", metavar="WORD", action="append", help=f"only the parts with this word: {', '.join(f.__name__ for f in SECTIONS)}; only when named: {', '.join(f.__name__ for f in ONLY_NAMED)}")
    p.add_argument("--time", action="store_true", help="print times for each route, and both servers' memory and processor time")
    args = p.parse_args()
    if not shutil.which("ffmpeg"):
        die("ffmpeg is needed")
    parts = [f for f in SECTIONS if not args.steps or any(w in f.__name__ for w in args.steps)]
    parts += [f for f in ONLY_NAMED if f.__name__ in (args.steps or ())]
    if not parts:
        die("no part has that word")
    sys.stdout.reconfigure(line_buffering=True)
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(2))  # the servers are stopped on the way out
    began = time.monotonic()
    work = Path(args.work).resolve()
    work.mkdir(parents=True, exist_ok=True)
    lock = (work / "lock").open("w")
    try:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError:
        die(f"another run uses {work}")
    source = music(work)
    shutil.rmtree(work / "run", ignore_errors=True)
    (work / "run").mkdir()
    probe_sandbox(work)
    ports = free_ports(4)
    servers: list[Server] = []
    try:
        for n, (name, command) in enumerate((("one", args.one), ("two", args.two))):
            servers.append(Server(name, command, work, source, ports[2 * n], ports[2 * n + 1], device in parts or jam in parts, episodes in parts))
        for server in servers:
            server.vars["myport"] = server.port
        t = Run(servers, quiet=False)
        t.section = "setup"
        setup(t)
        time.sleep(1.0)
        rest = [s.usage() for s in servers]
        for part in parts:
            t.section = part.__name__
            part(t)
            for server in servers:
                if server.proc.poll() is not None:
                    die(f"{server.name} ended in {part.__name__}:\n{server.log.read_text(errors='replace')[-2000:]}")
        # Outlines of tracks that are served are made ahead, as many as there is time for: ask for all, so that both keep the same
        t.section = "the end"
        ids = [
            [x["id"] for x in json.loads(Response(exchange(s.port, b"GET /api/tracks?limit=200 HTTP/1.0\r\n\r\n"), 0, "GET").body)["tracks"]] for s in servers
        ]
        for server in servers:
            server.asked_again["GET    /api/tracks?limit=200  ->  200"] += 1
        for track in ids[0]:
            t.get(f"/api/tracks/{track}/waveform", wait=lambda r: r.status != 503)
        time.sleep(1.0)
        after = [s.usage() for s in servers]
        for server in servers:
            server.stop()
        t.kept()
    finally:
        for server in servers:
            server.stop()
    if args.time:
        report_time(t, rest, after)
    for field, n in new_features.TAKEN.items():
        print(f"new, {n} times: {field}")
    routes.keep()
    (work / f"refused-{'-'.join(args.steps or ['all'])}.txt").write_text("".join(f"{x}\n" for x in t.refused))
    print(f"{len(t.refused)} steps were refused by both, as one of their kind may have to be: {work}/refused-{'-'.join(args.steps or ['all'])}.txt")
    extra = f" (only the first 60 are shown of {t.differences})" if t.differences > 60 else ""
    print(f"{t.steps} steps, {len(t.routes)} routes, {t.differences} differences{extra}, {time.monotonic() - began:.0f} s; logs in {work / 'run'}")
    return 1 if t.differences else 0


if __name__ == "__main__":
    sys.exit(main())
