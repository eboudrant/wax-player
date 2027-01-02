"""Does a large library fit into little memory?

large.py --music FOLDER --known FOLDER [--complete 1] [--near 5] [--later 5] [--bound 440] [--expect-limit 512] COMMAND...
large.py --sum-up FILE...      the outputs of several such runs, taken together

Three kinds of scans, each counted:
  complete  from an empty data folder to the end, in one process
  near      from a database that knows most of the files already (--known, copied): how much is held grows with what is known, so this is the end of a complete one
  later     with nothing new, as at every start, on the folder of a scan before
In the first `near` one, once nine tenths are read, two clients ask for the catalog and the list of albums at the same time: all of it has to be answered
(--without-clients: not in this run).

What is counted is the highest sum that cannot be given back: anon, shmem and kernel of the container's memory.stat, without slab_reclaimable (the names of all those
files), with all programs in there, ffmpeg and ffprobe too, and this test. It is looked at ten times a second. Written beside it: the server alone, the whole with the
system's copies of files, which grows to any limit by itself, this test's own part, and of the sum the kernel's part at that moment.
Without a container it is what /proc says of the server and all its children (resident pages that are not shared, and VmSwap), and --kernel-share on top: what the kernel needs for them, which /proc does not
say, as it was measured in a container. Such numbers are marked, and above 400 MB they do not count as passed by themselves.
The limit's events oom and oom_kill have to stay as they are. After each scan: integrity_check of both databases, and the number of albums and tracks.

--expect-limit: it ends with 2, and has tested nothing, when it does not see this limit where the server looks for it. A complete scan that peaks more than a tenth above
the near ones is told in a line of its own: then these do not stand for it. Last line: N counted, M differ."""

import argparse
import http.client
import json
import os
import re
import shutil
import signal
import socket
import sqlite3
import subprocess
import sys
import tempfile
import threading
import time
from pathlib import Path

V2, V1 = Path("/sys/fs/cgroup"), Path("/sys/fs/cgroup/memory")


def read(path: Path) -> str:
    try:
        return path.read_text()
    except OSError:
        return ""


def limit() -> int | None:
    """MB, as this container has it."""
    for path in (V2 / "memory.max", V1 / "memory.limit_in_bytes"):
        if (said := read(path).strip()).isdigit() and int(said) < 1 << 50:
            return int(said) >> 20
    return None


def numbers(text: str) -> dict[str, int]:
    return {k: int(v) for k, v in re.findall(r"^(\w+) (\d+)$", text, re.M)}


def children(pid: int) -> list[int]:
    found, todo = [], [pid]
    while todo:
        found.append(one := todo.pop())
        for task in Path(f"/proc/{one}/task").glob("*/children"):
            todo += map(int, read(task).split())
    return found


PAGE = os.sysconf("SC_PAGESIZE")


def anon(pid: int) -> int:
    """What a program holds by itself, in bytes, also what of it is in the swap. By statm: the names that /proc/<pid>/status has for it are newer than Linux 4.4."""
    pages = read(Path(f"/proc/{pid}/statm")).split()
    swap = re.search(r"^VmSwap:\s+(\d+)", read(Path(f"/proc/{pid}/status")), re.M)
    return (int(pages[1]) - int(pages[2])) * PAGE + (int(swap[1]) << 10 if swap else 0) if len(pages) > 2 else 0


class Held:
    """The highest of each, in bytes, until it is stopped."""

    def __init__(self, pid: int, share: int):
        self.share = share << 20
        self.pid, self.most, self.over = pid, {"held": 0, "server": 0, "whole": 0, "test": 0}, threading.Event()
        self.kernel = 0  # of `held`, at its highest
        self.looks, self.began = 0, time.monotonic()
        self.thread = threading.Thread(target=self._look, daemon=True)
        self.thread.start()

    def _look(self) -> None:
        while not self.over.wait(0.1):
            kernel = self.share
            if now := numbers(read(V2 / "memory.stat")):
                kernel = now.get("kernel", 0) - now.get("slab_reclaimable", 0)
                held, whole = now["anon"] + now["shmem"] + kernel, int(read(V2 / "memory.current") or 0)
            elif now := numbers(read(V1 / "memory.stat")):
                kernel = int(read(V1 / "memory.kmem.usage_in_bytes") or 0)
                held = now["total_rss"] + now.get("total_shmem", 0) + kernel
                whole = int(read(V1 / "memory.usage_in_bytes") or 0)
            else:
                held = whole = sum(anon(p) for p in children(self.pid)) + self.share
            self.looks += 1
            if held > self.most["held"]:
                self.kernel = kernel
            for name, value in (("held", held), ("server", anon(self.pid)), ("whole", whole), ("test", anon(os.getpid()))):
                self.most[name] = max(self.most[name], value)

    def stop(self) -> dict[str, int]:
        self.over.set()
        self.thread.join()
        return {k: v >> 20 for k, v in self.most.items()} | {"kernel": -(-self.kernel >> 20), "a second": round(self.looks / max(0.1, time.monotonic() - self.began), 1)}


def events() -> tuple[int, int]:
    """(oom, oom_kill) of this container until now."""
    now = numbers(read(V2 / "memory.events")) or numbers(read(V1 / "memory.oom_control"))
    return now.get("oom", 0), now.get("oom_kill", 0)


def compared(peaks: dict[str, list[int]]) -> None:
    for kind, all_ in peaks.items():
        if all_:
            print(f"{kind}: {len(all_)} finished, highest peak {max(all_)} MB")
    if peaks["complete"] and peaks["near"] and max(peaks["complete"]) > 1.1 * max(peaks["near"]):
        above = 100 * max(peaks["complete"]) / max(peaks["near"]) - 100
        print(f"ATTENTION: a complete scan peaks {above:.0f} percent above the near ones. These do not stand for it: three complete scans are wanted")


def sum_up(files: list[str]) -> int:
    peaks: dict[str, list[int]] = {"complete": [], "near": [], "later": []}
    counted = wrong = clients = 0
    for name in files:
        for line in Path(name).read_text().splitlines():
            if m := re.match(r"(ok  |FAIL) (complete|near|later) \d+: (\d+) MB", line):
                print(f"{Path(name).stem}: {line}")
                counted, wrong, clients = counted + 1, wrong + (m[1] == "FAIL"), clients + ("two clients answered" in line)
                if "killed" not in line and "not done in" not in line:
                    peaks[m[2]].append(int(m[3]))
    compared(peaks)
    print(f"the two clients were answered in {clients} of the scans{'' if clients else ': ATTENTION, it has to be one at least'}")
    print(f"{counted} counted, {wrong} differ")
    return 1 if wrong or not counted or not clients else 0


def main() -> int:
    if sys.argv[1:2] == ["--sum-up"]:
        return sum_up(sys.argv[2:])
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--music", required=True)
    p.add_argument("--known", help="a folder with library.db and user.db")
    p.add_argument("--complete", type=int, default=1)
    p.add_argument("--near", type=int, default=5)
    p.add_argument("--later", type=int, default=5)
    p.add_argument("--bound", type=int, default=440, help="MB")
    p.add_argument("--expect-limit", type=int, help="MB")
    p.add_argument("--kernel-share", type=int, default=0, help="MB, for a machine without such a container")
    p.add_argument("--workers", default="2", help="SCAN_WORKERS")
    p.add_argument("--minutes", type=float, default=180, help="for one scan")
    p.add_argument("--tracks", type=int, help="how many there have to be (default: as many as music files)")
    p.add_argument("--without-clients", action="store_true")
    p.add_argument("--cwd")
    p.add_argument("command", nargs=argparse.REMAINDER)
    a = p.parse_args()
    there = limit()
    if a.expect_limit and there != a.expect_limit:
        print(f"no limit of {a.expect_limit} MB is seen here ({'none' if there is None else f'{there} MB'}): nothing was tested")
        return 2
    in_container = bool(read(V2 / "memory.stat") or read(V1 / "memory.stat"))
    if not in_container and not a.kernel_share:
        p.error("no container here: --kernel-share has to say what the kernel's part was in one")
    if a.near and not a.known:
        p.error("--near needs --known")
    kinds = (".flac", ".mp3", ".m4a", ".wav", ".aiff", ".aif")
    tracks = a.tracks or sum(f.lower().endswith(kinds) for _, _, names in os.walk(a.music) for f in names)
    print(f"{tracks} tracks expected; limit {'none' if there is None else f'{there} MB'}, bound {a.bound} MB, {a.workers} workers", flush=True)
    counted = wrong = 0
    peaks: dict[str, list[int]] = {"complete": [], "near": [], "later": []}
    first_end: list[tuple] = []

    def ask(port: int, path: str, wait: float = 120) -> bytes:
        """A small answer as it is; of a large one only its first bytes, so that it is not held here."""
        c = http.client.HTTPConnection("127.0.0.1", port, timeout=wait)
        try:
            c.request("GET", path)
            r = c.getresponse()
            begin = r.read(1 << 16)
            while r.read(1 << 16):
                pass
            if r.status != 200:
                raise OSError(f"{path}: {r.status}")
            return begin
        finally:
            c.close()

    def clients(port: int) -> list[str]:
        """Two at the same time, each for the catalog and the albums. What went wrong."""
        bad: list[str] = []

        def one() -> None:
            for path in ("/api/catalog", "/api/albums"):
                try:
                    ask(port, path)
                except (OSError, http.client.HTTPException) as e:
                    bad.append(f"{path}: {e!r}")

        both = [threading.Thread(target=one) for _ in range(2)]
        [t.start() for t in both]
        [t.join() for t in both]
        return bad

    def scan(folder: Path, kind: str, n: int, with_clients: bool = False) -> None:
        nonlocal counted, wrong
        with socket.create_server(("127.0.0.1", 0)) as s:
            port = s.getsockname()[1]
        env = {**os.environ, "SCAN_WORKERS": a.workers, "SCAN_INTERVAL_MIN": "0", "SCAN_CHECK_MIN": "0"}
        before, asked, told = events(), None, ""
        with open(folder / "said.txt", "ab") as log:
            server = subprocess.Popen([*a.command, "--port", str(port), "--data", str(folder / "library"), "--music", a.music, "--offline"], cwd=a.cwd, env=env, stdout=log, stderr=log)
        held, began, done = Held(server.pid, a.kernel_share), time.monotonic(), False
        while server.poll() is None and time.monotonic() - began < a.minutes * 60 and not done:
            time.sleep(1)
            try:
                now = json.loads(ask(port, "/api/status", 30))["scan"]
            except (OSError, http.client.HTTPException, ValueError):
                continue
            done = bool(now["finished_at"]) and not now["running"]
            if with_clients and asked is None and now["total"] and now["done"] >= 0.9 * now["total"]:
                asked = clients(port)
        took, ended = time.monotonic() - began, server.poll()
        most = held.stop()
        if ended is None:
            server.send_signal(signal.SIGTERM)
            try:
                server.wait(60)
            except subprocess.TimeoutExpired:
                server.kill()
                server.wait()
        said, end = [], (0, 0)
        for name in ("library.db", "user.db"):
            c = sqlite3.connect(folder / "library" / name)
            try:
                said.append(c.execute("PRAGMA integrity_check").fetchone()[0])
                if name == "library.db":
                    end = tuple(c.execute(f"SELECT COUNT(*) FROM {t}").fetchone()[0] for t in ("albums", "tracks"))
            except sqlite3.Error as e:
                said.append(repr(e))
            finally:
                c.close()
        first_end.append(end)
        bad = [] if done else [f"it ended by itself or was killed ({ended})" if ended is not None else f"not done in {a.minutes:.0f} minutes"]
        bad += [f"above {a.bound} MB"] if most["held"] > a.bound else []
        bad += [f"integrity_check: {said}"] if said != ["ok", "ok"] else []
        bad += [f"{end[1]} tracks and not {tracks}"] if end[1] != tracks else []
        bad += [f"{end[0]} albums and not {first_end[0][0]}"] if end[0] != first_end[0][0] else []
        bad += [f"the limit's events: oom, oom_kill {before} and then {after}"] if (after := events()) != before else []
        bad += [f"looked at only {most['a second']} times a second"] if most["a second"] < 4 else []
        if with_clients:
            bad += ["the two clients were never asked"] if asked is None else asked
            told = ", two clients answered" if asked == [] else ""
        if done:
            peaks[kind].append(most["held"])
        counted, wrong = counted + 1, wrong + bool(bad)
        print(
            f"{'FAIL' if bad else 'ok  '} {kind} {n}: {most['held']} MB at most{'' if in_container else f' (measured without a limit, {a.kernel_share} of it taken for the kernel)'}, the server alone {most['server']}, the kernel {most['kernel']} of it, whole with copies of files {most['whole']}, this test {most['test']};"
            f" {took:.0f} s, {end[0]} albums, {end[1]} tracks{told}{'; ' + '; '.join(bad) if bad else ''}",
            flush=True,
        )

    def with_folder(work) -> None:
        folder = Path(tempfile.mkdtemp(prefix="large-"))
        try:
            (folder / "library").mkdir()
            work(folder)
        finally:
            shutil.rmtree(folder, ignore_errors=True)

    def near(folder: Path, n: int, later: int) -> None:
        for name in ("library.db", "user.db"):
            shutil.copyfile(Path(a.known, name), folder / "library" / name)
        scan(folder, "near", n, with_clients=n == 1 and not a.without_clients)
        for k in range(later):
            scan(folder, "later", k + 1)

    for n in range(1, a.near + 1):
        with_folder(lambda folder, n=n: near(folder, n, a.later if n == a.near else 0))
    for n in range(1, a.complete + 1):
        with_folder(lambda folder, n=n: (scan(folder, "complete", n), [scan(folder, "later", k + 1) for k in range(0 if a.near else a.later)]))
    compared(peaks)
    if not in_container and max(map(max, filter(None, peaks.values())), default=0) > 400:
        print("ATTENTION: above 400 MB, measured without a limit: this does not count as passed by itself")
    print(f"{counted} counted, {wrong} differ")
    return 1 if wrong or not counted else 0


if __name__ == "__main__":
    sys.exit(main())
