"""Tests of new_features.py and of how raw.py uses it: python3 test_new_features.py. Exit code 1 when one fails."""

import sys
from pathlib import Path

sys.dont_write_bytecode = True
sys.path[:0] = [str(Path(__file__).resolve().parent), str(Path(__file__).resolve().parents[1])]
import hashlib, raw, new_features as n, both

bad = 0


def ok(what, x):
    global bad
    bad += not x
    print("ok  " if x else "FAIL", what)


def ans(body, status="200 OK", http=True, tag=False):
    b = body if isinstance(body, bytes) else body.encode()
    return (
        f"HTTP/1.0 {status}\r\nContent-Type: application/json\r\nContent-Length: {len(b)}\r\n".encode()
        + (f'ETag: W/"{hashlib.sha256(b).hexdigest()[:32]}"\r\n'.encode() if tag else b"")
        + b"\r\n"
        if http
        else b""
    ) + b


hello = lambda can, extra="": '{"name": "x", "can": [' + ", ".join(f'"{w}"' for w in can) + "]" + extra + "}"
S = [raw.Server(18001), raw.Server(18002)]
G = b"GET /api/hello HTTP/1.1\r\n\r\n"
d = lambda a, b, q=G, door=False: raw.difference(S, a, b, q, door)


def red(what, *a, **k):
    ok("red: " + what, d(*a, **k) is not None)


ok(
    "a word, at the end, in the middle, first, alone",
    all(
        d(ans(hello(a)), ans(hello(b))) is None
        for a, b in (
            (["a", "b"], ["a", "b", "bookmarks_all"]),
            (["a", "b"], ["a", "bookmarks_all", "b"]),
            (["a"], ["bookmarks_all", "a"]),
            ([], ["bookmarks_all"]),
        )
    ),
)
ok("a word without headers (HTTP/0.9)", d(ans(hello(["a"]), http=False), ans(hello(["a", "bookmarks_all"]), http=False), b"GET /api/hello\r\n\r\n") is None)
red("another word", ans(hello(["a"])), ans(hello(["a", "bookmarks_all", "secret"])))
red("a missing word", ans(hello(["a", "b"])), ans(hello(["a", "bookmarks_all"])))
red("the word twice", ans(hello(["a"])), ans(hello(["a", "bookmarks_all", "bookmarks_all"])))
red("the word in Python's hello only", ans(hello(["a", "bookmarks_all"])), ans(hello(["a"])))
red("another field in hello", ans(hello(["a"])), ans(hello(["a", "bookmarks_all"], ', "new": 1')))
red("a wrong length", ans(hello(["a"])), ans(hello(["a", "bookmarks_all"])).replace(b"Content-Length: ", b"Content-Length: 1"))
# the field at the door, as it stands in the file
A = '{"error": "x", "why": "trouble"}'
B = '{"error": "x", "why": "trouble", "reason": "profile_gone"}'
Q = b"GET /auth/me HTTP/1.1\r\n\r\n"
U = "503 Service Unavailable"
ok("reason at the door", d(ans(A, U), ans(B, U), Q, True) is None and n.TAKEN["device_reasons: reason"] == 1)
red("reason at home", ans(A, U), ans(B, U), Q, False)
red("another reason", ans(A, U), ans(B.replace("profile_gone", "because"), U), Q, True)
red("reason further in", ans('{"a": {"b": 1}}'), ans('{"a": {"b": 1, "reason": "profile_gone"}}'), Q, True)
red("reason in Python's only", ans(B, U), ans(A, U), Q, True)
red("another status", ans(A, U), ans(B, "401 Unauthorized"), Q, True)
ok("the words of both", n.wrong(["a"], ["a", "bookmarks_all"]) == [] and n.wrong(["a"], ["a"]) == [])
ok("red: Python says it too, and a word that nobody named", len(n.wrong(["a", "bookmarks_all"], ["a", "bookmarks_all"])) == 1 and len(n.wrong(["a"], ["a", "z"])) == 1)
ok("what has to come in a whole run", {"bookmarks_all: bookmarks_all in hello", "bookmarks_all: GET /api/podcasts/bookmarks", "device_reasons: reason"} <= n.expected())
# what is to come: track_format
F, X, _ = n.read("""feature track_format | track_format | - | - | How the track is stored
field track_format | both | GET /api/player, POST /api/player/[a-z_]+, GET /api/events | track.codec, track.sample_rate, track.bits, as_it_is
field track_format | both | GET /api/list | items[].codec, items[].in.rows[].x""")
n.FIELDS[:] = X
n.FEATURES[:] = F
T = '{"playing": true, "track": {%s"id": 5, "length": 1.50, "title": "\\u00e9 }{ \\"codec\\": 1"%s}%s, "volume": 1e-05}'
a = T % ("", "", "")
P = b"GET /api/player?x=1 HTTP/1.1\r\n\r\n"
for what, b in (
    ("at the end", T % ("", ', "codec": "flac", "sample_rate": 44100, "bits": null', ', "as_it_is": true')),
    ("at the beginning", T % ('"codec": "flac", "bits": 16, "sample_rate": 44100, ', "", ', "as_it_is": {"a": [1, 2]}')),
    ("some of them", T % ("", ', "codec": "flac"', "")),
):
    ok("track fields " + what + ", bytes as before", n.without(b.encode(), P) == a.encode() and d(ans(a, tag=True), ans(b, tag=True), P) is None)
b = T % ("", ', "codec": "flac"', "")
ok("in an event", n.without(f"event: player\ndata: {b}\n\n".encode(), b"GET /api/events?every=5 HTTP/1.1") == f"event: player\ndata: {a}\n\n".encode())
ok("after a POST", d(ans(a), ans(b), b"POST /api/player/play HTTP/1.1\r\n\r\n") is None)
red("the same field in the jam's answer", ans(a), ans(b), b"GET /api/jam HTTP/1.1\r\n\r\n")
red("at the guest's", ans(a), ans(b), b"GET /jam/now HTTP/1.1\r\n\r\n", True)
red("in the queue beside it", ans('{"track": {"id": 1}, "queue": [{"id": 1}]}'), ans('{"track": {"id": 1}, "queue": [{"id": 1, "codec": "flac"}]}'), P)
red("another number format beside it", ans(a), ans(b.replace("1.50", "1.5")), P)
red("the field twice", ans(a), ans(T % ("", ', "codec": "flac", "codec": "mp3"', "")), P)
red("another order", ans('{"a": 1, "track": {"id": 1}}'), ans('{"track": {"id": 1, "codec": 2}, "a": 1}'), P)
ok(
    "in lists, also empty ones",
    n.without(b'{"items": [{"codec": 1, "in": {"rows": [{"x": 1}, {"y": 2, "x": 3}, {}]}}, {"id": 2, "codec": 2}, [], 5, null]}', b"GET /api/list")
    == b'{"items": [{"in": {"rows": [{}, {"y": 2}, {}]}}, {"id": 2}, [], 5, null]}',
)
ok(
    "no JSON, half a JSON, nothing: as it is",
    all(n.without(x, P) == x for x in (b"", b"<html>codec", b'{"track": {"codec": ', b'{"track": null, "codec": 1}', b'{"track": []}', b"\xff\xfe")),
)
ok("one that is alone in its object", n.without(b'{"track": {"codec": 1}}', P) == b'{"track": {}}')
Q2 = b"POST /api/browser/select HTTP/1.1\r\n\r\n"
V = a.replace('"volume"', '"can_volume": true, "volume"')
kept = n.FIELDS[0]
n.FIELDS[0] = kept._replace(routes=n._routes("POST /api/browser/select"))
ok("also where something else is a matter of moments", d(ans(V), ans(V.replace('"title"', '"codec": "flac", "title"').replace("true, \"volume\"", "false, \"volume\"")), Q2) is None)
n.FIELDS[0] = kept
# an episode's track has codec, sample_rate and bits in Python too: there they are compared, and only what Python lacks is cut
E1 = '{"track": {"id": 100000000005, "codec": "mp3", "sample_rate": 44100, "bits": null}, "volume": 5}'
E2 = E1.replace(', "volume"', ', "as_it_is": true, "volume"')
n.TAKEN.clear()
ok("an episode with the same codec, and the field that is new", d(ans(E1), ans(E2), P) is None and dict(n.TAKEN) == {"track_format: as_it_is": 1})
red("an episode whose codec differs", ans(E1), ans(E2.replace("mp3", "aac")), P)
red("an episode whose bits differ", ans(E1), ans(E2.replace("null", "16")), P)
red("an episode without its codec in Kotlin", ans(E1), ans(E2.replace('"codec": "mp3", ', "")), P)
ev = lambda *x: "".join(f"event: player\ndata: {y}\n\n" for y in x).encode()
q = b"GET /api/events HTTP/1.1\r\n\r\n"
ok("events: a track, then an episode", n.without(ev(b, E2), q, theirs=ev(a, E1)) == ev(a, E1))
ok("events: an episode whose codec differs stays", b"aac" in n.without(ev(b, E2.replace("mp3", "aac")), q, theirs=ev(a, E1)))
ok("lists: by their place", n.without(b'{"items": [{"id": 1, "codec": 1}, {"id": 2, "codec": 2}]}', b"GET /api/list", theirs=b'{"items": [{"id": 1}, {"id": 2, "codec": 3}]}') == b'{"items": [{"id": 1}, {"id": 2, "codec": 2}]}')
import gzip  # noqa: E402

pack = lambda x: b"HTTP/1.0 200 OK\r\nContent-Encoding: gzip\r\n\r\n" + gzip.compress(x.encode(), mtime=0)
ok("packed: a track", d(pack(a), pack(b), P) is None)
red("packed: an episode whose codec differs", pack(E1), pack(E2.replace("mp3", "aac")), P)
# both.py cuts when it compares
import types  # noqa: E402


def steps(one, two, asked=P, door=False):
    """What both.py's comparison says of these two."""
    said = []
    run = types.SimpleNamespace(servers=[types.SimpleNamespace(name="one"), types.SimpleNamespace(name="two")], normal_body=lambda s, r: r.body, normal_text=lambda s, x: x)
    run.differs = lambda *x: said.append(x)
    run.compare_bytes = lambda where, x, y: said.append((where, x, y)) if x != y else None
    answers = [both.Response(x, 0.0, "GET") for x in (one, two)]
    for r in answers:
        r.asked, r.door, r.size_moves = asked, door, False
    both.Run.compare(run, *answers)
    return said


ok("both.py: a track with its new fields, tagged", steps(ans(a, tag=True), ans(b, tag=True)) == [])
ok("both.py: an episode, tagged", steps(ans(E1, tag=True), ans(E2, tag=True)) == [])
ok("red in both.py: an episode whose codec differs", steps(ans(E1), ans(E2.replace("mp3", "aac"))) != [])
ok("red in both.py: a name that is not the answer's", steps(ans(a, tag=True), ans(b, tag=True).replace(b'W/"', b'W/"0', 1)) != [])
ok("red in both.py: the field on another route", steps(ans(a), ans(b), b"GET /api/jam HTTP/1.1\r\n\r\n") != [])
for x in (
    "feature a | a | GET /api/.* | - | y",
    "feature a | a | GET /api/b | -",
    "feature a | a | PUT /api/b | - | y",
    "feature A | - | GET /api/b | - | y",
    "feature a | - | GET /api/b | zz | y",
    "feature a | - | - | - | y",
    "word a | b",
    "field a | both | GET /api/b | c",
    "feature a | a | - | - | y\nfield a | home | any | c=d",
    "feature a | a | - | - | y\nfield a | door | any | c",
    "feature a | a | - | - | y\nfield a | both | GET /api/b | c..d",
    "feature a | a | - | - | y\nfeature a | b | - | - | y",
    "feature a | a | - | - | y\nfield a | both | GET /api/b | c[]",
):
    try:
        n.read(x)
        ok("refused: " + x[:60], False)
    except ValueError:
        pass

# a file that only Kotlin keeps
M = "feature memory | - | GET /api/log/memory | - | x\n"
ok("a file of a feature is read", n.read(M + "file memory | memory.txt")[2] == {"memory.txt": "memory"})
for what, line in (
    ("of no feature", "file other | memory.txt"),
    ("a pattern", "file memory | *.txt"),
    ("a folder", "file memory | log/memory.txt"),
    ("there twice", "file memory | memory.txt\nfile memory | memory.txt"),
    ("without a name", "file memory"),
):
    try:
        n.read(M + line)
        ok(f"refused: a file, {what}", False)
    except ValueError:
        ok(f"refused: a file, {what}", True)


# a browser that was just chosen: asked once more when one of the two has not looked at it yet, and red when it stays so
CHOSEN = b"POST /api/browser/select HTTP/1.1\r\n\r\n"
state = lambda there, error="": ans('{"connected": %s, "error": "%s"}' % (str(there).lower(), error))


def chosen(*answers):
    """What `differs` says when both are asked and give these pairs, one after the other."""
    left, was, sleep = list(answers), raw.both, raw.time.sleep
    raw.both, raw.time.sleep = (lambda *_, **__: left.pop(0)), (lambda *_: None)
    try:
        return raw.differs(S, True, CHOSEN), len(left)
    finally:
        raw.both, raw.time.sleep = was, sleep


GONE = "A browser is not answering: is it open?"
ok("one has looked and the other has not: asked once more, and good", chosen((state(True), state(False)), (state(True), state(True))) == (None, 0))
ok("the same, with the words", chosen((state(False, GONE), state(True)), (state(True), state(True))) == (None, 0))
ok("red: it stays so", chosen((state(True), state(False)), (state(True), state(False)))[0] is not None)
ok("red: something else differs, and it is not asked again", (lambda x: x[0] is not None and x[1] == 1)(chosen((ans('{"connected": true, "a": 1}'), ans('{"connected": true, "a": 2}')), (b"", b""))))

print("all good" if not bad else f"{bad} WRONG")
sys.exit(1 if bad else 0)
