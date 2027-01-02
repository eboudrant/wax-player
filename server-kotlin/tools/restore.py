"""A backup made by one server, restored by the other, on the same data folder.  restore.py --one COMMAND --two COMMAND [--work FOLDER]

One is Python's server, two the program. Four ways: made by one, restored by one (what changes by itself), by one and two, by two and one (the way back), by two and
two; each with the library in the backup and without it. Each time:
  1. the maker gets sample data (likes, tags, playlists, a profile, a chosen cover, queues, settings, data/.env) and makes a backup; every table and file is noted
  2. it stops, and the restorer starts on the same folder, as after a change of the program
  3. a lot is changed there, then the backup is restored: it restarts by itself
  4. every table and file is as it was noted, but for what also differs when Python restores its own; the web app's answers too
  5. and the safety copy, which it made before, holds what was changed in 3
Then what is no backup: cut off, damaged, of a newer version, with files that go elsewhere, no backup at all. Refused by both with the same words, and nothing changed.

The servers run as in both.py: no other machine can be reached, and that is tried first. "N counted, M differ" at the end; exit code 0 when nothing differs."""

import argparse
import contextlib
import hashlib
import importlib.util
import json
import re
import shutil
import sqlite3
import sys
import tempfile
import time
import zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.dont_write_bytecode = True
spec = importlib.util.spec_from_file_location("both", HERE.parent / "both.py")
both = importlib.util.module_from_spec(spec)
spec.loader.exec_module(both)
both.SETTINGS["WAX_VERSION"] = "27.5.0"  # both are a release, and the same one: only a release can say that a backup is newer than it is

ME = {"X-Wax-Client": "browser-restore01", "X-Wax-Zone": "browser:browser-restore01"}
VIEWS = ("/api/liked/tracks", "/api/liked/albums", "/api/playlists", "/api/tags", "/api/profiles", "/api/backup")
PNG = bytes.fromhex(
    "89504e470d0a1a0a0000000d4948445200000001000000010802000000907753de0000000c4944415408d763f8cfc000000301010018dd8db00000000049454e44ae426082"
)

counted, differ = 0, 0


def check(what: str, good: bool, more: object = "") -> bool:
    global counted, differ
    counted += 1
    differ += not good
    if not good:
        print(f"  DIFF {what}: {str(more)[:600]}", flush=True)
    return good


def ask(server, method: str, path: str, body=None, headers: dict | None = None, kind: str = "application/json"):
    content = body if isinstance(body, bytes) else b"" if body is None else json.dumps(body).encode()
    sent = {"Host": f"127.0.0.1:{server.port}", "Connection": "close", "Content-Length": str(len(content)), **(headers or {})} | (
        {"Content-Type": kind} if content else {}
    )
    head = f"{method} {path} HTTP/1.1\r\n" + "".join(f"{k}: {v}\r\n" for k, v in sent.items())
    return both.Response(both.exchange(server.port, head.encode() + b"\r\n" + content, timeout=30), 0, method)


def well(server, method: str, path: str, body=None, **more):
    r = ask(server, method, path, body, **more)
    if r.status != 200:
        raise AssertionError(f"{server.name}: {method} {path}: {r.status} {r.body[:200]!r}")
    return r.json


def ready(server, within: float = 40) -> dict:
    until = time.monotonic() + within
    while time.monotonic() < until:
        if server.proc.poll() is not None:
            raise AssertionError(f"{server.name} ended: {server.log.read_text(errors='replace')[-1500:]}")
        with contextlib.suppress(OSError, ValueError, KeyError):
            status = ask(server, "GET", "/api/status").json
            if status["tracks"] and not status["scan"]["running"] and status["scan"]["finished_at"]:
                time.sleep(1)  # what runs after a scan
                return status
        time.sleep(0.1)
    raise AssertionError(f"{server.name} is not ready: {server.log.read_text(errors='replace')[-1500:]}")


def tables(file: Path) -> dict[str, list]:
    """Every row of every table, but for the search's index, which is made from them."""
    c = sqlite3.connect(f"file:{file}?mode=ro", uri=True)
    c.text_factory = lambda b: b.decode("utf-8", "surrogateescape")
    try:
        names = [
            n
            for n, sql in c.execute("SELECT name, sql FROM sqlite_master WHERE type = 'table' ORDER BY name")
            if "VIRTUAL" not in (sql or "") and not re.search(r"_(data|idx|content|docsize|config)$|^sqlite_", n)
        ]
        return {n: sorted((repr(r) for r in c.execute(f'SELECT * FROM "{n}"'))) for n in names}  # nosec B608: names from the file itself
    finally:
        c.close()


def noted(data: Path, library: bool) -> dict[str, object]:
    out: dict[str, object] = {f"user.db {n}": rows for n, rows in tables(data / "user.db").items()}
    if library:
        out |= {f"library.db {n}": rows for n, rows in tables(data / "library.db").items()}
    for f in [data / ".env", data / "settings.json", *sorted((data / "queues").glob("*.json"))]:
        text = f.read_text() if f.is_file() else None
        name = str(f.relative_to(data))
        if text is not None and f.suffix == ".json":
            for key, value in json.loads(text).items():
                out[f"{name} {key}"] = value
        else:
            out[name] = text
    for digest in sorted({row for row in out.get("user.db album_covers", [])}):  # type: ignore[arg-type]
        for d in re.findall(r"'([0-9a-f]{16})'", digest):
            out[f"cover {d}"] = sorted((p.name, hashlib.sha256(p.read_bytes()).hexdigest()) for p in (data / "art").glob(f"{d}-*.jpg"))
    return out


def ids(server) -> tuple[dict[str, int], dict[str, int]]:
    return {a["title"]: a["id"] for a in well(server, "GET", "/api/albums")}, {
        t["title"]: t["id"] for t in well(server, "GET", "/api/tracks?limit=200")["tracks"]
    }


def sample(server, data: Path) -> None:
    """What somebody has after some weeks."""
    albums, tracks = ids(server)
    a, t = list(albums.values()), list(tracks.values())
    well(server, "POST", "/api/backup/settings", {"time": both.far_from_now(), "keep": 10})
    for n in t[:3]:
        well(server, "POST", "/api/like", {"kind": "track", "id": n, "liked": True})
    well(server, "POST", "/api/like", {"kind": "album", "id": a[0], "liked": True})
    well(server, "POST", f"/api/albums/{a[1]}/tags", {"tags": ["Sunday", "Été ❤", "late"]})
    well(server, "POST", "/api/playlists", {"name": "Morning ❤", "track_ids": t[2:8]})
    sam = well(server, "POST", "/api/profiles", {"name": "Samira", "color": "mint"})["made"]
    well(server, "POST", "/api/like", {"kind": "track", "id": t[4], "liked": True}, headers={"X-Wax-Profile": sam})
    well(server, "POST", "/api/settings/theme", {"theme": "blue-glow"})
    well(server, "POST", f"/api/albums/{a[2]}/cover/upload", PNG_LARGE or PNG, kind="image/png")
    well(server, "POST", "/api/browser/select", {"client": ME["X-Wax-Client"], "tab": "tab-1", "name": "Sample browser"}, headers=ME)
    well(server, "POST", "/api/player/play", {"track_ids": t[:6], "index": 2}, headers=ME)
    (data / ".env").write_text("# a sample\nWAVEFORM_CACHE_MB=90\n")


def other(server, data: Path) -> None:
    """Then a lot is different."""
    albums, tracks = ids(server)
    a, t = list(albums.values()), list(tracks.values())
    for n in t[:2]:
        well(server, "POST", "/api/like", {"kind": "track", "id": n, "liked": False})
    for n in t[9:14]:
        well(server, "POST", "/api/like", {"kind": "track", "id": n, "liked": True})
    well(server, "POST", f"/api/albums/{a[1]}/tags", {"tags": ["other"]})
    for p in well(server, "GET", "/api/playlists")["playlists"]:
        well(server, "POST", f"/api/playlists/{p['id']}/delete", {})
    well(server, "POST", "/api/playlists", {"name": "Evening", "track_ids": t[10:12]})
    well(server, "POST", "/api/profiles", {"name": "Kit", "color": "rose"})
    well(server, "POST", "/api/settings/theme", {"theme": "black-hifi"})
    well(server, "POST", f"/api/albums/{a[2]}/cover/reset", {})
    well(server, "POST", "/api/player/queue/add", {"track_ids": t[12:14]}, headers=ME)
    (data / ".env").write_text("# another\nWAVEFORM_CACHE_MB=91\n")


def told(server) -> dict[str, object]:
    return {path: server.plain(ask(server, "GET", path).body.decode("utf-8", "replace")) for path in VIEWS}


def way(work: Path, source: Path, commands: dict[str, str], maker: str, restorer: str, library: bool) -> dict[str, tuple]:
    """One of them. What is otherwise after the restore than when the backup was made: {name: (before, after)}."""
    name = f"{maker}-{restorer}-{'with' if library else 'without'}"
    shutil.rmtree(work / "run", ignore_errors=True)
    (work / "run").mkdir()
    p, q = both.free_ports(2)
    server = both.Server(maker, commands[maker], work, source, p, q)
    data, label = server.root / "data", f"made by {maker}, restored by {restorer}, {'with' if library else 'without'} the library"
    print(f"{label} ...", flush=True)
    try:
        ready(server)
        sample(server, data)
        well(server, "POST", "/api/backup/settings", {"include_library": library})
        time.sleep(1.5)  # the queue is written a moment later
        then, views = noted(data, library), told(server)
        well(server, "POST", "/api/backup/now", {})
        made = well(server, "GET", "/api/backup")["backups"]
        check(f"{label}: one backup is there", len(made) == 1, made)
        backup = made[0]["name"]
        server.stop()
        check(f"{label}: the maker stops when asked", server.proc.returncode in (0, -15, 143), server.proc.returncode)
        argv, env = server.how
        words = len(both.shlex.split(commands[maker]))
        front = argv[: argv.index(both.shlex.split(commands[maker])[0], 0 if both.LINUX else 3)]
        server.how = [*front, *both.shlex.split(commands[restorer]), *argv[len(front) + words :]], env
        server.name = restorer
        server.start()
        ready(server)
        other(server, data)
        time.sleep(1.5)
        changed = noted(data, library)
        begun = server.log.stat().st_size
        said = ask(server, "POST", "/api/backup/restore", {"name": backup, "confirm": "RESTORE"})
        check(
            f"{label}: it is taken",
            said.status == 200 and said.json.get("restored") == backup and said.json.get("restarting") is True,
            (said.status, said.body[:300]),
        )
        until = time.monotonic() + 20
        while time.monotonic() < until and "a backup was restored" not in server.log.read_bytes()[begun:].decode("utf-8", "replace"):
            time.sleep(0.1)
        log = server.log.read_bytes()[begun:].decode("utf-8", "replace")
        check(f"{label}: it starts again by itself", "starts again" in log and "a backup was restored" in log, log[-500:])
        ready(server)
        time.sleep(1)
        now, seen = noted(data, library), told(server)
        check(f"{label}: nothing waits any more", not (data / "restore-pending").exists() and not (data / "restore-unpacking").exists())
        safety = data / "backups" / str(said.json.get("safety"))
        with tempfile.TemporaryDirectory() as t, zipfile.ZipFile(safety) as z:
            z.extract("user.db", t)
            kept = {f"user.db {n}": rows for n, rows in tables(Path(t) / "user.db").items()}
        for n in ("user.db likes", "user.db album_tags", "user.db playlists", "user.db profiles"):
            check(
                f"{label}: the safety copy has what was there, {n}",
                bool(kept.get(n)) and kept[n] == changed.get(n),
                (len(kept.get(n) or ()), len(changed.get(n) or ())),
            )  # type: ignore[arg-type]
        check(f"{label}: something was different before it", sum(then.get(k) != changed.get(k) for k in then) >= 6)
        return {k: (then.get(k), now.get(k)) for k in sorted({*then, *now}) if then.get(k) != now.get(k)} | {
            f"GET {k}": (views[k], seen[k]) for k in VIEWS if views[k] != seen[k]
        }
    finally:
        server.stop()
        shutil.copy(server.log, work / f"said-{name}.txt")


def no_backups(folder: Path, good: Path) -> dict[str, str]:
    """Files under a backup's name that are none: {what: name}."""
    whole, out = good.read_bytes(), {}

    def put(what: str, content: bytes) -> Path:
        out[what] = f"wax-player-backup-20200101-{len(out):06d}.zip"
        (folder / out[what]).write_bytes(content)
        return folder / out[what]

    def again(what: str, change) -> None:
        with zipfile.ZipFile(good) as z:
            files = {n: z.read(n) for n in z.namelist()}
        change(files)
        with zipfile.ZipFile(put(what, b""), "w", zipfile.ZIP_DEFLATED) as z:
            for n, content in files.items():
                z.writestr(n, content)

    def manifest(files: dict, **more) -> None:
        files["manifest.json"] = json.dumps({**json.loads(files["manifest.json"]), **more}).encode()

    put("empty", b"")
    put("text", b"not a zip at all\n" * 50)
    put("cut in the middle", whole[: len(whole) // 2])
    put("cut at its end", whole[:-30])
    put("a byte of it is another", whole[: len(whole) // 3] + bytes([whole[len(whole) // 3] ^ 0x55]) + whole[len(whole) // 3 + 1 :])
    again("no manifest", lambda f: f.pop("manifest.json"))
    again("no database", lambda f: f.pop("user.db"))
    again("the manifest is no JSON", lambda f: f.update({"manifest.json": b"{"}))
    again("the manifest is a list", lambda f: f.update({"manifest.json": b"[]"}))
    again("of another program", lambda f: manifest(f, app="other"))
    again(
        "of a newer version",
        lambda f: (
            manifest(f, version="999.1.0"),
            f.update({"manifest.json": json.dumps({k: v for k, v in json.loads(f["manifest.json"]).items() if k != "reads_from"}).encode()}),
        ),
    )
    again("the database is none", lambda f: f.update({"user.db": b"nothing" * 1000}))
    again(
        "the database is damaged",
        lambda f: f.update(
            {"user.db": b"".join(f["user.db"][:4096] if n == 0 else b"\xff" * 64 + f["user.db"][n + 64 : n + 4096] for n in range(0, len(f["user.db"]), 4096))}
        ),
    )
    again("a file that goes up", lambda f: f.update({"../outside.txt": b"x"}))
    again("a file from the root", lambda f: f.update({"/tmp/outside.txt": b"x"}))  # noqa: S108
    again("a file deep inside", lambda f: f.update({"a/b/c.txt": b"x"}))
    return out


def refusals(work: Path, source: Path, commands: dict[str, str]) -> None:
    """What both say to a file that is no backup."""
    said: dict[str, dict] = {}
    for name in ("one", "two"):
        shutil.rmtree(work / "run", ignore_errors=True)
        (work / "run").mkdir()
        p, q = both.free_ports(2)
        server = both.Server(name, commands[name], work, source, p, q)
        data = server.root / "data"
        try:
            ready(server)
            sample(server, data)
            well(server, "POST", "/api/backup/now", {})
            good = data / "backups" / well(server, "GET", "/api/backup")["backups"][0]["name"]
            time.sleep(1.5)
            then, said[name] = noted(data, True), {}
            for what, file in no_backups(data / "backups", good).items():
                r = ask(server, "POST", "/api/backup/restore", {"name": file, "confirm": "RESTORE"})
                said[name][what] = (r.status, r.body.decode("utf-8", "replace"))
                check(f"{name}: refused, {what}", 400 <= r.status < 500, said[name][what])
                check(f"{name}: nothing waits after it, {what}", not (data / "restore-pending").exists() and not (data / "restore-unpacking").exists())
            time.sleep(2)  # a restart would come after 1.5
            check(f"{name}: it did not start again", "starts again" not in server.log.read_text(errors="replace"))
            now = noted(data, True)
            check(f"{name}: nothing changed", then == now, [k for k in {*then, *now} if then.get(k) != now.get(k)])
            check(f"{name}: no file elsewhere", not list(server.root.rglob("outside.txt")) and not Path("/tmp/outside.txt").exists())  # noqa: S108
        finally:
            server.stop()
            shutil.copy(server.log, work / f"said-refusals-{name}.txt")
    for what in said["one"]:
        check(f"the same words, {what}", said["one"][what] == said["two"].get(what), (said["one"][what], said["two"].get(what)))


PNG_LARGE = b""


def main() -> int:
    global PNG_LARGE
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--one", required=True)
    p.add_argument("--two", required=True)
    p.add_argument("--work", default=both.WORK)
    a = p.parse_args()
    sys.stdout.reconfigure(line_buffering=True)
    work = Path(a.work).resolve() / "restore"
    work.mkdir(parents=True, exist_ok=True)
    source = both.music(Path(a.work).resolve())
    shutil.rmtree(work / "run", ignore_errors=True)
    (work / "run").mkdir()
    both.probe_sandbox(work)
    picture = work / "cover.png"
    both.picture(picture, "purple", 700)
    PNG_LARGE = picture.read_bytes()
    commands = {"one": a.one, "two": a.two}
    for library in (True, False):
        found = {(m, r): way(work, source, commands, m, r, library) for m, r in (("one", "one"), ("one", "two"), ("two", "one"), ("two", "two"))}
        usual = found["one", "one"]
        print(f"  by itself, also when Python restores its own: {', '.join(usual) or 'nothing'}")
        for (m, r), differences in found.items():
            if (m, r) == ("one", "one"):
                continue
            for k in sorted({*usual, *differences}):
                # the same thing is otherwise: how it is otherwise is a matter of moments
                check(
                    f"made by {m}, restored by {r}: {k}",
                    (k in usual) == (k in differences),
                    differences.get(k, "not otherwise, but it is when Python restores its own"),
                )
    refusals(work, source, commands)
    print(f"{counted} counted, {differ} differ")
    return 1 if differ else 0


if __name__ == "__main__":
    sys.exit(main())
