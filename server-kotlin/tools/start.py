"""Does the program start with nothing there yet? start.py --music FOLDER --python COMMAND COMMAND

With an empty data folder: the version it says (as Python's), the first answer, the scan, a second start on what the first one left, and how it ends. And an error
inside, as a table of its database is gone: does its log say where it was? Python's line is shown beside it. And the way back: Python's server starts on the data that the
program has written, and finds the same."""

import argparse
import json
import re
import shlex
import shutil
import signal
import socket
import sqlite3
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
from pathlib import Path

KOTLIN = Path(__file__).resolve().parents[1]
ROOT = KOTLIN.parent  # the Python server


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--music", required=True)
    p.add_argument("--python", required=True)
    p.add_argument("command")
    a = p.parse_args()
    command = shlex.split(a.command)
    data = Path(tempfile.mkdtemp(prefix="start-"))
    seen: list[bool] = []

    def check(what: str, good: bool, more: object = "") -> None:
        seen.append(good)
        print(f"{'ok  ' if good else 'FAIL'} {what}: {more}", flush=True)

    def version(words: list[str]) -> tuple[int, str]:
        r = subprocess.run([*words, "--data", str(data / "none"), "--version"], cwd=ROOT, capture_output=True, text=True, timeout=120)
        return r.returncode, r.stdout

    def where(words: list[str], name: str) -> str:
        """What the log of this server says of an error inside."""
        with socket.create_server(("127.0.0.1", 0)) as s:
            port = s.getsockname()[1]
        folder = data / name
        with open(data / f"{name}.txt", "wb") as log:
            server = subprocess.Popen([*words, "--port", str(port), "--data", str(folder), "--music", a.music, "--offline"], cwd=ROOT, stdout=log, stderr=log)
        gone, until = False, time.monotonic() + 120
        try:
            while time.monotonic() < until and server.poll() is None:
                try:
                    with urllib.request.urlopen(f"http://127.0.0.1:{port}/api/{'albums/1' if gone else 'status'}", timeout=10) as r:
                        d = json.loads(r.read())
                    if d.get("tracks") and not gone and not d["scan"]["running"]:
                        c = sqlite3.connect(folder / "library.db")
                        c.execute("DROP TABLE albums")
                        c.commit()
                        c.close()
                        gone = True
                except urllib.error.HTTPError:
                    break
                except OSError:
                    pass
                time.sleep(0.05)
        finally:
            server.terminate()
            server.wait(20)
        said = re.search(r"error on GET /api/albums/1: (.*)", (data / f"{name}.txt").read_text(errors="replace"))
        return said[1] if said else "nothing"

    def finds(port: int) -> list:
        """What a search, the albums and the catalog say."""
        out = []
        for path in ("/api/albums", "/api/search?q=a", "/api/catalog", "/api/tracks?limit=500"):
            with urllib.request.urlopen(f"http://127.0.0.1:{port}{path}", timeout=30) as r:
                out.append(json.loads(r.read()))
        return out

    def run(n: int | str, command: list[str] = command) -> int | None:
        with socket.create_server(("127.0.0.1", 0)) as s:
            port = s.getsockname()[1]
        began, first, d = time.monotonic(), None, {}
        with open(data / "said.txt", "ab") as log:
            server = subprocess.Popen([*command, "--port", str(port), "--data", str(data / "library"), "--music", a.music, "--offline"], cwd=ROOT, stdout=log, stderr=log)
        scans = True
        while time.monotonic() < began + 120 and server.poll() is None and scans:
            try:
                with urllib.request.urlopen(f"http://127.0.0.1:{port}/api/status", timeout=10) as r:
                    d = json.loads(r.read())
            except OSError:
                time.sleep(0.01)
                continue
            first = first or time.monotonic() - began
            scans = not d["tracks"] or bool((d.get("scan") or {}).get("running"))
            time.sleep(0.05)
        check(f"start {n}, the first answer", first is not None, f"after {first or 0:.2f} s")
        check(f"start {n}, the scan", not scans, f"{d.get('tracks')} tracks, {d.get('albums')} albums")
        try:
            found.append(finds(port))
        except OSError as e:
            check(f"start {n}, what it finds", False, repr(e))
        asked = time.monotonic()
        server.send_signal(signal.SIGTERM)
        try:
            code = server.wait(20)
        except subprocess.TimeoutExpired:
            server.kill()
            code = server.wait()
        took = time.monotonic() - asked
        check(f"start {n}, it ends when asked", code == 0 and took < 8, f"with {code} after {took:.2f} s")
        return d.get("tracks")

    ours, theirs = version(command), version(shlex.split(a.python))
    check("its version", ours == theirs and ours[0] == 0, ours[1].strip())
    found: list = []
    one, two = run(1), run(2)
    check("the second start finds the same", bool(one) and one == two, f"{one}, {two}")
    check("its databases are there", all((data / "library" / n).is_file() for n in ("library.db", "user.db")), "library.db, user.db")
    run("Python, on the same data", shlex.split(a.python))
    check("the way back: Python finds the same in what the program wrote", len(found) == 3 and found[1] == found[2], f"{[len(json.dumps(x)) for x in found]} bytes")
    said, theirs = where(command, "ours"), where(shlex.split(a.python), "python")
    places = re.findall(r"(\w+)\.(?:kt|py):([1-9]\d*) (\S+)", said)
    check("an error inside, where it was", bool(places) and places[0][0] == (re.search(r"(\w+)\.py:", theirs) or [0, "?"])[1], f"{said}\n       Python: {theirs}")
    if not all(seen):
        print((data / "said.txt").read_bytes()[-3000:].decode("utf-8", "replace"))
    shutil.rmtree(data, ignore_errors=True)
    print(f"{len(seen)} counted, {seen.count(False)} differ")
    return 0 if all(seen) else 1


if __name__ == "__main__":
    sys.exit(main())
