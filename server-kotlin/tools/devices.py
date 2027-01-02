"""What both.py leaves out, as it needs a player with more than UPnP: devices.sh starts this, in a container without a network.

devices.py --one COMMAND --two COMMAND [--work FOLDER] [--parts "standby source remove devicetest calibration"]

Each server has a fake player of its own, at 192.168.88.2 and 192.168.89.3, which speaks UPnP (port 8050) and StreamMagic (port 80) and is found as a real one is. It has a
standby, a volume in dB, and other sources with covers. It writes down what it is told, word by word: both servers have to say the same, in the same order.
    standby      on and off, by the page, by its remote, by the sleep timer; music that wakes it; its volume, its meters; a player that does not do as it is told
    source       a radio plays there: what the page is told, its cover, and the page's buttons
    remove       albums that are there twice go into the trash, several at once: what is left, and what is in the trash, file by file
    devicetest   the test of a device, answered as somebody would who hears well, or badly, or who stops it
    calibration  taps along with the clicks
A step that should be answered is red when both refuse it, and one that should be refused when it is answered. "N counted, M differ" at the end."""

import argparse
import concurrent.futures
import contextlib
import fcntl
import hashlib
import html
import http.server
import itertools
import json
import re
import shutil
import socket
import sqlite3
import struct
import sys
import threading
import time
import urllib.parse
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.dont_write_bytecode = True
sys.path[:0] = [str(HERE), str(HERE.parent)]

import both  # noqa: E402
import new_features  # noqa: E402

NUMBER = "00000000-0000-0000-0000-00000000face"
UDN = f"uuid:{NUMBER}"
HOSTS = {"one": "192.168.88.2", "two": "192.168.89.3"}  # private addresses, on this container's own loopback interface: a cover is fetched from no other kind


# ── the player ──


def lives_at(host: str, n: int) -> None:
    """Gives this machine one more address, which leads nowhere else. Needs CAP_NET_ADMIN, in a container without a network."""
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
        fcntl.ioctl(s, 0x8916, struct.pack("16sH2s4s8s", f"lo:{n}".encode(), socket.AF_INET, b"", socket.inet_aton(host), b""))  # SIOCSIFADDR


def seconds(text: str) -> float:
    h, m, s = text.split(":")
    return int(h) * 3600 + int(m) * 60 + float(s)


class Streamer(both.Player):
    """both.py's fake player with StreamMagic beside it. Its time stands still, or `runs`."""

    def __init__(self, host: str):
        self.host = host
        self.uri = self.next = self.meta = self.next_meta = self.refuses = ""
        self.state, self.rel, self.volume, self.down = "NO_MEDIA_PRESENT", 0, 20, False
        self.told, self.read = [], []
        self.power = True
        self.stuck = ""  # "deaf": it says yes and does nothing; "refuses": it says no
        self.fixed = False  # its volume is turned off in its own settings
        self.source: dict | None = None  # what it plays from somewhere else
        self.sinks = ("audio/flac", "audio/mpeg", "audio/wav", "audio/x-aiff")  # a report knows no more kinds than these
        self.runs, self.since, self.guard = False, 0.0, threading.Lock()
        http.server.ThreadingHTTPServer.__init__(self, (host, 8050), Upnp)
        self.magic = http.server.ThreadingHTTPServer((host, 80), Magic)
        self.magic.daemon_threads = True
        self.magic.player = self
        for server in (self, self.magic):
            threading.Thread(target=server.serve_forever, args=(0.05,), daemon=True).start()

    def title(self, what: str = "title") -> str:
        m = re.search(rf"<dc:{what}[^>]*>([^<]*)<", self.meta)
        return html.unescape(m[1]) if m else ""

    def long(self) -> float:
        m = re.search(r'duration="([\d:.]+)"', self.meta)
        return seconds(m[1]) if m else 4.0

    def length(self) -> str:
        if not self.runs:
            return super().length()
        n = int(self.long()) if self.uri else 0
        return f"{n // 3600}:{n // 60 % 60:02d}:{n % 60:02d}"

    def go_on(self) -> None:
        """Where it is by now."""
        with self.guard:
            while self.runs and self.state == "PLAYING":
                at = time.monotonic() - self.since
                if at < self.long():
                    self.rel = int(at)
                    return
                self.since += self.long()
                self.finish()

    def answer(self, action: str, args: dict) -> dict | None:
        self.go_on()
        if action == "GetProtocolInfo" and self.sinks:
            return {"Source": "", "Sink": ",".join(f"http-get:*:{m}:*" for m in self.sinks)}
        if action == "SetVolume":  # as the real one does: half of what UPnP says
            self.told.append(f"{action} {json.dumps(args)}")
            self.volume = int(args["DesiredVolume"]) // 2
            return {}
        said = super().answer(action, args)
        if said is not None and action in ("Play", "Seek", "SetAVTransportURI"):
            self.since = time.monotonic() - self.rel
            if action == "Play":
                self.source = None
        return said

    def asleep(self, on: bool) -> None:
        self.power = on
        if not on:
            self.state, self.rel, self.source = "STOPPED" if self.uri else "NO_MEDIA_PRESENT", 0, None

    def smoip(self, path: str, asked: dict[str, str], words: str) -> tuple[int, dict]:
        """(status, data) of its own API. What only asks is not written down: how often is a matter of moments."""
        self.go_on()
        if asked:
            self.told.append(words)
        if path == "system/info":
            return 200, {"name": "Pretend & Söhne", "model": "Pretender", "udn": NUMBER, "versions": [{"component": "service-pack", "version": "1.2.3"}]}
        if path == "system/power":
            if self.stuck == "refuses":
                return 500, {}
            if not self.stuck:
                self.asleep(asked.get("power") == "ON")
            return 200, {}
        if path == "zone/state":
            if "volume_percent" in asked:
                self.volume = int(asked["volume_percent"])
            level = {"pre_amp_mode": False} if self.fixed else {"pre_amp_mode": True, "volume_percent": self.volume, "volume_db": round(-60 + 0.6 * self.volume, 1)}
            return 200, {"power": self.power, "source": "MEDIA_PLAYER", "mute": False, **level}
        if path == "zone/play_state":
            if self.source:
                return 200, self.source
            state = {"PLAYING": "play", "PAUSED_PLAYBACK": "pause", "TRANSITIONING": "connecting"}.get(self.state, "stop")
            about = {"title": self.title(), "artist": self.title("creator"), "duration": int(self.long()) if self.uri else 0}
            return 200, {"state": state, "position": self.rel, "metadata": {"class": "stream.media.upnp", "source": "MEDIA_PLAYER", "name": "Media Player", **about}}
        if path == "zone/play_control":
            if self.stuck == "refuses":
                return 400, {}
            what = asked.get("action", "")
            if self.source:
                if what in ("pause", "play", "stop"):
                    self.source = {**self.source, "state": what}
                elif what in ("next", "previous"):
                    self.source = {**self.source, "metadata": {**self.source["metadata"], "title": f"The {what} one"}}
            elif self.uri and what in ("pause", "play"):
                self.state = {"pause": "PAUSED_PLAYBACK", "play": "PLAYING"}[what]
            return 200, {}
        return 404, {}


def heads(request: http.server.BaseHTTPRequestHandler) -> str:
    return " ".join(sorted(f"{k}:{v}" for k, v in request.headers.items() if k.lower() != "host"))


class Magic(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *_):
        pass

    def do_GET(self):
        player = self.server.player
        path, _, query = self.path.partition("?")
        if player.down or not path.startswith("/smoip/"):
            self.close_connection = True
            return
        status, data = player.smoip(path.removeprefix("/smoip/"), dict(urllib.parse.parse_qsl(query)), f"{self.command} {self.path} {heads(self)}")
        body = json.dumps({"zone": "ZONE1", "path": path.removeprefix("/smoip"), "data": data}).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    do_POST = do_GET


PICTURES: dict[str, tuple[int, str, bytes]] = {}  # name -> how its cover is answered


class Upnp(both.PlayerAnswers):
    def do_GET(self):
        if self.path.startswith("/art/"):
            self.server.read.append(f"{self.command} {self.path} {heads(self)}")
            name = self.path.rpartition("/")[2]
            status, kind, body = PICTURES.get(name, (404, "text/plain", b"nothing"))
            self.send_response(status)
            if status == 302:
                self.send_header("Location", body.decode())
                body = b""
            self.send_header("Content-Type", kind)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            with contextlib.suppress(OSError):  # who asked had enough
                self.wfile.write(body)
            return None
        if self.path.endswith("/description.xml"):
            self.path = "/description.xml"
        return super().do_GET()


# ── the steps ──


BEEPS = r"((?:flac|mp3|wav|aiff|hires)-)[2-5](-\d+)"  # a sound of the device test: how many beeps it is each time is drawn by chance


class Steps(both.Run):
    refused_on_purpose: bool | None = False

    def normal_text(self, server, text: str) -> str:
        return re.sub(BEEPS, r"\1<n>\2", super().normal_text(server, text))

    def data_folder(self, server) -> dict:
        return {name: kept for name, kept in super().data_folder(server).items() if "-<n>-" not in name}

    def req(self, method, path, *more, **how):
        r = super().req(method, path, *more, **how)
        if self.refused_on_purpose is not None and (not 0 < r.status < 400) != self.refused_on_purpose:
            self.differs("this has to be refused" if self.refused_on_purpose else "this has to be answered", r.status, r.body[:200])
        return r

    @contextlib.contextmanager
    def refusing(self, sure: bool = True):
        """In here each step has to be refused; with sure=False it may be, or not: only that both say the same counts."""
        before, self.refused_on_purpose = self.refused_on_purpose, True if sure else None
        try:
            yield
        finally:
            self.refused_on_purpose = before

    def sure(self, what: str, good: dict | bool, more="") -> None:
        """Something that is so, in each server by itself: {server: whether}."""
        self.steps += 1
        self.label = what
        wrong = [s for s, x in good.items() if not x] if isinstance(good, dict) else [] if good else ["both"]
        if wrong:
            self.differs(f"this is not so: {', '.join(wrong)}", more, "")


def each(t: Steps, **what) -> None:
    for s in t.servers:
        for k, v in what.items():
            setattr(s.player, k, v(s) if callable(v) else v)


def steady(now) -> bool:
    return now.get("transport") != "TRANSITIONING"


def playing(now) -> bool:
    return now.get("transport") == "PLAYING" and not now.get("external")


def sleeps(now) -> bool:
    return now.get("standby") is True


def look(t: Steps, label: str, there=steady, wait: float = 1.3, within: float = 8.0) -> None:
    """What the players were told, and what the page is told, once `there` says so."""
    time.sleep(wait)
    both._told(t, label)
    t.get("/api/player", wait=lambda r: bool(there(r.json)), within=within)
    both._told(t, f"{label}, a moment later")


def cmd(t: Steps, name: str, body=None, there=steady, label: str = "") -> None:
    t.post(f"/api/player/{name}", body or {})
    look(t, label or f"after {name} {json.dumps(body or {})}", there)


def renderers(t: Steps) -> None:
    t.get("/api/renderers", moving=("last_search",))


def device(t: Steps, what: str, **body) -> None:
    """A change of this player's settings, which answers with all players."""
    t.post(f"/api/renderers/{what}", {"udn": UDN, **body}, moving=("last_search",))


def power(t: Steps, on: bool, label: str) -> None:
    device(t, "power", on=on)
    look(t, label, lambda now: now.get("standby") is not on)
    t.sure(f"{label}: it is {'on' if on else 'asleep'}", {s.name: s.player.power == on for s in t.servers})


def standby(t: Steps) -> None:
    both._here(t)
    for on in (False, True):  # nobody has chosen it yet
        device(t, "power", on=on)
        both._told(t, f"power {on}, before anybody plays there")
        t.sure(f"power {on} was done", {s.name: s.player.power == on for s in t.servers})
        renderers(t)
    device(t, "select")
    look(t, "chosen")
    cmd(t, "play", {"album_id": "{al_lantern}", "index": 1}, playing)
    each(t, rel=3)
    look(t, "it goes on", lambda now: now.get("position", 0) >= 3)
    cmd(t, "volume", {"volume": 40}, lambda now: now.get("volume") == 40)
    t.sure("its volume is set as it shows it", {s.name: s.player.volume == 40 for s in t.servers})
    power(t, False, "off while it plays")
    renderers(t)
    t.get("/api/playing")
    t.get("/api/player/queue")
    with t.refusing(False):
        cmd(t, "volume", {"volume": 10}, sleeps, "its volume while it is asleep")
    cmd(t, "resume", {}, playing, "music wakes it, and goes on where it was")
    t.sure("it is awake", {s.name: s.player.power for s in t.servers})
    power(t, False, "off once more")
    cmd(t, "play", {"album_id": "{al_wave}", "index": 0}, playing, "another album wakes it")
    each(t, rel=2)
    look(t, "two seconds of it", lambda now: now.get("position", 0) >= 2)
    for s in t.servers:
        s.player.asleep(False)
    look(t, "its remote has sent it to sleep", sleeps)
    power(t, True, "on again by the page")
    cmd(t, "resume", {}, playing, "and on")
    cmd(t, "sleep", {"after": "track"}, label="the sleep timer: after this track")
    for s in t.servers:
        s.player.finish()
    look(t, "the track is over", sleeps, 2)
    t.sure("the timer sent it to sleep", {s.name: not s.player.power for s in t.servers})
    t.get("/api/history?limit=10")
    power(t, True, "on after the timer")
    for minutes in (10, 120, 0):
        device(t, "idle_sleep", minutes=minutes)
    with t.refusing():
        for minutes in (7, True, "10", None, -1):
            device(t, "idle_sleep", minutes=minutes)
        t.post("/api/renderers/power", {"udn": "uuid:nobody", "on": True})
        t.post("/api/renderers/power", {"on": True})
        each(t, stuck="refuses")
        device(t, "power", on=False)
        both._told(t, "a player that says no")
        each(t, stuck="deaf")
        device(t, "power", on=False)  # it is waited for, 12 seconds
        both._told(t, "a player that says yes and does nothing")
    each(t, stuck="")
    look(t, "after those")

    for body in ({"delay_ms": 120}, {"power_w": 100, "sensitivity": 80}, {"delay_ms": -2000, "power_w": 5000, "sensitivity": 130}, {}, {"delay_ms": 0, "power_w": 50, "sensitivity": 100}):
        device(t, "meters", **body)
        t.get("/api/player")
    with t.refusing():
        for body in ({"delay_ms": 2001}, {"power_w": 0}, {"sensitivity": 49}, {"delay_ms": "x"}, {"sensitivity": None}):
            device(t, "meters", **body)
    cmd(t, "play", {"album_id": "{al_tin}", "index": 0}, playing)
    each(t, volume=55)
    look(t, "its own knob", lambda now: now.get("volume") == 55)
    device(t, "max_volume", max_volume=30)
    cmd(t, "volume", {"volume": 80}, lambda now: now.get("volume") == 30, "more than it may")
    t.sure("never louder than it may", {s.name: s.player.volume == 30 for s in t.servers})
    device(t, "max_volume", max_volume=100)
    for on in (True, False):
        device(t, "levelling", on=on)
        cmd(t, "play", {"album_id": "{al_lantern}", "index": 0}, playing, f"levelling {on}")
        cmd(t, "volume", {"volume": 25}, label=f"levelling {on}, its volume")
    each(t, fixed=True)
    look(t, "its volume is turned off in its own settings", lambda now: now.get("can_volume") is False)
    renderers(t)
    with t.refusing(False):
        cmd(t, "volume", {"volume": 12}, label="and somebody tries")
    each(t, fixed=False)
    look(t, "and on again", lambda now: now.get("can_volume") is True, within=20)
    for s in t.servers:  # a new start of the server finds it again, asleep
        s.player.asleep(False)
        s.stop()
        s.start()
    both._here(t)
    look(t, "after a new start", sleeps, 2, 15)
    power(t, True, "on after a new start")


def radio(title: str, art: str, **more):
    """A source for each server's own player: its cover lies there."""

    def made(s) -> dict:
        about = {"class": "stream.radio", "source": "IR", "name": "Internet Radio", "station": "Harbour FM", "title": title, "artist": "Ada Quill", "encoding": "AAC"}
        return {"state": "play", "position": 61, "metadata": {**about, "art_url": art.replace("{house}", s.player.host), **more}}

    return made


def source(t: Steps) -> None:
    made = t.servers[0].root.parent / "radio.png"
    both.picture(made, "orange", 64)
    good = made.read_bytes()
    PICTURES.update(
        {
            "radio.png": (200, "image/png", good),
            "moved.png": (302, "text/plain", b"/art/radio.png"),
            "page.png": (200, "text/html", b"<html>no picture</html>"),
            "wrong.png": (200, "image/png", b"no picture at all"),
            "typed.png": (200, "application/octet-stream", good),
            "large.png": (200, "image/png", good + b"\0" * 6_000_000),
        }
    )
    covers = [*(f"http://{{house}}:8050/art/{name}" for name in (*PICTURES, "gone.png")), "", "ftp://{house}/x.png", "file:///etc/passwd", "http://127.0.0.9:1/x.png"]
    for s in t.servers:  # the page's key of a cover is made of its address, which holds the player's
        for n, c in enumerate(covers):
            if c:
                s.secrets[f"cover{n}"] = hashlib.sha1(c.replace("{house}", s.player.host).encode(), usedforsecurity=False).hexdigest()[:12]
    device(t, "select")
    cmd(t, "play", {"album_id": "{al_lantern}", "index": 0}, playing)
    with t.refusing():
        t.get("/api/player/art")  # ours plays: there is none
    cmd(t, "pause", {}, lambda now: now.get("transport") == "PAUSED_PLAYBACK")
    time.sleep(8)  # a pause of ours settles first
    title = lambda want: lambda now: (now.get("now") or {}).get("title") == want  # noqa: E731
    for n, cover in enumerate(covers):
        each(t, source=radio(f"Song {n}", cover))
        look(t, f"a radio with the cover {cover or '(none)'}", title(f"Song {n}"), within=12)
        with contextlib.nullcontext() if cover.endswith("radio.png") else t.refusing(not cover.endswith("moved.png")):
            t.get(f"/api/player/art?v={n}")
            t.req("HEAD", f"/api/player/art?v={n}")
        both._told(t, f"who asked for the cover {cover}")
    each(t, source=radio("All day", covers[0]))
    look(t, "the radio", title("All day"))
    renderers(t)
    t.get("/api/playing")
    t.get("/api/events", until=b"\n\n")
    state = lambda want: lambda now: (now.get("now") or {}).get("state") == want  # noqa: E731
    cmd(t, "pause", {}, label="the radio is paused: what the page has then is our song, which waits under it")
    t.sure("the radio was paused", {s.name: s.player.source and s.player.source["state"] == "pause" for s in t.servers}, [s.player.source for s in t.servers])
    cmd(t, "resume", {}, label="and Play")
    each(t, source=radio("Shared", covers[0], name="Spotify", playback_source="A friend", station="", duration=200))
    look(t, "another source, with a name of who plays", title("Shared"))
    cmd(t, "play", {"album_id": "{al_rooms}", "index": 1}, playing, "our music in its place")
    t.sure("the radio is over", {s.name: s.player.source is None for s in t.servers})
    each(t, uri="", meta="", next="", next_meta="", state="NO_MEDIA_PRESENT", rel=0, source=radio("Nothing of ours is loaded", covers[0]))
    look(t, "a radio, and nothing of ours is loaded", title("Nothing of ours is loaded"))
    does = lambda what, want: t.sure(f"the radio {what}", {s.name: s.player.source and want in json.dumps(s.player.source) for s in t.servers}, [s.player.source for s in t.servers])  # noqa: E731
    cmd(t, "pause", {}, state("pause"))
    does("is paused", '"state": "pause"')
    cmd(t, "resume", {}, state("play"))
    does("goes on", '"state": "play"')
    cmd(t, "next", {}, title("The next one"))
    does("has gone on to the next one", "The next one")
    cmd(t, "previous", {}, title("The previous one"))
    does("has gone back", "The previous one")
    cmd(t, "volume", {"volume": 22}, lambda now: now.get("volume") == 22)
    with t.refusing(False):
        cmd(t, "seek", {"position": 5})
        each(t, stuck="refuses")
        for name in ("next", "previous", "pause"):
            cmd(t, name, {}, label=f"it says no to {name}")
        each(t, stuck="")
        cmd(t, "stop", {})
    each(t, source=radio("Nothing of ours is loaded", covers[0]))
    look(t, "the radio, before the night", title("Nothing of ours is loaded"))
    power(t, False, "off while the radio plays")
    power(t, True, "on again")
    each(t, source=radio("Morning", covers[0]))
    look(t, "the radio once more", title("Morning"))
    each(t, source=lambda s: {**s.player.source, "state": "stop"})
    look(t, "it ends by itself", lambda now: not now.get("external"))
    each(t, source=None)
    t.get("/api/history?limit=10")


# ── albums that are there twice ──


COPIES = ("Mira Vale/Lantern Weather", "Iris Fenn/Aiff Garden", "Nine Kettles/Copper Tides")  # beside Tin Orchard, which the sample music has twice
TRASH = ".wax-trash/"


def more_music(work: Path) -> Path:
    given, made = both.music(work), work / "devices-music"
    shutil.rmtree(made, ignore_errors=True)
    shutil.copytree(given, made)
    for album in COPIES:
        shutil.copytree(made / album, made / "Copies" / album.rpartition("/")[2])
    (made / "Copies/Lantern Weather/cover.jpg").write_bytes(b"\xff\xd8\xff\xe0 a picture beside it")
    (made / "Copies/Lantern Weather/rip.log").write_text("a log\n")
    return made


def files(t: Steps, s) -> dict[str, str]:
    """Every file below the music folder, by its name without the second in the trash."""
    root = s.root / "music"
    return {
        t.normal_text(s, p.relative_to(root).as_posix()): hashlib.sha1(p.read_bytes(), usedforsecurity=False).hexdigest()
        for p in sorted(root.rglob("*"))
        if p.is_file()
    }


def same_files(t: Steps, what: str) -> list[dict[str, str]]:
    one, two = found = [files(t, s) for s in t.servers]
    t.steps += 1
    t.label = f"the files, {what}"
    if one != two:
        t.differs("what is where", sorted(set(one.items()) - set(two.items()))[:4], sorted(set(two.items()) - set(one.items()))[:4])
    return found


def rows(s, db: str, what: str) -> list:
    with contextlib.closing(sqlite3.connect(f"file:{s.root / 'data' / db}?mode=ro", uri=True)) as c:
        return c.execute(what).fetchall()


def remove(t: Steps) -> None:
    short = {"tin": "Oskar Lind/Tin Orchard", "lantern": COPIES[0], "aiff": COPIES[1], "copper": COPIES[2]}
    for s in t.servers:
        albums = {folder: n for n, folder in rows(s, "library.db", "SELECT id, folder FROM albums")}
        songs = sorted((path, n) for n, path in rows(s, "library.db", "SELECT id, path FROM tracks"))
        for name, folder in short.items():
            begins = lambda start: next((n for f, n in sorted(albums.items()) if f == start or f.startswith(f"{start}/")), 0)  # noqa: E731
            s.vars[f"keep_{name}"], s.vars[f"gone_{name}"] = begins(folder), begins(f"Copies/{folder.rpartition('/')[2]}")
        for name, folder in (("song", "Copies/Lantern Weather/"), ("song2", "Copies/Aiff Garden/")):
            s.vars[name] = next((n for p, n in songs if p.startswith(folder)), 0)
    numbers = [f"{k}_{x}" for k in ("keep", "gone") for x in short] + ["song", "song2"]
    t.sure("every album is there twice", {s.name: all(s.vars[k] for k in numbers) for s in t.servers}, [{k: s.vars[k] for k in numbers} for s in t.servers])
    t.get("/api/library/duplicates")
    # what somebody did with the copies: it has to go over to the ones that stay
    t.post("/api/like", {"kind": "track", "id": "{song}", "liked": True})
    t.post("/api/like", {"kind": "album", "id": "{gone_aiff}", "liked": True})
    t.post("/api/albums/{gone_lantern}/tags", {"tags": ["evening", "sea"]})
    t.post("/api/playlists", {"name": "Of copies", "track_ids": ["{song}", "{song2}", "{t1}"]}, secret={"copies": "id"})
    pair = lambda x: {"album_id": f"{{gone_{x}}}", "keep_id": f"{{keep_{x}}}"}  # noqa: E731
    three = [pair(x) for x in ("tin", "lantern", "aiff")]
    before = same_files(t, "before")
    t.post("/api/library/remove/batch/plan", {"items": three}, keep={"word": "confirm"})
    with t.refusing():
        for word in ("remove 3", "REMOVE 2", "", "DELETE"):
            t.post("/api/library/remove/batch", {"items": three, "confirm": word})
        for one_more in (
            three[0],  # twice
            {"album_id": "{keep_tin}", "keep_id": "{gone_tin}"},  # both would go
            {"album_id": "{al_wave}", "keep_id": "{al_ete}"},  # no copies of each other
            {"album_id": 999999, "keep_id": "{keep_tin}"},
            {"album_id": "{keep_copper}", "keep_id": "{keep_copper}"},
        ):
            t.post("/api/library/remove/batch/plan", {"items": [*three, one_more]})
            t.post("/api/library/remove/batch", {"items": [*three, one_more], "confirm": "REMOVE 4"})
        t.post("/api/library/remove/batch", {"items": [], "confirm": "REMOVE 0"})
        t.post("/api/library/remove/batch", {"items": three, "confirm": "REMOVE 3"}, headers={"X-Forwarded-For": "8.8.8.8"})
        for mode in (0o555, 0o755):
            for s in t.servers:
                (s.root / "music/Copies/Aiff Garden").chmod(mode)
            if mode == 0o555:  # one that cannot be moved, and none is
                t.post("/api/library/remove/batch", {"items": three, "confirm": "REMOVE 3"})
    t.sure("nothing was moved by any of these", {s.name: files(t, s) == b for s, b in zip(t.servers, before, strict=True)})

    def read_again() -> None:
        time.sleep(0.5)
        t.post("/api/scan", moving=("scan",))
        t.get("/api/status", wait=both.scanned, within=30, moving=("regrouped",))  # another number when it is read after a change: by how often it was read
        time.sleep(0.5)

    t.post("/api/library/remove/batch", {"items": three, "confirm": "{word}"})
    after = same_files(t, "after three were removed")
    trash = [sorted(n for n in x if n.startswith(TRASH)) for x in after]
    print(f"  in the trash: {trash[1]}", flush=True)
    pairs = list(zip(t.servers, after, before, strict=True))
    t.sure("nothing is lost", {s.name: sorted(a.values()) == sorted(b.values()) for s, a, b in pairs})
    t.sure("9 songs, and what lay beside them, are in the trash", {s.name: sum(n.endswith((".mp3", ".flac", ".aiff")) for n in x) == 9 and len(x) >= 11 for s, x in zip(t.servers, trash, strict=True)}, trash)
    t.sure("those that stay are where they were", {s.name: all(a.get(n) == h for n, h in b.items() if not n.startswith("Copies/")) for s, a, b in pairs})
    read_again()
    for path in ("/api/albums", "/api/library/duplicates", "/api/library/trash", "/api/library/moved", "/api/liked/tracks", "/api/playlists/{copies}", "/api/tags",
                 "/api/albums/{keep_lantern}", "/api/albums/{keep_aiff}", "/api/stats/library"):  # fmt: skip
        t.get(path)
    with t.refusing():
        t.post("/api/library/remove/batch", {"items": three, "confirm": "REMOVE 3"})  # they are gone
    # a copy that is made of links to the other one's files
    for s in t.servers:
        linked = s.root / "music/Links/Copper Tides"
        linked.mkdir(parents=True)
        for f in sorted((s.root / "music/Nine Kettles/Copper Tides").rglob("*.flac")):
            (linked / f"{f.parent.name} {f.name}").symlink_to(f)
    read_again()
    t.get("/api/library/duplicates")
    kept = same_files(t, "with links")
    for s in t.servers:
        s.vars["linked"] = next((n for n, folder in rows(s, "library.db", "SELECT id, folder FROM albums") if folder.startswith("Links/")), 0)
    t.sure("the links are an album of their own", {s.name: s.vars["linked"] for s in t.servers})
    with t.refusing():
        for gone, keep in (("linked", "keep_copper"), ("keep_copper", "linked")):
            t.post("/api/library/remove/batch", {"items": [{"album_id": f"{{{gone}}}", "keep_id": f"{{{keep}}}"}], "confirm": "REMOVE 1"})
        t.post("/api/library/trash/empty", {"confirm": "delete"})
    t.sure("links and what they lead to are as they were", {s.name: files(t, s) == k for s, k in zip(t.servers, kept, strict=True)})
    t.post("/api/library/remove/batch", {"items": [pair("copper")], "confirm": "REMOVE 1"})
    same_files(t, "after an album of two discs was removed")
    t.post("/api/library/trash/empty", {"confirm": "DELETE"})
    left = same_files(t, "after the trash was emptied")
    t.sure("the trash is empty", {s.name: not any(n.startswith(TRASH) for n in x) for s, x in zip(t.servers, left, strict=True)})
    t.sure("and the music is there", {s.name: all(x.get(n) == h for n, h in b.items() if not n.startswith("Copies/")) for s, x, b in zip(t.servers, left, before, strict=True)})
    t.get("/api/library/trash")
    read_again()
    t.get("/api/albums")


# ── the test of a device ──


def plain_ask(s, method: str, path: str, body=None) -> both.Response:
    """What a page asks again and again: not one of the steps, and not compared in the log."""
    data = b"" if body is None else json.dumps(body).encode()
    more = "" if body is None else f"Content-Type: application/json\r\nContent-Length: {len(data)}\r\n"
    r = both.Response(both.exchange(s.port, f"{method} {path} HTTP/1.1\r\nHost: 127.0.0.1:{s.port}\r\nConnection: close\r\n{more}\r\n".encode() + data), 0, method)
    s.asked_again[f"{method:6s} {path}  ->  {r.status}"] += 1
    return r


def hears(s, kind: str, how: str) -> str:
    """The answer of somebody at the page."""
    if kind in ("beeps", "again"):
        m = re.search(r"/\w+-([2-5])-\d+\.", s.player.uri)
        return "9" if how == "badly" or not m else m[1]
    good = {"paused": "yes", "pitch": "high", "ready": "play", "steady": "steady", "quieter": "yes", "screen": "yes", "standby": "yes"}
    bad = {"paused": "no", "pitch": "low", "ready": "play", "steady": "gap", "quieter": "no", "screen": "none", "standby": "no"}
    return (bad if how == "badly" else good)[kind]


def page(s, how: str, step: str = "", stop_at: str = "") -> dict:
    """One test from its start to its end, as a page follows it: what it was asked, and the end."""
    r = plain_ask(s, "POST", "/api/devicetest/start", {"udn": UDN, **({"step": step} if step else {})})
    if r.status != 200:
        return {"start": r.status, "said": r.json}
    token, asked, seen = r.json["token"], [], []
    s.secrets["run"] = token
    path = f"/api/devicetest?{urllib.parse.urlencode({'udn': UDN, 'token': token})}"
    until = time.monotonic() + 240
    while time.monotonic() < until:
        now = plain_ask(s, "GET", path).json
        if now["state"] != "running":
            return {"asked": asked, "steps": seen, "end": {k: v for k, v in now.items() if k not in ("token", "sound", "ask")}}
        if now["step"] not in seen:
            seen.append(now["step"])
        if stop_at and now["step"] == stop_at:
            plain_ask(s, "POST", "/api/devicetest/stop", {"udn": UDN, "token": token})
        elif now["ask"]:
            kind = now["ask"]["kind"]
            asked.append(f"{now['step']}: {kind}")
            plain_ask(s, "POST", "/api/devicetest/answer", {"udn": UDN, "token": token, "ask": now["ask"]["id"], "value": hears(s, kind, how)})
        time.sleep(0.3)
    return {"asked": asked, "steps": seen, "end": "it never ended"}


def beeps(text: str) -> str:
    """How many beeps it is each time is drawn by chance, and so is how long they take."""
    text = re.sub(BEEPS, r"\1<n>\2", text)
    return re.sub(r'duration=(?:\\?")?[\d:.]+(?:\\?")?', "duration=<long>", text) if "-<n>-" in text else text


def devicetest(t: Steps) -> None:
    device(t, "select")
    cmd(t, "play", {"album_id": "{al_ete}", "index": 0}, playing)
    cmd(t, "volume", {"volume": 40}, lambda now: now.get("volume") == 40)
    cmd(t, "pause", {}, lambda now: now.get("transport") == "PAUSED_PLAYBACK")
    with t.refusing():
        t.get("/api/devicetest?udn=x&token=y")
        t.post("/api/devicetest/start", {"udn": "uuid:nobody"})
        t.post("/api/devicetest/start", {"udn": UDN}, headers={"X-Forwarded-For": "8.8.8.8"})
    with t.refusing(False):
        t.post("/api/devicetest/report", {"udn": UDN})  # nothing was tested yet
    each(t, runs=True)
    both._told(t, "before the test")
    heard: set[str] = set()
    for how, step, stop_at in (("well", "", ""), ("badly", "", ""), ("well", "volume", ""), ("badly", "seek", ""), ("well", "gapless", ""), ("well", "stop", ""), ("well", "", "pause")):
        with concurrent.futures.ThreadPoolExecutor(2) as pool:
            ends = list(pool.map(lambda s, how=how, step=step, stop_at=stop_at: page(s, how, step, stop_at), t.servers))
        name = f"the test of a device, heard {how}{f', only {step}' if step else ''}{f', stopped at {stop_at}' if stop_at else ''}"
        t.steps, t.label = t.steps + 1, name
        if ends[0] != ends[1]:
            t.differs("how it went", *(json.dumps(x, ensure_ascii=False) for x in ends))
        want = "stopped" if stop_at else "done"
        t.sure(f"{name}: it came to its end", {s.name: isinstance(x.get("end"), dict) and x["end"]["state"] == want for s, x in zip(t.servers, ends, strict=True)}, ends)
        print(f"  {name}: {json.dumps(ends[1].get('end', ends[1]), ensure_ascii=False)[:420]}", flush=True)
        time.sleep(2)
        for what in ("told", "read"):
            lists = []
            for s in t.servers:
                lines = [beeps(t.normal_text(s, x)) for x in getattr(s.player, what)]
                heard |= {m[0] for x in s.player.told for m in re.finditer(r"/devicetest/[\w.-]+", x)}
                if what == "read":  # the head of a file of beeps says how long it is
                    lines = [re.sub(r" [0-9a-f]{40}$|'(?i:content-(?:length|range)): [^']*'|(?<=-)\*/\* bytes=[\d/-]+", "", x) for x in lines]
                lists.append([x for x, _ in itertools.groupby(lines)])
            for n, (x, y) in enumerate(itertools.zip_longest(*lists, fillvalue="nothing")):
                if x != y:
                    t.label = name
                    t.differs(f"the player was {what}, {n + 1} of {len(lists[0])} and {len(lists[1])}", x, y)
                    break
            print(f"    {what}: {len(lists[0])} and {len(lists[1])}", flush=True)
        for s in t.servers:
            s.player.told.clear()
            s.player.read.clear()
        t.sure(f"{name}: the volume is as it was", {s.name: s.player.volume == 40 for s in t.servers}, [s.player.volume for s in t.servers])
        renderers(t)
    each(t, runs=False)
    for path in sorted(heard):  # the sounds that both have made
        if all((s.root / "data/devicetest" / path.rpartition("/")[2]).is_file() for s in t.servers):
            t.get(path)
            t.req("HEAD", path)
            t.get(path, headers={"Range": "bytes=100-299"})
    t.post("/api/devicetest/report", {"udn": UDN, "firmware": "1.2.3"})
    for what in ("reported", "later"):
        t.post(f"/api/devicetest/{what}", {"udn": UDN}, moving=("last_search",))
    look(t, "after all tests")


def calibration(t: Steps) -> None:
    lead = float(re.search(r"^LEAD\b[^=]*= ([\d.]+)", (both.PROJECT / "server/calibrate.py").read_text(), re.M)[1])
    device(t, "select")
    each(t, runs=True)

    def listens(s) -> dict:
        r = plain_ask(s, "POST", "/api/calibration/start", {})
        if r.status != 200:
            return {"start": r.status, "said": r.json}
        token = r.json["token"]
        s.secrets["clicks"] = token
        until = time.monotonic() + 10
        while "clicks" not in s.player.uri or s.player.state != "PLAYING":
            if time.monotonic() > until:
                return {"start": "nothing plays", "uri": s.plain(s.player.uri)}
            time.sleep(0.05)
        taps = []
        for n in range(1, 15):  # somebody hears each click 150 ms late
            time.sleep(max(0.0, s.player.since + lead + n + 0.15 - time.monotonic()))
            taps.append(plain_ask(s, "POST", "/api/calibration/tap", {"token": token, "at": time.time()}).status)
        plain_ask(s, "GET", f"/api/calibration?token={token}")
        end = plain_ask(s, "POST", "/api/calibration/finish", {"token": token})
        kept = plain_ask(s, "POST", "/api/calibration/save", {"token": token})
        moments = ("token", "position", "precision_ms")
        return {"taps": taps, "end": end.status, "keys": sorted(end.json), "state": end.json.get("state"), "delay": end.json.get("delay_ms"), "save": kept.status,
                "saved": kept.json.get("delay_ms"), "why": kept.json.get("error"), "said": {k: v for k, v in end.json.items() if k not in moments and not isinstance(v, (int, float))}}  # fmt: skip

    with concurrent.futures.ThreadPoolExecutor(2) as pool:
        ends = list(pool.map(listens, t.servers))
    print(f"  calibration: {json.dumps(ends)[:900]}", flush=True)
    t.steps, t.label = t.steps + 1, "taps along with the clicks"
    about = [{k: v for k, v in x.items() if k not in ("delay", "saved")} for x in ends]
    if about[0] != about[1]:
        t.differs("how it went", *map(json.dumps, about))
    t.sure("a delay was measured and kept", {s.name: x.get("save") == 200 and x["delay"] == x["saved"] is not None for s, x in zip(t.servers, ends, strict=True)}, ends)
    if all(isinstance(x.get("delay"), (int, float)) for x in ends):  # the fake counts in whole seconds, and both tapped by themselves
        t.sure("much the same delay", abs(ends[0]["delay"] - ends[1]["delay"]) <= 120, [x["delay"] for x in ends])
    each(t, runs=False)
    time.sleep(2)
    both._told(t, "what the player was told for the clicks")
    device(t, "meters", delay_ms=0)


PARTS = (standby, source, remove, devicetest, calibration)


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--one", default=f"{sys.executable} server.py")
    p.add_argument("--two", default=f"{sys.executable} server.py")
    p.add_argument("--work", type=Path, default=Path(both.WORK))
    p.add_argument("--parts", default=" ".join(f.__name__ for f in PARTS))
    a = p.parse_args()
    parts = [f for f in PARTS if f.__name__ in a.parts.split()]
    if set(a.parts.split()) - {f.__name__ for f in PARTS} or not parts:
        both.die(f"no such part: {a.parts}")
    sys.stdout.reconfigure(line_buffering=True)
    work = a.work.resolve()
    (work / "run").mkdir(parents=True, exist_ok=True)
    both.probe_sandbox(work)
    exchange = both.exchange
    both.exchange = lambda *x, **how: exchange(*x, **{"timeout": 30.0, **how})  # a player that does not wake up is waited for
    given, work = more_music(work), work / "devices"
    shutil.rmtree(work / "run", ignore_errors=True)
    (work / "run").mkdir(parents=True)
    ports, servers = both.free_ports(4), []
    try:
        for n, (name, command) in enumerate((("one", a.one), ("two", a.two))):
            lives_at(HOSTS[name], n + 1)
            player = Streamer(HOSTS[name])
            both.SETTINGS |= {"RENDERER_HOSTS": player.host, "RENDERER_FILTER": "", "PUBLIC_HOST": "127.0.0.1"}
            s = both.Server(name, command, work, given, ports[2 * n], ports[2 * n + 1])
            s.player = player
            s.secrets["house"] = player.host
            servers.append(s)
        t = Steps(servers, quiet=False)
        t.section = "setup"
        both.setup(t)
        for part in parts:
            began, steps, differ = time.monotonic(), t.steps, t.differences
            t.section = part.__name__
            part(t)
            for s in servers:
                if s.proc.poll() is not None:
                    both.die(f"{s.name} ended in {part.__name__}:\n{s.log.read_text(errors='replace')[-2000:]}")
            print(f"{part.__name__}: {t.steps - steps} steps, {t.differences - differ} differences, {time.monotonic() - began:.0f} s", flush=True)
        both._settled(t)
        time.sleep(1.0)
        for s in servers:
            s.stop()
        t.kept()
    finally:
        for s in servers:
            s.stop()
    for field, n in new_features.TAKEN.items():
        print(f"new, {n} times: {field}")
    both.routes.keep()
    print(f"{t.steps} counted, {t.differences} differ")
    return 1 if t.differences else 0


if __name__ == "__main__":
    sys.exit(main())
