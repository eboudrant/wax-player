#!/usr/bin/env python3
"""Made-up paths, ranges and headers, some 35,000: do two servers answer them the same?

    python3 paths.py --one PORT --two PORT [--door-one PORT --door-two PORT] [--token FILE]

The words, what is compared and how it is told are raw.py's. Everything is made here, from a fixed seed, so each run asks the same:
- every route of the server as it is, with every method, from everybody (see `people`);
- the same routes bent: %-escapes (also double and broken ones), dots, slashes, backslashes, upper case, control characters, very long ones,
  signs that look like others, odd numbers and questions (see BENDS);
- paths put together from words by chance; Range, If-Range and If-None-Match of every kind; Host, Origin and the headers of proxies; cookies.

Nothing that is asked changes anything: it is read, or it is a POST whose body is refused. So the order does not matter, and WORKERS programs ask at
the same time. Both servers close the connection after each answer, so each request has one of its own.

SHARE=2/6 in the environment: the second of six machines. The first one has the other tools (pair.py), and the five behind it a fifth of these each: together everything, once.
"""

import concurrent.futures
import os
import random
import re
import sys
import urllib.parse

import new_features
import raw

# What differs and is meant to: as raw.KNOWN
DIGIT = "a digit that is none for int(), such as a 1 in a circle: isdigit() lets it through, Python ends in an error, Kotlin takes it for a very large number"
KNOWN: tuple[tuple[str, str, str], ...] = (
    (r".*/api/stats(/listening)?\?(.*&)?days=\d{10,}", r'body: \{"days": \d{10,}(, .*) \|\| \{"days": 2147483647\1$', raw.DAYS),
    (r".*/api/stats(/listening)?\?(.*&)?days=\d{25,}", r"first line: HTTP/1.0 (404|500) .* \|\| HTTP/1.0 200 OK", raw.DAYS),
    (r".*[?&](days|limit|offset)=(%E2%91%A0|%C2%B2|\xe2\x91\xa0|\xc2\xb2)", r"first line: HTTP/1.0 500 .* \|\| HTTP/1.0 200 OK", DIGIT),
    (
        r".*/api/albums/\d{19,}/covers",
        r'body: \{"candidates": \[\], "error": "Python int too large to convert to SQLite INTEGER"\} \|\| \{"candidates": \[\], "error": ".* does not fit in a Long"\}$',
        "the wording of the error for an album id beyond 2^63 (server-kotlin/README.md, Large numbers)",
    ),
)

SEED = 20270101
WORKERS = 6  # fewer than a person may have answers at once at the door
AT_ONCE = 200  # requests that a worker is given

READ = """
/ /index.html /api/hello /api/status /api/setup /api/profiles /api/albums /api/albums/{album} /api/albums/999999 /api/albums/{album}/covers
/api/albums/{album}/details /api/tracks /api/tracks?sort=title&desc=1&limit=2&offset=1 /api/tracks/{song}/waveform /api/tracks/{song}/meters
/api/tracks/1000000000000001/meters /api/catalog /api/search?q=song /api/search?q=song&liked=1&tag=x /api/tags /api/labels /api/liked/tracks
/api/history /api/history?limit=1&before=5 /api/history/usage /api/stats /api/stats?days=7 /api/stats/library /api/stats/listening?days=7&tz=60
/api/playing /api/renderers /api/events /api/player /api/player/queue /api/player/art /api/playlists /api/playlists?track={song}&deleted=1
/api/playlists/0000000000000000000 /api/podcasts /api/podcasts/1 /api/podcasts/liked /api/podcasts/episodes/1 /api/settings /api/settings/jam
/api/settings/podcasts /api/settings/small_stream /api/libraries /api/library/duplicates /api/library/moved /api/library/trash /api/fs /api/log
/api/log/file /api/backup /api/backup/download/nothing.zip /api/update /api/update/notes /api/outside /api/discogs /api/jam /api/sets/suggestions
/api/sets/draft?albums={album} /api/devicetest?udn=x&token=y /api/calibration?token=z /api/covers/image?u=x /api/capabilities /api/nothing /api /mcp
/media/{song}.wav /media/{song} /media/1000000000000001.mp3 /api/files/{song}.wav /api/files/{song} /api/files/1000000000000001.mp3
/calibration/clicks.wav /devicetest/x.wav /art/abc-300.jpg /art/0123456789abcdef-600.jpg /static/js/api.js /static/css/app.css /static/lab/
/static/lab /static/lab/index.html /static/index.html /static/js /static/vendor /static/nothing.js /static/../server.py
/auth /auth/ /auth?why=not_listed /auth/google /auth/callback?state=x&code=y /auth/device /auth/me /auth/nothing
/jam /jam/page.js /jam/page.css /jam/font/michroma.woff2 /jam/font/barlow-700.woff2 /jam/now /jam/search?q=x /jam/cover/0123456789abcdef /jam/nothing
""".split()
POSTED = """
/api/admin/lock /api/admin/pin /api/admin/unlock /api/albums/{album}/cover /api/albums/{album}/cover/reset /api/albums/{album}/cover/upload
/api/albums/{album}/details /api/albums/{album}/info/refresh /api/albums/{album}/tags /api/albums/{album}/titles /api/albums/{album}/titles/find
/api/backup/drive/client /api/backup/drive/connect /api/backup/drive/disconnect /api/backup/link /api/backup/now /api/backup/restore
/api/backup/settings /api/browser/bye /api/browser/select /api/browser/sync /api/calibration/finish /api/calibration/save /api/calibration/start
/api/calibration/tap /api/devicetest/answer /api/devicetest/later /api/devicetest/report /api/devicetest/reported /api/devicetest/start
/api/devicetest/stop /api/discogs/forget /api/discogs/token /api/history/1/play /api/history/limit /api/jam/away /api/jam/close /api/jam/code
/api/jam/end /api/jam/name /api/jam/skip /api/jam/start /api/libraries/add /api/libraries/remove /api/library/remove /api/library/remove/batch
/api/library/remove/batch/plan /api/library/remove/plan /api/library/trash/empty /api/like /api/outbox /api/outside/address
/api/outside/browsers/remove /api/outside/check /api/outside/client /api/outside/device /api/outside/idle/remove /api/outside/invite
/api/outside/people /api/outside/people/remove /api/outside/prove /api/outside/reserve /api/outside/switch /api/player/incognito /api/player/jump
/api/player/next /api/player/pause /api/player/play /api/player/previous /api/player/queue/add /api/player/queue/clear /api/player/queue/jump
/api/player/queue/move /api/player/queue/remove /api/player/repeat /api/player/resume /api/player/seek /api/player/shuffle /api/player/sleep
/api/player/stop /api/player/volume /api/playlists/0000000000000000000/add /api/playlists/0000000000000000000/delete
/api/playlists/0000000000000000000/move /api/playlists/0000000000000000000/purge /api/playlists/0000000000000000000/put_back
/api/playlists/0000000000000000000/remove /api/playlists/0000000000000000000/rename /api/playlists/0000000000000000000/restore /api/podcasts/1/remove
/api/podcasts/1/restore /api/podcasts/add /api/podcasts/bookmark /api/podcasts/check /api/podcasts/look /api/profiles/main
/api/profiles/main/remove /api/profiles/order /api/renderers/idle_sleep /api/renderers/levelling /api/renderers/max_volume /api/renderers/meters
/api/renderers/power /api/renderers/search /api/renderers/select /api/renderers/volume_again /api/scan /api/sets /api/sets/allow /api/sets/refuse
/api/sets/00000000000000000000000000000000 /api/sets/00000000000000000000000000000000/restore /api/sets/00000000000000000000000000000000/ungroup
/api/settings/queue_mode /api/settings/scan_check /api/settings/theme /api/setup/finish /api/update/auto /api/update/auto/not /api/update/back
/api/update/check /api/update/settings /auth/join /auth/out /jam/add /jam/join /jam/leave /jam/look /jam/skip /jam/take
""".split()
METHODS = ("GET", "HEAD", "POST", "PUT", "DELETE", "OPTIONS", "PATCH", "TRACE", "CONNECT", "get", "Get", "GETT", "G" * 300, "HEAD/", "\xc9")

# -- bent paths: (path, chance) -> path, as Latin-1 text: one sign is one byte --------------------

NUMBERS = """0 -1 +1 007 1.0 1e3 0x1 1_0 %31 2147483647 2147483648 4294967297 9223372036854775807 9223372036854775808 999999999999 1000000000000
999999999999999 NaN null True""".split() + ["", "9" * 18, "9" * 19, "9" * 25, "9" * 400, "0" * 30 + "1"]  # fmt: skip
NAMES = """q tag liked sort desc offset limit before days tz zone track deleted start new albums alone part names profile client key why for ask device
state code error u udn token v small stream every""".split()
VALUES = """1 0 x title main % %zz %00 %ff %C3%A9 \xc3\xa9 \xe9 a+b a%2Bb a%26b .. / %2e%2e%2f ' " %22%20OR%201 * ( a* - <b> %3Cb%3E %e2%80%ae
%F0%9F%8E%B5 1;2 1,2,,x true browser-number-1""".split() + ["", "a" * 300, *NUMBERS]  # fmt: skip
WORDS = """/ auth google callback device join out me api hello albums tracks 12 123456789012 1234567890123 tags playlists podcasts liked episodes
remove restore bookmark media files .flac .mp3 static lab LAB js player.js .. . %2e%2e jam page.js page.css font michroma.woff2 barlow-400.woff2 now
search cover abcdefghijklmnop abcdefghijklmno player queue add move jump clear play pause sleep incognito history stats library listening waveform
meters index.html settings backup art a-b_c.jpg setup status events browser sync select bye 0123456789abcdef 0123456789abcdef0123456789abcdef look
take skip leave log fs outside discogs update covers image details \xe9 \xc3\xa9""".split() + [""]  # fmt: skip
FOLDERS = "/static/ /art/ /static/lab/ /static/js/ /devicetest/ /api/backup/download/ /media/ /jam/font/".split()
UP = r"../ %2e%2e/ ..%2f ..\ ..%5c ....// %252e%252e/ ./../ ..// .%00./".split()
FILES = ["", *"server.py server/handler.py index.html sign-in.html data/library.db etc/hosts static/js/api.js".split()]
ENDS = r"""; ~ : , * & = @ $ ! + ' ( ) | " < > ` { } [ ] ^ ;x ;a=b ? ?x ?? # #x ?a#b .json .wav %3f %23 %3b $1 \n""".split()
BEFORE = f"http://x https://{raw.NAME} http://[::1] http://[ http://] http: http:/ x: file:// http://a:b@x:99999 HTTP://X //x //[x]".split()
BROKEN = "% %2 %zz %u0041 %% %-1 %+1 %0x41 %E9 %c3%28 %F0%9F %\xb2\xb2".split()
CONTROL = "%00 %0a %0d %0d%0a %09 %1f %20 %7f %85 %a0 %ff %c2%a0 %e2%80%ae %ef%bb%bf".split()
DOTS = "/. /.. /./ /../ /x/../ /... /%2e /%2e%2e /.%2e/ /%2E%2E/ .. . /..;/ /..%00/ /..%5c".split()
SLASHES = ["", *r"// /// %2f %2F \ %5c /\ \/ %2f/".split()]
LIKE_DIGITS, LIKE_LETTERS = "\u00b2\u0661\uff11\u2460\u0967", "\u0131\u212a\u017f\uff41\u00df\u0430"  # some programs take them for 1, K, s and so on


def put(path: str, r: random.Random, what: str) -> str:
    """`what`, somewhere in there."""
    at = r.randint(0, len(path))
    return path[:at] + what + path[at:]


def a_slash(path: str, r: random.Random) -> int:
    """Where one of its slashes is."""
    return r.choice([n for n, sign in enumerate(path) if sign == "/"] or [0])


def escaped(sign: str, r: random.Random) -> str:
    return f"%{ord(sign):{r.choice(('02x', '02X'))}}"


def one_escape(path, r):
    at = r.randrange(len(path))
    return path[:at] + escaped(path[at], r) + path[at + 1 :]


def all_escapes(path, r):
    return "".join(escaped(c, r) if c != "/" or r.random() < 0.3 else c for c in path)


def double_escape(path, r):
    return one_escape(path, r).replace("%", r.choice(("%25", "%2525")))


def broken_escape(path, r):
    return put(path, r, r.choice(BROKEN))


def control_sign(path, r):
    return put(path, r, chr(r.choice((*range(0x21), 0x7F, *range(0x80, 0xA1), 0xAD, 0xFF))))


def control_escape(path, r):
    return put(path, r, r.choice(CONTROL))


def dots(path, r):
    at = a_slash(path, r)
    return path[:at] + r.choice(DOTS) + path[at:] if r.random() < 0.7 else path.rstrip("/") + r.choice(DOTS)


def out_of_the_folder(path, r):
    return r.choice((*FOLDERS, path.rstrip("/") + "/")) + r.choice(UP) * r.randint(1, 7) + r.choice(FILES)


def slashes(path, r):
    if r.random() < 0.4:
        return r.choice(("/", "//", "///")) + path if r.random() < 0.5 else path + r.choice(("/", "//", "/" * 50, "/%2f"))
    at = a_slash(path, r)
    return path[:at] + r.choice(SLASHES) + path[at + 1 :]


def other_case(path, r):
    at = r.randrange(len(path))
    return path.upper() if r.random() < 0.4 else path[:at] + path[at].swapcase() + path[at + 1 :]


def very_long(path, r):
    n = r.choice((200, 255, 256, 257, 1000, 1024, 4095, 4096, 4097, 8192, 32700, 32768, 65500, 65520, 65536, 70000))
    what = (r.choice(("a", "/", "/x", ".", "%41", "\xe9", "9", "?a=b&", "/..")) * n)[:n]
    return path + what if r.random() < 0.7 else "/" + what + path


def tail(path, r):
    return path + r.choice(ENDS)


def whole_address(path, r):
    return r.choice(BEFORE) + path


def other_beginning(path, r):
    return r.choice(("", "\\", ".", "?", "#", "*", "%2f", "x", ";", ":", "./", "../")) + path[1:]


def look_alike(path, r):
    """As UTF-8 or as its escapes."""
    numbers = [m.start() for m in re.finditer(r"\d", path)]
    at = r.choice(numbers) if numbers else r.randrange(len(path))
    sign = r.choice(LIKE_DIGITS if numbers else LIKE_LETTERS).encode()
    return path[:at] + (urllib.parse.quote(sign) if r.random() < 0.5 else sign.decode("latin-1")) + path[at + 1 :]


def other_number(path, r):
    there = list(re.finditer(r"\d+", path))
    if not there:
        return path.rstrip("/") + "/" + r.choice(NUMBERS)
    m = r.choice(there)
    return path[: m.start()] + r.choice(NUMBERS) + path[m.end() :]


def questions(path, r):
    """Not those that have the server ask elsewhere, or make a file."""
    asked = []
    for _ in range(r.choice((1, 1, 1, 2, 3, 30))):
        name, value = r.choice(NAMES), r.choice(VALUES)
        if (name, value) not in (("names", "1"), ("small", "1"), ("stream", "1")):
            asked.append(name + r.choice(("=", "=", "=", "=", "", "==", "%3d")) + value)
    return path.partition("?")[0] + "?" + r.choice(("&", "&", "&", "&&", ";", "&amp;")).join(asked)


BENDS = (one_escape, all_escapes, double_escape, broken_escape, control_sign, control_escape, dots, out_of_the_folder, slashes, other_case, tail)
BENDS += (whole_address, other_beginning, look_alike, other_number, other_number, questions, questions, questions)


# -- headers ----------------------------------------------

HOSTS = """nas.local:8780 NAS.LOCAL. 192.168.1.5:8780 [::1]:8780 [fe80::1%en0]:80 ::ffff:192.168.1.5 [::ffff:8.8.8.8] 8.8.8.8 100.64.1.2 other.example
box.example.com unknown _x "[2001:db8::1]:4711" fd00::1 2001:db8::1 172.15.0.1 172.31.255.255 169.254.9.9 a:b:c [ ] [] 0x7f.1 2130706433 127.1
\xe9.local 1.2.3.4. :: 0.0.0.0 nas localhost a.home.arpa 1.2.3 256.1.1.1 01.2.3.4""".split()
HOSTS += ["", " ", "a b", "nas.local\t", "10.0.0.1, 8.8.8.8", "8.8.8.8, 10.0.0.1", raw.NAME, raw.NAME.upper() + ".", raw.NAME + ":443", "x." + raw.NAME]
TOLD = """Host host X-Forwarded-Host X-Forwarded-For x-real-ip X-Real-Ip Forwarded Origin Referer Sec-Fetch-Site Cf-Ray Cf-Connecting-Ip User-Agent
X-Wax-Profile X-Wax-Zone X-Wax-Client X-Wax-Odd Accept-Encoding Connection Cookie""".split()
ODD_LINES = ["no header\r\n", " folded\r\n", "\rX-Forwarded-For: 8.8.8.8\r\n", "From me\r\n", ": x\r\n", "X : y\r\n", "X-A: b\n", "\xe9: x\r\n"]
ODD_LINES += ["X-A: \x00\r\n", "X-A: \x85y\r\n"]


def told(name: str, r: random.Random) -> str:
    """What such a header could say."""
    host = r.choice(HOSTS)
    if name == "Forwarded":
        words = ("for=", "For=", "host=", "HOST = ", "proto=", "by=", "", "for")
        return r.choice((";", ",", "; ", " , ")).join(r.choice(words) + r.choice((h, f'"{h}"')) for h in r.choices(HOSTS, k=r.randint(1, 3)))
    if name in ("Origin", "Referer"):
        before = ("http://", "https://", "https://", "//", "", "null", "http://[", "http://a:b@")
        return r.choice(before) + host + r.choice(("", "", "/", "/x?y#z", ":8780/"))
    some = {
        "Sec-Fetch-Site": ("same-origin", "same-site", "cross-site", "none", "", "SAME-ORIGIN", "x"),
        "Accept-Encoding": ("gzip", "GZIP", "br, gzip;q=0", "deflate", "*", ""),
        "Connection": ("keep-alive", "close", "Keep-Alive", "upgrade", ""),
    }
    return r.choice(some.get(name) or (host, host, "main", raw.BROWSER, "x", "a" * 64, "a" * 65, "browser:x"))


def head_lines(r: random.Random) -> str:
    """Some headers, now and then one that is broken."""
    out = ""
    for _ in range(r.randint(0, 5)):
        name = r.choice(TOLD)
        out += name + r.choice((": ", ":", ":  ", ": ", ": ", ": ")) + told(name, r) + "\r\n"
        out += r.choice(ODD_LINES) if r.random() < 0.04 else ""
    return out


def ranges(r: random.Random, size: int) -> str:
    numbers = ["", "", " 1", "9" * 25, *map(str, (size - 1, size, size + 1)), *"0 5 99 0007 4294967296 99999999999 \xb2 -1 +1 1_0 x".split(" ")]
    unit = r.choice(("bytes=", "bytes=", "bytes=", "bytes=", "Bytes=", "bytes =", " bytes=", "bytes= ", "", "items=", "bytes:"))
    return (
        unit
        + r.choice(numbers)
        + r.choice(("-", "-", "-", "-", "-", "", "--"))
        + r.choice(numbers)
        + r.choice(("", "", "", "", " ", ",3-4", ", 0-0", "\t", ";"))
    )


def file_names(r: random.Random, tag: str) -> str:
    """For If-Match and the others: the file's own name, other ones, and what looks like it."""
    bare = tag.strip('"')
    some = (tag, tag, f"W/{tag}", '"b"', "*", " * ", "", f"W/W/{tag}", f"w/{tag}", bare, f'"{bare}', f"{tag} ", tag.upper())
    return r.choice((",", ", ", " ,", ";")).join(r.choice(some) for _ in range(r.randint(0, 3)))


def cookies(r: random.Random, keys: dict[str, str]) -> str:
    """Some of the door's, by their names and by names that look like them."""
    key = keys["session"]
    before = ["__Host-wax_"] * 4 + ["__host-wax_", " __Host-wax_", "\x85__Host-wax_", "\xa0__Host-wax_", "wax_", "\t__Host-wax_", "x__Host-wax_"]
    names = ["session"] * 3 + ["known", "refused", "asked", "asker", "start", "jam", "x"]
    values = [key, key, keys["other"], f'"{key}"', "zz", "", "a=b", "a2lt", "a" * 64 + ".QQ", "%", "\xe9", "a" * 5000, "device.x.y"]
    between, after = ("=", "=", "=", " = ", "= ", "", "=="), ("", "", "", " ", "\t", "\xa0")
    some = ("".join(map(r.choice, (before, names, between, values, after))) for _ in range(r.randint(1, 4)))
    return r.choice(("; ", ";", "; ", ",", ";;")).join(some)


# -- the requests -----------------------------------------


def people(keys: dict[str, str], with_door: bool) -> list[tuple[str, bool, tuple[str, ...]]]:
    """Who asks: a name, at which port, with which headers."""
    client = f"X-Wax-Client: {raw.BROWSER}"
    home = [("home", False, ()), ("home, a browser", False, (client,)), ("home, an admin", False, (f"X-Wax-Admin: {keys['admin']}",))]
    door = [
        ("door, a stranger", True, ()),
        ("door, signed in", True, (f"Cookie: __Host-wax_session={keys['session']}", client)),
        ("door, another", True, (f"Cookie: __Host-wax_session={keys['other']}",)),
        ("door, a device", True, (f"X-Wax-Key: {keys['device']}", client)),
        ("door, a key nobody has", True, ("X-Wax-Key: " + "Q" * 43,)),
    ]
    return home + (door if with_door else [])


REFUSED = ((b"[]", "application/json"), (b"{", "application/json"), (b"x", "text/plain"), (b"", ""))  # bodies with which nothing is done


def request(r: random.Random, who: tuple, method: str, path: str, *heads: str, lines: str = "") -> tuple[str, bool, bytes]:
    """One of them: a name, at which port, the bytes. `lines`: headers as they are."""
    name, door, said = who
    if method == "POST" and door and "authout" in re.sub("[^a-z]", "", urllib.parse.unquote(path).lower()):
        name, said = "door, a stranger", ()  # somebody who signs out is not there for the next request
    body, kind = r.choice(REFUSED) if method == "POST" else (b"", "")
    first = [f"{method} {path} HTTP/1.1", *([] if "host:" in lines.lower() else ["Host: x"]), *said, *heads]
    first += ([f"Content-Type: {kind}"] if kind else []) + ([f"Content-Length: {len(body)}"] if body else [])
    about = "".join(f", {h}" for h in heads) + (f", {lines!r}" if lines else "")
    return f"{name} {method[:10]} {path}{about}", door, ("".join(h + "\r\n" for h in first) + lines + "\r\n").encode("latin-1") + body


def there(servers: list[raw.Server], keys: dict[str, str]) -> list[str]:
    """Addresses that only this data has, and both servers: of a cover and of a playlist."""
    found = []
    for s in servers:
        albums, lists = (raw.answer_of(s, f"/api/{what}", keys) for what in ("albums", "playlists"))
        covers = [a["art_hash"] for a in albums if a.get("art_hash")] if isinstance(albums, list) else []
        ids = [p["id"] for p in lists.get("playlists") or []] if isinstance(lists, dict) else []
        found.append(({f"/art/{cover}-{size}.jpg" for cover in covers for size in (300, 600)}, {f"/api/playlists/{n}" for n in ids}))
    return [path for kind in zip(*found, strict=True) for path in sorted(set.intersection(*kind))[:2]]


def requests(keys: dict[str, str], song: int, album: int, size: int, tag: str, with_door: bool, also: tuple[str, ...] = ()) -> list[tuple[str, bool, bytes]]:
    """All of them. `also`: more that can be read."""
    r, out = random.Random(SEED), []
    read, posted = ([raw.filled(p, song, album) for p in listed] for listed in (READ, POSTED))
    read += also
    everybody = people(keys, with_door)

    def one(method: str, path: str, *heads: str, who: tuple | None = None, lines: str = "") -> None:
        out.append(request(r, who or r.choice(everybody), method, path, *heads, lines=lines))

    def some_method() -> str:
        return r.choice(("GET", "GET", "GET", "HEAD", "POST", r.choice(METHODS)))

    for path in [*read, *posted]:
        for who in everybody:
            for method in METHODS:
                if method in ("GET", "HEAD", "POST") or r.random() < 0.15:
                    one(method, path, who=who)
    for bend in BENDS:
        for _ in range(700):
            path = bend(r.choice(read if r.random() < 0.7 else posted), r)
            one(some_method(), r.choice(BENDS)(path, r) if path and r.random() < 0.3 else path)
    for _ in range(500):
        one(some_method(), very_long(r.choice(read), r))
    for _ in range(5000):
        one(some_method(), "".join("/" * (r.random() < 0.85) + r.choice(WORDS) for _ in range(r.randint(1, 5))))
    songs = (f"/media/{song}.wav", f"/api/files/{song}.wav", f"/api/files/{song}", f"/media/{song}", "/calibration/clicks.wav")
    for _ in range(3000):
        heads = [f"Range: {ranges(r, size)}"] if r.random() < 0.9 else []
        heads += [f"{h}: {file_names(r, tag)}" for h in ("If-Range", "If-Match", "If-None-Match") if r.random() < 0.2]
        if r.random() < 0.1:
            heads.append("TimeSeekRange.dlna.org: npt=" + r.choice(("1", "0:00:01", "0.5", "99", "x", "-1", "")) + r.choice(("-", "-2", "")))
        one(r.choice(("GET", "GET", "HEAD")), r.choice(songs), *heads)
    few = "/ /api/hello /api/status /api/settings /api/fs /api/backup /api/outside /api/jam /auth /auth/me /jam /jam/look /api/like".split()
    for _ in range(4500):
        one(r.choice(("GET", "GET", "POST")), r.choice([*few, songs[0]]), lines=head_lines(r))
    few = "/auth/me /auth/me /api/hello /auth?why=not_listed /auth/device /api/status /jam/now".split()
    for _ in range(1500):
        one("GET", r.choice(few), f"Cookie: {cookies(r, keys)}", who=("somebody with cookies", with_door, ()))
    return out


def compare(places: list[tuple[int, int, str]], some: list[tuple[str, bool, bytes]]) -> tuple[list[tuple[str, str, str, str]], dict[str, int], dict[str, int]]:
    """In a program of its own: asks for these, and gives back what differs, which fields of new.txt came how often, and what was asked once more."""
    new_features.TAKEN.clear()
    raw.AGAIN.clear()
    servers = [raw.Server(*place) for place in places]
    found = [(name, *told) for name, door, data in some if (told := raw.differs(servers, door, data))]
    return found, dict(new_features.TAKEN), dict(raw.AGAIN)


def share(of: list, said: str) -> list:
    """The part of them that one of several machines has: "2/6" is the second of six, and the first of those five that share them out."""
    mine, all_ = map(int, said.split("/"))
    if not 1 <= mine <= all_:
        raise ValueError(f"SHARE={said}")
    if all_ == 1:
        return of
    return of[mine - 2 :: all_ - 1] if mine > 1 else []


def main() -> int:
    servers, keys = raw.start(__doc__)
    song, album = raw.a_song(servers[0], keys)
    head = raw.receive(raw.send(servers[0].home, raw.request("HEAD", f"/api/files/{song}"))).decode("latin-1")
    size, tag = (m[1] if (m := re.search(rf"\r\n{h}: ([^\r]+)", head)) else other for h, other in (("Content-Length", "1000"), ("ETag", '"x"')))
    everything = share(requests(keys, song, album, int(size), tag, bool(servers[0].door), tuple(there(servers, keys))), os.environ.get("SHARE", "1/1"))
    found = raw.Found(KNOWN)
    found.counted = len(everything)
    places = [(s.home, s.door, s.folder) for s in servers]
    with concurrent.futures.ProcessPoolExecutor(WORKERS) as pool:
        parts = [everything[n : n + AT_ONCE] for n in range(0, len(everything), AT_ONCE)]
        for differences, taken, again in pool.map(compare, [places] * len(parts), parts):
            new_features.TAKEN.update(taken)
            raw.AGAIN.update(again)
            for difference in differences:
                found.note(*difference)
    return found.tell()


if __name__ == "__main__":
    sys.exit(main())
