"""The invented libraries that measure.py asks for, made once: python3 data.py <s|m> <albums> -- <the Python server's command>
and, when m is there, ten times as much in l: python3 data.py l -- <the same>

In $WAX_PERF: lib/<size> the music (real files, silence; the same each time), data/perf-<size> the server's data after its first scan, with 15,000 invented listens.
l: the files of m ten times, as links to the same files (so no room), and its tracks written into the database, so that no scan of hours is needed.
"""

import json, os, random, shutil, sqlite3, subprocess, sys, time
from pathlib import Path
import measure as m

HERE, P = Path(__file__).parent, m.P


def listens(data, n=15_000):
    """A history over three years, as the server writes it."""
    r = random.Random(1)
    lib, user = sqlite3.connect(data / "library.db"), sqlite3.connect(data / "user.db")
    tracks = lib.execute("SELECT t.path, a.key, t.title, t.artist, t.album, t.duration FROM tracks t JOIN albums a ON a.id = t.album_id ORDER BY t.path").fetchall()
    now = time.time()
    rows = [(*r.choice(tracks), at) for at in sorted(now - r.random() * 3 * 365 * 86400 for _ in range(n))]
    user.executemany("INSERT INTO plays (track_path, album_key, title, artist, album, duration, played_at) VALUES (?,?,?,?,?,?,?)", rows)
    user.executemany(
        "INSERT INTO listens (track_path, album_key, title, artist, album, duration, started_at, ended_at, position, listened, outcome, counted, began)"
        " VALUES (?,?,?,?,?,?,?,?,?,?,'finished',1,?)",
        [(*x[:6], x[6], x[6] + x[5], x[5], x[5], x[6]) for x in rows],
    )
    user.commit()


def scanned(command, size, data):
    """The server reads the library once, and is stopped."""
    root = P / f"first-{size}"
    root.mkdir(exist_ok=True)
    s, t = m.Server(command, P / "lib" / size, data, root, False, []), time.time()
    try:
        s.start()
        s.rest()
        found = json.loads(m.ask(s.port, "/api/status", False)[3])["albums"]
        if not found:
            sys.exit(f"{size}: no album was found")
        print(size, "read in", round(time.time() - t), "s:", found, "albums", flush=True)
    finally:
        s.stop()
    shutil.rmtree(root)


def tenfold():
    """The tracks of m ten times, each in a folder of its own and with other names, in the database of l."""
    for i in range(10):
        to = P / "lib" / "l" / f"c{i}"
        to.parent.mkdir(parents=True, exist_ok=True)
        subprocess.run(["cp", *(["-cRp"] if m.MAC else ["-al"]), P / "lib" / "m", to], check=True)
    old, new = P / "data" / "perf-m", P / "data" / "perf-l.making"
    shutil.rmtree(new, ignore_errors=True)
    new.mkdir(parents=True)
    for f in ("library.db", "user.db"):
        a, b = sqlite3.connect(f"file:{old / f}?mode=ro", uri=True), sqlite3.connect(new / f)
        a.backup(b)
        a.close(), b.close()
    if (old / "settings.json").exists():
        shutil.copyfile(old / "settings.json", new / "settings.json")
    c = sqlite3.connect(new / "library.db")
    names = [r[1] for r in c.execute("PRAGMA table_info(tracks)") if r[1] != "id"]
    c.execute("CREATE TEMP TABLE was AS SELECT * FROM tracks")
    c.execute("DELETE FROM tracks")
    c.execute("DELETE FROM albums")
    for i in range(10):
        other = {"path": f"'c{i}/' || path", "folder": f"'c{i}/' || folder", "album_id": "NULL", "home_key": "''"}
        if i:
            other |= {n: f"{n} || ' {i}'" for n in ("album", "artist", "title")}
            other["album_artist"] = f"CASE WHEN album_artist = '' THEN '' ELSE album_artist || ' {i}' END"
        c.execute(f"INSERT INTO tracks ({','.join(names)}) SELECT {','.join(other.get(n, n) for n in names)} FROM was")
    c.execute("PRAGMA user_version = 0")  # the server groups them anew
    c.commit()
    return new


def main():
    at = sys.argv.index("--")
    (size, *rest), command = sys.argv[1:at], sys.argv[at + 1 :]
    m.closed_in()
    data = P / "data" / f"perf-{size}"
    if data.exists():
        return print(size, "is there already")
    if size == "l":
        new = tenfold()
    else:
        subprocess.run([sys.executable, HERE / "make_library.py", P / "lib" / size, rest[0]], check=True)
        for folder, _, files in os.walk(P / "lib" / size, topdown=False):  # a day old: what was written a moment ago counts as still arriving
            for f in (*files, "."):
                os.utime(os.path.join(folder, f), (time.time() // 1 - 86400,) * 2)
        new = P / "data" / f"perf-{size}.making"
        shutil.rmtree(new, ignore_errors=True)
        new.mkdir(parents=True)
    scanned(command, size, new)
    if size != "l":
        listens(new)
    new.rename(data)  # last: half of one is never taken for a whole


if __name__ == "__main__":
    main()
