#!/usr/bin/env python3
"""Starts two servers on the same invented data and sends all odd requests to both: raw.py, paths.py, then kinds.py.

    python3 pair.py                                     Python against Python: nothing may differ
    python3 pair.py --two "java -cp x.jar server.MainKt"    Python against Kotlin

Each command gets "--music DIR --data DIR --port N --offline" added and runs in the folder that holds server.py, with the same settings (both.py's).
The music is both.py's. The data is made once by the first command: it reads the music, then it is told over HTTP what an owner sets (a second profile,
tags, likes, a playlist, a PIN, the port for outside with its name, two devices with an invitation). Only the sessions of who signed in are written
by hand, as the way there leads over the internet. Then each server gets a copy.

Nothing but this machine may be reached: on a Mac this starts itself anew under sandbox-exec, if it is not shut in already. On Linux it has to be
started without a network, as `python3 shut.py python3 pair.py` does. Either way it looks for itself before it starts anything, and ends if it finds a way out.

--work DIR: where the music is kept between runs, and the data and the logs of the last one (else a new folder, deleted after a run without a difference).
SHARE=2/6 in the environment: the second of six machines, with its part of paths.py; raw.py and kinds.py are on the first, which has none of paths.py.
Exit code: 0, 1 when something differs that these three do not know of, 2 when this could not run.
"""

import argparse
import hashlib
import json
import os
import shlex
import shutil
import signal
import socket
import subprocess
import sys
import tempfile
import time
from pathlib import Path

sys.dont_write_bytecode = True
HERE = Path(__file__).resolve().parent
sys.path[:0] = [str(HERE), str(HERE.parent)]

import both  # noqa: E402 - the folder above

import new_features  # noqa: E402
import raw  # noqa: E402
import shut  # noqa: E402

PROJECT = both.PROJECT  # with server.py
SHUT_IN = "PAIR_SHUT_IN"  # in the environment of the second start
BEYOND = ("192.0.2.1", "8.8.8.8", "192.168.1.1", "10.0.0.1", "239.255.255.250", "224.0.0.251", "2001:db8::1", "ff02::fb")


def die(message: str) -> None:
    print(f"pair.py: {message}", file=sys.stderr)
    sys.exit(2)


# -- nothing but this machine -----------------------------


def ways_out() -> list[str]:
    """What could be reached beyond this machine. On Linux shut.py says it. On a Mac it is asked without sending anything: a datagram socket that connects only
    looks for its way."""
    if sys.platform == "linux":
        return shut.look()
    found = []
    for address in BEYOND:
        with socket.socket(socket.AF_INET6 if ":" in address else socket.AF_INET, socket.SOCK_DGRAM) as s:
            try:
                s.connect((address, 9))
                found.append(address)
            except PermissionError:
                pass
            except OSError as e:  # it has to be forbidden: that there is no way just now says nothing about later
                found.append(f"{address} ({e.strerror})")
    if not found:  # and the same by TCP, to an address of nobody
        with socket.socket() as s:
            s.settimeout(1)
            try:
                s.connect(("192.0.2.1", 9))
                found.append("192.0.2.1 by TCP")
            except TimeoutError:
                found.append("192.0.2.1 by TCP")
            except OSError:
                pass
    return found


def shut_in() -> None:
    """Goes on only when nothing but this machine can be reached, and this machine can."""
    out = ways_out()
    if out and sys.platform == "darwin" and not os.environ.get(SHUT_IN):
        words = ["/usr/bin/sandbox-exec", "-p", both.SANDBOX, sys.executable, *sys.argv]
        os.execve(words[0], words, {**os.environ, SHUT_IN: "1"})
    if out:
        die(f"a way out of this machine: {', '.join(out)}. Nothing was started. On Linux it runs so: python3 shut.py python3 pair.py")
    with socket.create_server(("127.0.0.1", 0)) as s:
        socket.create_connection(s.getsockname(), timeout=2).close()


# -- a server ---------------------------------------------


class Running:
    def __init__(self, name: str, command: str, folder: Path, music: Path):
        self.name, self.folder, self.log = name, folder, folder / "said.txt"
        for sub in ("data", "home", "tmp"):
            (folder / sub).mkdir(parents=True, exist_ok=True)
        self.home, self.door = both.free_ports(2)
        words = [*shlex.split(command), "--music", str(music), "--data", str(folder / "data"), "--port", str(self.home), "--offline"]
        env = {k: os.environ[k] for k in ("PATH", "JAVA_HOME", "WAX_ROOT") if k in os.environ}
        env |= {"HOME": str(folder / "home"), "TMPDIR": str(folder / "tmp"), "OUTSIDE_PORT": str(self.door), **both.SETTINGS}
        with self.log.open("wb") as out:
            self.proc = subprocess.Popen(words, cwd=PROJECT, env=env, stdin=subprocess.DEVNULL, stdout=out, stderr=subprocess.STDOUT)

    def until(self, what: str, there, seconds: float = 60):
        """Waits for `there()` to give something, and gives it back."""
        end = time.monotonic() + seconds
        while time.monotonic() < end:
            if self.proc.poll() is not None:
                break
            if found := there():
                return found
            time.sleep(0.1)
        self.stop()
        die(f"{self.name}: {what} did not come:\n{self.log.read_text(errors='replace')[-2000:]}")

    def ask(self, method: str, path: str, *heads: str, body=None, door: bool = False):
        """The answer as JSON; None when there is none."""
        answer = raw.receive(raw.send(self.door if door else self.home, raw.request(method, path, *heads, body=body)))
        try:
            return json.loads(answer.partition(b"\r\n\r\n")[2]) if answer.startswith(b"HTTP/1.0 20") else None
        except ValueError:
            return None

    def do(self, path: str, body: dict, *heads: str, door: bool = False) -> dict:
        """A change that has to work."""
        said = self.ask("POST", path, *heads, body=body, door=door)
        if said is None:
            self.stop()
            die(f"{self.name} refused {path}:\n{self.log.read_text(errors='replace')[-1000:]}")
        return said

    def has_read(self) -> bool:
        s = self.ask("GET", "/api/status")
        return bool(s and not s["scan"]["running"] and s["scan"]["finished_at"])

    def has_looked(self) -> bool:
        """For players, as it does for some seconds after its start: meanwhile /api/renderers says so, and each server is through in its own moment."""
        s = self.ask("GET", "/api/renderers")
        return bool(s and not s["searching"] and s["last_search"])

    def is_open(self) -> bool:
        return both.listens(self.home) and both.listens(self.door)

    def stop(self) -> None:
        if self.proc.poll() is None:
            self.proc.terminate()
            try:
                self.proc.wait(15)
            except subprocess.TimeoutExpired:
                self.proc.kill()
                self.proc.wait()


# -- the data ---------------------------------------------


def make_data(command: str, folder: Path, music: Path) -> dict[str, str]:
    """Runs one server once, tells it what an owner sets, and stops it. The keys of everybody in there, by raw.KEYS' names."""
    s = Running("the first run", command, folder, music)
    try:
        s.until("the end of its first scan", s.has_read)
        # what is worked out when it is first asked for: so that it is there, and no matter of moments later
        for a in s.ask("GET", "/api/albums"):
            s.until("the colour of a cover", lambda a=a: (x := s.ask("GET", f"/api/albums/{a['id']}")) and (x["cover_color"] is not None or not a["art_hash"]))
        songs = [t["id"] for t in s.ask("GET", "/api/tracks?limit=500")["tracks"]]
        for t in songs:
            for what in ("waveform", "meters"):
                s.ask("GET", f"/api/tracks/{t}/{what}")
        s.do("/api/backup/settings", {"time": both.far_from_now()})
        s.do("/api/settings/podcasts", {"on": True})
        s.do("/api/like", {"kind": "track", "id": songs[0], "liked": True})
        s.do("/api/playlists", {"name": "One", "track_ids": songs[:3]})
        second = next(p["id"] for p in s.do("/api/profiles", {"name": "Second"})["profiles"] if p["id"] != "main")
        token = {"admin": s.do("/api/admin/pin", {"pin": raw.PIN, "token": True})["token"]}
        token["admin_leaves"] = s.do("/api/admin/unlock", {"pin": raw.PIN, "token": True})["token"]
        admin = f"X-Wax-Admin: {token['admin']}"
        s.do("/api/outside/address", {"host": raw.NAME}, admin)
        s.do("/api/outside/client", {"client_id": "invented.apps.googleusercontent.com", "client_secret": "invented-secret"}, admin)
        people = {"first@example.com": "main", "second@example.com": second}
        for address, profile in people.items():
            s.do("/api/outside/people", {"address": address, "profile": profile}, admin)
        s.do("/api/outside/switch", {"on": True}, admin)
        s.do("/api/settings/jam", {"on": True}, admin)  # only with the port for outside
        s.until("the port for outside", s.is_open)
        third = next(p["id"] for p in s.do("/api/profiles", {"name": "Third"}, admin)["profiles"] if p["id"] not in ("main", second))
        for name, key, profile in (("device", "k" * 43, "main"), ("device_leaves", "g" * 43, "main"), ("device_gone", "c" * 43, third)):
            secret = s.do("/api/outside/invite", {"profile": profile}, admin)["text"].split("/")[5]
            s.do("/auth/join", {"secret": secret, "key": key, "device": "A tablet"}, door=True)
            token[name] = key
        s.do(f"/api/profiles/{third}/remove", {}, admin)
    finally:
        s.stop()
    data, now, mark = folder / "data", int(time.time()), "0123456789abcdef"
    settings = json.loads((data / "google-signin.json").read_text())
    settings["people"] = [{**p, "number": "1", "mark": mark} for p in settings["people"]]
    (data / "google-signin.json").write_text(json.dumps(settings))
    first, other = people
    token |= {"session": "signed-in-one", "other": "signed-in-two", "leaves": "signed-in-three"}
    whose = {token["session"]: first, token["other"]: other, token["leaves"]: first}
    sessions = {
        hashlib.sha256(key.encode()).hexdigest(): {"address": address, "mark": mark, "browser": "A browser", "made": now, "used": now}
        for key, address in whose.items()
    }
    (data / "signed-in.json").write_text(json.dumps({"sessions": sessions, "known": {}}))
    return token


# -- the run ----------------------------------------------


def run(tool: str, servers: list[Running], keys: Path) -> int:
    """Calls one of the three, and gives back its exit code."""
    one, two = servers
    words = ["--one", one.home, "--two", two.home, "--door-one", one.door, "--door-two", two.door, "--token", keys]
    began, last = time.monotonic(), ""
    print(f"{tool}:")
    with subprocess.Popen([sys.executable, str(HERE / tool), *map(str, words)], stdout=subprocess.PIPE, text=True) as p:
        for line in p.stdout:
            print("  " + line, end="")
            last = line
    print(f"  ({time.monotonic() - began:.0f} s)")
    if p.returncode not in (0, 1) or " counted, " not in last:
        die(f"{tool} did not come to its end")
    return p.returncode


def new_ones(one: Running, two: Running) -> int:
    """Whether new.txt names every word that only Kotlin says."""
    said = [s.ask("GET", "/api/hello") for s in (one, two)]
    bad = new_features.wrong(*(x["can"] if x else [] for x in said))
    print("new.txt:")
    for line in bad:
        print(f"  {line}")
    print(f"  {len(new_features.FEATURES) + 1} counted, {len(bad)} differ")
    return 1 if bad else 0


def main() -> int:
    python = f"{shlex.quote(sys.executable)} server.py"
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--one", metavar="COMMAND", default=python, help="the first server (default: the Python one)")
    p.add_argument("--two", metavar="COMMAND", default=python, help="the second one (default: the Python one)")
    p.add_argument("--work", metavar="DIR", help="a folder that is kept")
    args = p.parse_args()
    shut_in()
    sys.stdout.reconfigure(line_buffering=True)
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(2))  # the servers are stopped on the way out
    work = Path(args.work or tempfile.mkdtemp(prefix="pair-")).resolve()
    work.mkdir(parents=True, exist_ok=True)
    music, here = both.music(work), work / "pair"
    shutil.rmtree(here, ignore_errors=True)
    servers, codes = [], []
    try:
        keys = make_data(args.one, here / "new", music)
        (here / "keys").write_text("".join(f"{name} {key}\n" for name, key in keys.items()))
        for name, command in (("one", args.one), ("two", args.two)):  # paths of the same length
            shutil.copytree(here / "new/data", here / name / "data", symlinks=True)
            servers.append(Running(name, command, here / name, music))
        for s in servers:
            s.until("its ports", s.is_open)
            s.until("the end of its scan", s.has_read)
            s.until("the end of its search for players", s.has_looked)
        if "server.py" not in args.two:  # Python against Python has nothing new
            codes.append(new_ones(*servers))
        mine, _, machines = os.environ.get("SHARE", "1/1").partition("/")
        for tool in ("raw.py", "paths.py", "kinds.py") if machines == "1" else ("raw.py", "kinds.py") if mine == "1" else ("paths.py",):
            codes.append(run(tool, servers, here / "keys"))
            for s in servers:
                if s.proc.poll() is not None:
                    die(f"{s.name} ended during {tool}:\n{s.log.read_text(errors='replace')[-2000:]}")
    finally:
        for s in servers:
            s.stop()
    code = max(codes)
    if not args.work and not code:
        shutil.rmtree(work)
    else:
        print(f"data and logs: {here}")
    print("something differs" if code else "nothing differs but what the lists name")
    return code


if __name__ == "__main__":
    sys.exit(main())
