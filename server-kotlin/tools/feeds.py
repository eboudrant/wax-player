"""Podcasts with a publisher: are they the same in both servers?  In a network that leads nowhere: feeds.sh starts all of this.

feeds.py make FOLDER                       a certificate, a picture and the sound of two episodes, made on the spot
feeds.py serve FOLDER                      the publisher: publisher.py's feeds, and some with a picture, notes and files that can be played
feeds.py ask FOLDER --one COMMAND --two COMMAND [--work FOLDER]   the same steps with both servers, as both.py does them. Python's server is one

A server speaks to public addresses only, by https at port 443, and nothing in it is switched off here: both know the certificate by SSL_CERT_FILE. Links are looked at and
followed, an episode plays long enough to be measured, its file is read whole and in parts, and a feed is looked at again when it has one more. At the end what both keep
is compared, and what the publisher was asked for: each by each server as often as by the other. Then podcasts and albums at the port for outside: for nobody, for a device that was let in,
for somebody who signed in, and for somebody who follows nothing. "N counted, M differ" at the end; exit code 0 when nothing differs."""

import argparse
import collections
import contextlib
import email.utils
import hashlib
import json
import re
import shutil
import sqlite3
import ssl
import subprocess
import sys
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.dont_write_bytecode = True
sys.path[:0] = [str(HERE), str(HERE.parent)]

import both  # noqa: E402
import new_features  # noqa: E402
import publisher  # noqa: E402

NAME = "publisher.example"
SECONDS = 75  # of an episode: it has to play for 30 before it is measured
SOUNDS = {"1.mp3": ("audio/mpeg", ["-c:a", "libmp3lame", "-b:a", "96k"]), "2.m4a": ("audio/mp4", ["-c:a", "aac", "-b:a", "96k", "-movflags", "+faststart"])}


def make(folder: Path) -> None:
    folder.mkdir(parents=True, exist_ok=True)

    def run(*words: str) -> None:
        subprocess.run(words, check=True, cwd=folder, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

    subject = ("-subj", f"/CN={NAME}", "-addext", f"subjectAltName=DNS:{NAME}")
    run("openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "30", *subject, "-keyout", "key.pem", "-out", "cert.pem")
    run("ffmpeg", "-y", "-f", "lavfi", "-i", "testsrc=size=640x640:duration=1", "-frames:v", "1", "picture.png")
    for n, (name, (_, codec)) in enumerate(SOUNDS.items()):
        wave = f"aevalsrc=0.5*sin(2*PI*{330 + 110 * n}*t)*sin(2*PI*t/9):s=44100:d={SECONDS}"
        run("ffmpeg", "-y", "-f", "lavfi", "-i", wave, "-ac", "2", *codec, "-fflags", "+bitexact", "-flags:a", "+bitexact", "-map_metadata", "-1", name)


def rich(folder: Path) -> bytes:
    """A feed as a good publisher makes it."""
    notes = "&lt;p&gt;One &amp;amp; two.&lt;/p&gt;&lt;ul&gt;&lt;li&gt;&lt;a href=\"https://example.com/a?b=1\"&gt;Söngs&lt;/a&gt;&lt;/li&gt;&lt;/ul&gt;"
    items = []
    for n in range(60, 0, -1):
        name, (kind, _) = list(SOUNDS.items())[n % 2]
        size = (folder / name).stat().st_size
        items.append(
            f"<item><title>Night Drive {n}: part — 東京 {n}</title><guid isPermaLink=\"false\">rich-{n}</guid><pubDate>{email.utils.formatdate(1_790_000_000 + n * 86_400)}</pubDate>"
            f"<description>{notes}</description><itunes:duration>00:01:{SECONDS - 60:02d}</itunes:duration>"
            f'<enclosure url="https://{NAME}/rich/{n}/{name}" length="{size}" type="{kind}"/></item>'
        )
    head = (
        f"<title>Night Drive</title><description>{notes}</description><itunes:author>Mira Vale</itunes:author>"
        f'<itunes:image href="https://{NAME}/rich/picture.png"/>'
    )
    return (
        '<?xml version="1.0" encoding="UTF-8"?><rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"><channel>'
        f"{head}{''.join(items)}</channel></rss>"
    ).encode()


def serve(folder: Path) -> None:
    pages = {
        "/rich/feed.xml": ("application/rss+xml", rich(folder)),
        "/rich/picture.png": ("image/png", (folder / "picture.png").read_bytes()),
        "/page": ("text/html", b'<html><head><title>Ours</title><link rel="alternate" type="application/rss+xml" href="/rich/feed.xml"></head></html>'),
        "/empty": ("application/rss+xml", b'<rss version="2.0"><channel><title>Nothing yet</title></channel></rss>'),
    }
    sounds = {name: (kind, (folder / name).read_bytes()) for name, (kind, _) in SOUNDS.items()}
    asked: collections.Counter = collections.Counter()

    class Answers(publisher.Publisher):
        good = 1_000_000  # its feeds stay good here

        def do_GET(self) -> None:
            path = self.path.split("?")[0]
            with (folder / "asked.txt").open("a") as f:
                f.write(f"{self.headers.get('Host')} {self.path} {self.headers.get('Range') or '-'}\n")
            asked[path] += 1
            if path == "/changes":  # both servers ask in turn: each finds the same
                return self.says(200, publisher.feed("changes", 20 + (asked[path] + 1) // 2))
            if path.startswith("/rich/") and path.rpartition("/")[2] in sounds:
                return self.gives(*sounds[path.rpartition("/")[2]])
            if path in pages:
                return self.gives(*pages[path])
            return super().do_GET()

        def gives(self, kind: str, body: bytes) -> None:
            """A file, or a part of it, as a web server does."""
            tag = f'"{hashlib.sha256(body).hexdigest()[:16]}"'
            if self.headers.get("If-None-Match") == tag:
                self.send_response(304)
                self.end_headers()
                return
            m = re.fullmatch(r"bytes=(\d+)-(\d*)", self.headers.get("Range") or "")
            first, last = (int(m[1]), min(int(m[2] or len(body)), len(body) - 1)) if m else (0, len(body) - 1)
            if m and first > last:
                self.send_response(416)
                self.send_header("Content-Range", f"bytes */{len(body)}")
                self.send_header("Content-Length", "0")
                self.end_headers()
                return
            self.send_response(206 if m else 200)
            self.send_header("Content-Type", kind)
            self.send_header("Content-Length", str(last - first + 1))
            self.send_header("Accept-Ranges", "bytes")
            self.send_header("ETag", tag)
            self.send_header("Last-Modified", email.utils.formatdate(1_790_000_000, usegmt=True))
            if m:
                self.send_header("Content-Range", f"bytes {first}-{last}/{len(body)}")
            self.end_headers()
            with contextlib.suppress(OSError):  # who asked went away
                self.wfile.write(body[first : last + 1])

    server = publisher.Server(("0.0.0.0", 443), Answers)  # nosec B104 - in a network that leads nowhere
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(folder / "cert.pem", folder / "key.pem")
    server.socket = context.wrap_socket(server.socket, server_side=True, do_handshake_on_connect=False)
    (folder / "serves").write_text("")
    server.serve_forever()


# ── asking ──


REFUSED = {  # what is refused on purpose, and with what. Any other step has to be answered well, by both: two that refuse agree, and nothing was compared
    r"POST /api/podcasts/(look|add)": {404, 409, 410, 502},
    r"GET /api/files/\{e1\}\.mp3\?(small|stream)=1": {410},  # an mp3 is small enough
    r"(GET|HEAD) /(media|api/files)/\{g1\}\.mp3": {502},  # no sound
    r"GET /(media|api/files)/\{e[12]\}\.\w+": {416},
}


class Steps(both.Run):
    may_refuse = False  # for somebody who has no right to most of it: only that both say the same counts

    def normal_text(self, server, text: str) -> str:
        text = super().normal_text(server, text)
        text = re.sub(r'"marks_turn": [1-9]\d*', '"marks_turn": <made of the moments of its bookmarks>', text)
        return re.sub(r"\bqueues/[0-9a-f]{16}-", "queues/<whose>-", text)  # whose it is: a device's number is made by chance

    def req(self, method, path, *more, **how):
        r = super().req(method, path, *more, **how)
        if (r.status >= 400 or not r.status) and not self.may_refuse and not any(re.fullmatch(route, f"{method} {path}") and r.status in said for route, said in REFUSED.items()):
            self.differs("this has to be answered", r.status, r.body[:200])
        return r


def all_bookmarks(t: both.Run) -> None:
    """What new.txt names `bookmarks_all`, in Kotlin's server alone: as shared/bookmarks_all.md says, and the same bookmarks as the episodes have, which both servers told."""
    two = t.servers[1]
    if "server.py" in " ".join(two.how[0]):
        return

    def get(path: str):
        r = both.Response(both.exchange(two.port, f"GET {path} HTTP/1.0\r\n\r\n".encode()), 0, "GET")
        two.asked_again[f"GET    {path}  ->  {r.status}"] += 1
        return r.json

    told = get("/api/podcasts/bookmarks")
    items = told.get("items", [])
    marks = {e: get(f"/api/podcasts/episodes/{two.vars[e]}").get("marks", []) for e in ("e1", "e2", "g1")}
    liked = (get("/api/podcasts/liked").get("items") or [{}])[0]
    t.label = "all bookmarks, in Kotlin alone"
    for what, good, more in (
        ("five, and no more", (told.get("total"), len(items), told.get("more")) == (5, 5, False), told),
        ("the last made first", [x["added"] for x in items] == sorted((x["added"] for x in items), reverse=True), items),
        ("each as in its episode", all({k: v for k, v in x.items() if k not in ("added", "item", "episode")} in [{k: v for k, v in m.items() if k != "episode"} for m in sum(marks.values(), [])] for x in items), (items, marks)),
        ("each with its own episode", all(x["item"]["id"] == x["episode"] for x in items), items),
        ("its episode as in the liked ones", bool(liked) and all(list(x["item"]) == list(liked) for x in items), (items[:1], liked)),
        ("none on the next page", get("/api/podcasts/bookmarks?start=50") | {"total": 5} == {"total": 5, "items": [], "more": False}, get("/api/podcasts/bookmarks?start=50")),
    ):
        t.steps += 1
        if not good:
            t.differs(what, "(not asked)", more)


def steps(t: both.Run) -> None:
    at = f"https://{NAME}"
    t.post("/api/podcasts/look", {"link": f"{at}/rich/feed.xml"})  # while they are off
    t.post("/api/settings/podcasts", {"on": True})
    t.get("/api/podcasts")

    def look(link: str) -> None:
        t.post("/api/podcasts/look", {"link": link}, secret={"found": "found"})

    for link in (f"{at}/nothing", f"{at}/empty", f"{at}/rich/picture.png", "https://nobody.example/feed", f"{NAME}/page", f"feed://{NAME}/rich/feed.xml", f"http://{NAME}/rich/feed.xml"):
        look(link)
    t.post("/api/podcasts/add", {"found": "{found}"}, keep={"rich": "id"})
    t.post("/api/podcasts/add", {"found": "{found}"})  # the word is used up
    for name in ("good", "changes"):
        look(f"{at}/{name}")
        t.post("/api/podcasts/add", {"found": "{found}"}, keep={name: "id"})
    t.get("/api/podcasts", wait=lambda r: any(p["art_hash"] for p in r.json.get("podcasts", ())), keep={"picture": "podcasts.title=Night Drive.art_hash"})
    for size in ("300", "800"):
        t.get(f"/art/{{picture}}-{size}.jpg")
    t.get("/api/podcasts/{rich}", keep={"e1": "items.1.id", "e2": "items.0.id", "e3": "items.5.id"})
    t.get("/api/podcasts/{rich}?start=50")
    t.get("/api/podcasts/{good}", keep={"g1": "items.0.id"})
    for e in ("e1", "e2", "g1"):
        t.get(f"/api/podcasts/episodes/{{{e}}}")

    # its file: whole, in parts, and one that is no sound
    for e, kind in (("e1", "mp3"), ("e2", "m4a"), ("g1", "mp3")):
        for path in (f"/media/{{{e}}}.{kind}", f"/api/files/{{{e}}}.{kind}"):
            for how in ({}, {"Range": "bytes=0-99"}, {"Range": "bytes=5000-5999"}, {"Range": "bytes=-500"}, {"Range": "bytes=99999999-"}, {"Range": "bytes=nonsense"}):
                t.get(path, headers=how)
            t.req("HEAD", path)
    t.post("/api/settings/small_stream", {"on": True})
    for song in ("w1",):
        for path in (f"/api/files/{{{song}}}.m4a?small=1", f"/api/files/{{{song}}}.mp3?stream=1"):
            t.get(path, wait=lambda r: r.status != 503, within=20)
            t.get(path, headers={"Range": "bytes=1000-1999"}, wait=lambda r: r.status != 503, within=20)
            t.req("HEAD", path)
    t.get("/api/files/{e1}.mp3?small=1")
    t.get("/api/files/{e1}.mp3?stream=1")

    # it plays here, and is measured meanwhile
    me, tab = both.ME, {"client": both.CLIENT, "tab": "tab-1", "name": "Test browser"}
    keep = {f"b_{f}": f for f in ("cmd", "uri", "load", "want")} | {"b_seek": "seek.seq"}
    for server in t.servers:
        server.vars |= {"b_cmd": 0, "b_uri": "", "b_load": 0, "b_seek": 0}

    def sync(state: str, position: float) -> None:
        report = {"state": state, "uri": "{b_uri}", "position": position, "duration": float(SECONDS), "cmd": "{b_cmd}", "load": "{b_load}", "seek": "{b_seek}"}
        t.post("/api/browser/sync", tab | {"report": report}, keep=keep, headers=me)

    t.post("/api/browser/sync", tab | {"report": {}}, keep=keep, headers=me)
    t.post("/api/browser/select", tab, keep=keep, headers=me)
    sync("STOPPED", 0.0)
    t.post("/api/player/play", {"episode": "{e1}", "from_start": True}, headers=me, within=10)
    sync("STOPPED", 0.0)
    began = time.monotonic()
    while (at_ := time.monotonic() - began) < 36:
        sync("PLAYING", round(at_, 1))
        time.sleep(1)
    t.get("/api/player", headers=me, moving=("position",))
    for what in ("waveform", "meters"):
        t.get(f"/api/tracks/{{e1}}/{what}", headers=me, wait=lambda r: r.status == 200, within=40)
    t.post("/api/player/pause", {}, headers=me)
    sync("PAUSED_PLAYBACK", 36.0)

    # what somebody says of them
    for n, (e, where) in enumerate((("e1", 12.5), ("e1", 30), ("e2", 5), ("g1", 1))):
        t.post("/api/podcasts/bookmark", {"id": f"Mark{n:028d}", "episode": f"{{{e}}}", "position": where, "color": ("yellow", "blue")[n % 2], "comment": "here ✓"})
    t.post("/api/like", {"kind": "episode", "id": "{e2}", "liked": True})
    t.post("/api/podcasts/episodes/{e3}", {"played": True})
    now = time.time()
    line = {"at": now - 400, "profile": "main", "podcast": "{rich}", "episode": "{e2}", "title": "Night Drive 60: part — 東京 60", "published": 1_790_000_000 + 60 * 86_400}
    lines = [
        {"id": "line-00000000000201", "what": "episode", **line, "position": 21.5, "played": False},
        {"id": "line-00000000000202", "what": "bookmark", **line, "mark": "Mark0000000000000000000000000777", "position": 12, "color": "pink"},
        {"id": "line-00000000000203", "what": "like", **line, "kind": "episode", "on": False},
    ]
    t.post("/api/outbox", {"server": "{server}", "now": now, "before": None, "lines": lines})
    t.post("/api/playlists", {"name": "Mixed", "track_ids": ["{e1}", "{e2}", "{g1}"]}, secret={"list": "id"})
    t.get("/api/playlists/{list}")
    for path in ("/api/podcasts", "/api/podcasts/{rich}", "/api/podcasts/liked", "/api/podcasts/episodes/{e1}"):
        t.get(path)
    for s in t.servers:
        with contextlib.closing(sqlite3.connect(f"file:{s.root / 'data/user.db'}?mode=ro", uri=True)) as c:
            kept = [c.execute(f"SELECT COUNT(*) FROM {x}").fetchone()[0] for x in ("podcast_marks", "podcast_likes", "podcast_places", "podcast_follows")]
        if kept[0] != 5 or not all(kept):
            t.differs(f"{s.name}: bookmarks, likes, places and podcasts that were kept", "5 and some of each", kept)
    both.only_kotlin(t)
    all_bookmarks(t)

    # an hour later: one feed has one more
    for server in t.servers:
        server.stop()
        with contextlib.closing(sqlite3.connect(server.root / "data/user.db")) as c:
            c.execute("UPDATE podcasts SET looked = looked - 7200")
            c.commit()
        server.start()
    t.get("/api/status", wait=both.scanned, within=20)
    t.post("/api/podcasts/check")
    t.get("/api/podcasts/{changes}", wait=lambda r: r.json.get("episodes", 0) > 22, within=40)
    t.get("/api/podcasts/{changes}?new=1")
    t.post("/api/podcasts/check")  # only now: nothing is asked again
    for path in ("/api/podcasts", "/api/podcasts/{rich}", "/api/podcasts/{good}"):
        t.get(path)
    t.post("/api/podcasts/{good}/remove")
    t.get("/api/podcasts")
    t.post("/api/podcasts/{good}/restore")
    t.get("/api/podcasts")


def from_outside(t: Steps) -> None:
    """The same at the port for outside, where a device was let in, and two people signed in: one who follows these podcasts, and one who follows nothing."""
    import raw

    door = lambda s: both.Response(both.exchange(s.door, b"GET /api/hello HTTP/1.0\r\n\r\n"), 0, "GET").status  # noqa: E731
    t.post("/api/admin/pin", {"pin": raw.PIN, "token": True}, secret={"admin": "token"})
    admin = {"X-Wax-Admin": "{admin}"}
    t.post("/api/profiles", {"name": "Second"}, headers=admin, secret={"second": lambda r: next(p["id"] for p in r.json["profiles"] if p["name"] == "Second")})
    t.post("/api/outside/address", {"host": raw.NAME}, headers=admin)
    t.post("/api/outside/client", {"client_id": "invented.apps.googleusercontent.com", "client_secret": "invented-secret"}, headers=admin)
    for address, profile in (("first@example.com", "main"), ("second@example.com", "{second}")):
        t.post("/api/outside/people", {"address": address, "profile": profile}, headers=admin)
    t.post("/api/outside/switch", {"on": True}, headers=admin)

    def opened() -> None:
        for s in t.servers:
            until = time.monotonic() + 20
            while time.monotonic() < until:
                with contextlib.suppress(OSError):
                    if door(s):
                        s.asked_again["GET    /api/hello  ->  401"] += 1
                        break
                time.sleep(0.2)
            else:
                both.die(f"{s.name} has not opened the port for outside")

    opened()
    key, mark, now = "k" * 43, "0123456789abcdef", int(time.time())
    found = {"inv_id": "id", "inv_code": "code", "inv_text": "text", "inv_secret": lambda r: re.findall(r"[A-Za-z0-9_-]{43}", r.json["text"])[0]}
    t.post("/api/outside/invite", {"profile": "main"}, headers=admin, secret=found)
    t.post("/auth/join", {"secret": "{inv_secret}", "key": key, "device": "A device"}, door=True, secret={"dev": "device"})
    people = {"signed-in-one": "first@example.com", "signed-in-two": "second@example.com"}
    for s in t.servers:  # as if Google had said who they are
        s.stop()
        data = s.root / "data"
        known = json.loads((data / "google-signin.json").read_text())
        known["people"] = [{**p, "number": "1", "mark": mark} for p in known["people"]]
        (data / "google-signin.json").write_text(json.dumps(known))
        kept = {hashlib.sha256(k.encode()).hexdigest(): {"address": a, "mark": mark, "browser": "A browser", "made": now, "used": now} for k, a in people.items()}
        (data / "signed-in.json").write_text(json.dumps({"sessions": kept, "known": {}}))
        s.start()
    t.get("/api/status", wait=both.scanned, within=20)
    opened()

    cookie = lambda k: {"Host": raw.NAME, "Origin": f"https://{raw.NAME}", "Cookie": f"__Host-wax_session={k}"}  # noqa: E731
    everybody = (("nobody", {}), ("a device", {"X-Wax-Key": key}), ("signed in", cookie("signed-in-one")), ("somebody else", cookie("signed-in-two")))
    for n, (who, way) in enumerate(everybody):
        t.section, t.may_refuse = f"outside, {who}", who in ("nobody", "somebody else")
        get = lambda path, way=way, **more: t.get(path, door=True, headers=way | more.pop("headers", {}), **more)  # noqa: E731
        post = lambda path, body=None, way=way, **more: t.post(path, body, door=True, headers=way | more.pop("headers", {}), **more)  # noqa: E731

        def only_at_home(path, body=None, post=post) -> None:
            """What nobody may do from outside, whoever they are."""
            before, t.may_refuse = t.may_refuse, True
            r = post(path, body)
            t.may_refuse = before
            if r.status not in (401, 403):
                t.differs("this is only there at home", r.status, r.body[:200])

        for path in ("/auth/me", "/api/hello", "/api/podcasts", "/api/podcasts/{rich}", "/api/podcasts/{rich}?start=50", "/api/podcasts/{changes}?new=1", "/api/podcasts/liked",
                     "/api/podcasts/episodes/{e1}", "/api/podcasts/episodes/{e2}", "/art/{picture}-300.jpg", "/api/playlists", "/api/playlists/{list}",
                     "/api/tracks/{e1}/waveform", "/api/tracks/{e1}/meters", "/api/albums", "/api/albums/{al_lantern}", "/api/catalog", "/api/tracks?limit=5"):  # fmt: skip
            get(path)
        for path in ("/api/files/{e1}.mp3", "/api/files/{e2}.m4a", "/media/{e1}.mp3", "/api/files/{t1}.flac", "/media/{t1}.flac"):
            get(path)
            for part in ("bytes=0-99", "bytes=5000-5999", "bytes=-500"):
                get(path, headers={"Range": part})
            t.req("HEAD", path, door=True, headers=way)
        for song in ("w1",):  # the other kinds in the sample are small enough as they are: there is none of them
            get(f"/api/files/{{{song}}}.m4a?small=1", wait=lambda r: r.status != 503, within=20)
            get(f"/api/files/{{{song}}}.mp3?stream=1", wait=lambda r: r.status != 503, within=20)
            get(f"/api/files/{{{song}}}.mp3?stream=1", headers={"Range": "bytes=1000-1999"}, wait=lambda r: r.status != 503, within=20)
            t.req("HEAD", f"/api/files/{{{song}}}.mp3?stream=1", door=True, headers=way)
        # what somebody does there
        only_at_home("/api/podcasts/look", {"link": f"https://{NAME}/good?{n}"})
        only_at_home("/api/podcasts/add", {"found": "nothing"})
        post("/api/podcasts/bookmark", {"id": f"Out{n}{0:028d}", "episode": "{e1}", "position": 20 + n, "color": "green", "comment": who})
        post("/api/podcasts/bookmark", {"id": f"Out{n}{1:028d}", "episode": "{e2}", "position": 30 + n})
        post("/api/podcasts/bookmark", {"id": f"Out{n}{1:028d}", "gone": True})
        post("/api/podcasts/episodes/{e2}", {"played": n % 2 == 0})
        post("/api/like", {"kind": "episode", "id": "{e1}", "liked": True})
        post("/api/like", {"kind": "track", "id": "{t1}", "liked": True})
        at = time.time() - 100
        line = {"id": f"line-0000000000030{n}", "what": "episode", "at": at, "profile": "main", "podcast": "{rich}", "episode": "{e3}", "title": "x", "published": 5, "position": 33.5, "played": False}
        post("/api/outbox", {"server": "{server}", "now": at + 100, "before": None, "lines": [line]})
        only_at_home("/api/podcasts/check")
        for what in ("remove", "restore"):
            post(f"/api/podcasts/{{good}}/{what}")
        client = f"browser-outside{n}"
        me, tab = {"X-Wax-Client": client, "X-Wax-Zone": f"browser:{client}"}, {"client": client, "tab": "tab-1", "name": "A browser"}
        keep = {f"b_{f}": f for f in ("cmd", "uri", "load", "want")} | {"b_seek": "seek.seq"}
        for s in t.servers:
            s.vars |= {"b_cmd": 0, "b_uri": "", "b_load": 0, "b_seek": 0}
        post("/api/browser/sync", tab | {"report": {}}, keep=keep, headers=me)
        post("/api/browser/select", tab, keep=keep, headers=me)
        for what in ({"episode": "{e2}", "at": 5}, {"album_id": "{al_lantern}", "index": 1}, {"playlist": "{list}"}):
            post("/api/player/play", what, headers=me, within=10)
            for state, position in (("STOPPED", 0.0), ("PLAYING", 1.0), ("PLAYING", 2.0)):
                report = {"state": state, "uri": "{b_uri}", "position": position, "duration": 8.0, "cmd": "{b_cmd}", "load": "{b_load}", "seek": "{b_seek}"}
                post("/api/browser/sync", tab | {"report": report, "compressed": n % 2 == 0}, keep=keep, headers=me)
            get("/api/player", headers=me)
            get("/api/player/queue", headers=me)
        post("/api/player/pause", {}, headers=me)
        for path in ("/api/podcasts", "/api/podcasts/liked", "/api/podcasts/episodes/{e1}", "/api/podcasts/episodes/{e3}", "/api/liked/tracks"):
            get(path)
        two = t.servers[1]
        if "server.py" not in " ".join(two.how[0]):  # Kotlin alone: who may ask sees their own bookmarks, and nobody else's
            heads = "".join(f"{k}: {v}\r\n" for k, v in ({"Host": raw.NAME} | way).items())
            r = both.Response(both.exchange(two.door, f"GET /api/podcasts/bookmarks HTTP/1.1\r\n{heads}Connection: close\r\n\r\n".encode()), 0, "GET")
            two.asked_again[f"outside GET    /api/podcasts/bookmarks  ->  {r.status}"] += 1
            t.steps += 1
            t.label = f"all bookmarks, {who}"
            told = (r.status, [i["comment"] for i in r.json.get("items", [])][:1] if r.status == 200 else None, r.json.get("total"))
            want = {"nobody": (401, None, None), "a device": (200, [who], 6), "signed in": (200, [who], 7), "somebody else": (200, [], 0)}[who]
            if told != want:
                t.differs("the bookmarks of whoever asks", want, told)
    t.section, t.may_refuse = "feeds", False


def ask(folder: Path, one: str, two: str, work: Path) -> int:
    import tls

    if found := tls.closed():
        print("the network is OPEN, nothing is started: " + ", ".join(found))
        return 2
    until = time.monotonic() + 60
    while not (folder / "serves").exists():
        if time.monotonic() > until:
            print("the publisher does not answer")
            return 2
        time.sleep(0.2)
    source, work = both.music(work), work / "feeds"
    shutil.rmtree(work / "run", ignore_errors=True)
    (work / "run").mkdir(parents=True)
    both.SETTINGS |= {"SSL_CERT_FILE": str(folder / "cert.pem"), "UPDATE_CHECK": "0"}
    (folder / "asked.txt").write_text("")
    ports, servers = both.free_ports(4), []
    try:
        servers += [both.Server(n, c, work, source, ports[2 * i], ports[2 * i + 1], online=True) for i, (n, c) in enumerate((("one", one), ("two", two)))]
        t = Steps(servers, quiet=False)
        t.section = "setup"
        both.setup(t)
        t.section = "feeds"
        steps(t)
        from_outside(t)
        time.sleep(1.0)
        for s in servers:
            if s.proc.poll() is not None:
                both.die(f"{s.name} ended:\n{s.log.read_text(errors='replace')[-2000:]}")
            s.stop()
        t.kept()
    finally:
        for s in servers:
            s.stop()
    t.section, t.label = "the publisher", "what was asked for"
    often = collections.Counter((folder / "asked.txt").read_text().splitlines())
    for line, n in sorted(often.items()):
        t.steps += 1
        if n % 2:
            t.differs("by one server more often than by the other", line, n)
    for field, n in new_features.TAKEN.items():
        print(f"new, {n} times: {field}")
    both.routes.keep()
    print(f"the publisher was asked {sum(often.values())} times, for {len(often)} things")
    print(f"{t.steps} counted, {t.differences} differ")
    return 1 if t.differences else 0


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("what", choices=("make", "serve", "ask"))
    p.add_argument("folder", type=Path)
    p.add_argument("--one")
    p.add_argument("--two")
    p.add_argument("--work", type=Path, default=Path(both.WORK))
    a = p.parse_args()
    sys.stdout.reconfigure(line_buffering=True)
    if a.what == "ask":
        return ask(a.folder.resolve(), a.one, a.two, a.work.resolve())
    (make if a.what == "make" else serve)(a.folder.resolve())
    return 0


if __name__ == "__main__":
    sys.exit(main())
