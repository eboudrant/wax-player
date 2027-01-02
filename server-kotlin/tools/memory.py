"""How much memory does a server take? On Linux, where the system tells it: memory.py --music FOLDER [--data FOLDER] [options] COMMAND...

Starts COMMAND with --port, --data, --music and --offline added, waits for the end of the scan, and then
  new      3,000 questions, one after the other, each on a connection of its own
  many     30 at once for a minute, each on a connection of its own; then quiet, nothing for a minute. Both --rounds times
  catalog  the whole catalog, asked once; after a moment five times, one after the other
  five     five whole catalogs at once, and quiet
and says after each part what the server holds then, and the most it held meanwhile. --data: a folder with databases, which is copied first (else an empty one).

Exit code 1: it ended by itself, did not answer, held more than --limit at some moment (not asked of `five`, which it only has to outlive), more than --many with 30
at once, more than --quiet after a quiet minute, more than --catalog with one catalog, or the last round ended a quarter higher than the first."""

import argparse
import http.client
import json
import shutil
import signal
import socket
import subprocess
import sys
import tempfile
import threading
import time
from pathlib import Path

ASKED = ("/api/albums", "/api/search?q=a", "/api/hello", "/api/player", "/")


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--music", required=True)
    p.add_argument("--data")
    p.add_argument("--limit", type=int, default=512, help="MB, at any moment")
    p.add_argument("--many", type=int, default=200, help="MB, the most with 30 at once")
    p.add_argument("--quiet", type=int, default=100, help="MB, after a quiet minute")
    p.add_argument("--catalog", type=int, default=400, help="MB, the most with one whole catalog")
    p.add_argument("--rounds", type=int, default=3)
    p.add_argument("--seconds", type=float, default=60, help="how long `many` and `quiet` last")
    p.add_argument("--questions", type=int, default=3000)
    p.add_argument("--only", default="scan new many catalog five", help="these parts")
    p.add_argument("--cwd", default=None)
    p.add_argument("command", nargs=argparse.REMAINDER)
    a = p.parse_args()
    parts = a.only.split()
    with socket.create_server(("127.0.0.1", 0)) as s:
        port = s.getsockname()[1]
    data = tempfile.mkdtemp(prefix="memory-")
    library = Path(data, "library")
    library.mkdir()
    for f in ("library.db", "user.db"):
        if a.data:
            shutil.copyfile(Path(a.data, f), library / f)
    log = open(Path(data) / "said.txt", "wb")
    words = [*a.command, "--port", str(port), "--data", str(library), "--music", a.music, "--offline"]
    server = subprocess.Popen(words, cwd=a.cwd, stdout=log, stderr=subprocess.STDOUT)
    wrong: list[str] = []

    def held(name: str) -> int:
        line = next(x for x in Path(f"/proc/{server.pid}/status").read_text().splitlines() if x.startswith(name))
        return int(line.split()[1]) // 1024

    def ask(path: str, wait: float = 60) -> bytes:
        c = http.client.HTTPConnection("127.0.0.1", port, timeout=wait)
        try:
            c.request("GET", path)
            r = c.getresponse()
            b = r.read()
            if r.status != 200:
                raise OSError(f"{path}: {r.status}")
            return b
        finally:
            c.close()

    def part(name: str, work, most_of_all: int | None = a.limit, at_end: int | None = None) -> int:
        Path(f"/proc/{server.pid}/clear_refs").write_text("5")  # the most it held is counted anew from here
        began = time.monotonic()
        said = work()
        now, most = held("VmRSS"), held("VmHWM")
        print(f"  {name:<9} {now:>4} MB at its end, {most:>4} MB at most   {said} in {time.monotonic() - began:.1f} s", flush=True)
        if most_of_all and most > most_of_all:
            wrong.append(f"{name}: {most} MB at most, and not {most_of_all}")
        if at_end and now > at_end:
            wrong.append(f"{name}: {now} MB at its end, and not {at_end}")
        return now

    def scan() -> str:
        until = time.monotonic() + 1800
        while time.monotonic() < until:
            try:
                d = json.loads(ask("/api/status"))
                if d["scan"]["finished_at"] and not d["scan"]["running"]:
                    return f"{d['albums']} albums, {d['tracks']} tracks"
            except OSError:
                if server.poll() is not None:
                    raise
            time.sleep(0.1)
        raise OSError("no end of the scan")

    def new() -> str:
        for n in range(a.questions):
            ask(ASKED[n % len(ASKED)])
        return f"{a.questions} questions"

    def together(n: int, work) -> None:
        errors: list[str] = []

        def one(k: int) -> None:
            try:
                work(k, errors)
            except (OSError, http.client.HTTPException) as e:
                errors.append(repr(e))

        threads = [threading.Thread(target=one, args=(k,)) for k in range(n)]
        [t.start() for t in threads]
        [t.join() for t in threads]
        if errors:
            raise OSError(errors[0])

    def many() -> str:
        until, count = time.monotonic() + a.seconds, [0] * 30

        def asks(k: int, errors: list) -> None:
            while time.monotonic() < until and not errors:
                ask(ASKED[(k + count[k]) % len(ASKED)])
                count[k] += 1

        together(30, asks)
        return f"{sum(count)} questions"

    def quiet() -> str:
        time.sleep(a.seconds)
        return "nothing"

    def catalogs(n: int) -> str:
        return f"{n} catalogs of {sum(len(ask('/api/catalog', 300)) for _ in range(n)) / n / 1e6:.1f} MB"

    def five() -> str:
        together(5, lambda k, errors: ask("/api/catalog", 300))
        return "5 catalogs at once"

    try:
        part("scan", scan)
        if "new" in parts:
            part("new", new)
        ends = []
        for n in range(1, a.rounds + 1) if "many" in parts else ():
            part(f"many, {n}", many, a.many)
            ends.append(part(f"quiet, {n}", quiet, at_end=a.quiet))
        if ends and ends[-1] > ends[0] * 1.25 + 5:
            wrong.append(f"it grows: {ends} MB")
        if "catalog" in parts:
            part("catalog", lambda: catalogs(1), a.catalog)
            part("catalogs", lambda: catalogs(5), a.catalog)
        if "five" in parts:
            part("five", five, None)
            part("quiet", quiet)
    except (OSError, http.client.HTTPException, StopIteration) as e:
        time.sleep(0.5)
        wrong.append(f"it did not answer: {e!r}, {'ended with ' + str(server.returncode) if server.poll() is not None else 'it runs still'}")
    finally:
        if server.poll() is None:
            server.send_signal(signal.SIGTERM)
            try:
                server.wait(20)
            except subprocess.TimeoutExpired:
                server.kill()
                server.wait()
        log.close()
        if any("did not answer" in x for x in wrong):
            print("  its last words: " + Path(data, "said.txt").read_bytes()[-400:].decode("utf-8", "replace"))
        shutil.rmtree(data, ignore_errors=True)
    print(f"  {'NOT as it should be: ' + '; '.join(wrong) if wrong else 'within its bounds'}")
    return 1 if wrong else 0


if __name__ == "__main__":
    sys.exit(main())
