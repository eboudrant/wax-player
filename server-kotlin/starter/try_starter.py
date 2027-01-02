"""The starter (server.py with the program packed beside it) on this Linux machine, without Docker and without root.

  try_starter.py PROGRAM PYTHON [--make make.py] [--notices FILE]     PYTHON: a checkout with Python's server and launcher/launcher.py, which is used as it is

The launcher of today starts Python's server, and then, as with the button in the web app:
  1. an update to the program   2. an update whose program has one byte changed: refused, the one before goes on   3. back to Python   4. forward again
  5. stopped and started        6. a backup is restored: the program starts again in the same process, by server.py, which looks at it again
Then server.py alone: without a memory file, without any way to start a program, and with another program, one without an end, one cut off, none, another machine,
an older C library.
Everything is in a folder that goes at the end, the key for the releases too. The releases come from a free port of 127.0.0.1; Wax Player
itself listens on every address, on a free port too, for that minute: empty, and without players.
Not shown here: the change of the user from root, Docker's own rules, Debian's C library, a NAS's kernel. Exit code 0: all as expected."""

import argparse
import contextlib
import functools
import hashlib
import http.server
import json
import lzma
import os
import platform
import re
import shutil
import signal
import socket
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve().parent
MACHINE = {"x86_64": "amd64", "aarch64": "arm64"}.get(platform.machine(), "")
RUN = """\
import json, sys
from pathlib import Path
sys.path.insert(0, sys.argv[1])
from launcher import launcher
d = json.loads(sys.argv[2])
sys.exit(launcher.Launcher(launcher.Settings(**{k: Path(v) if k in ("app", "code", "keys") else v for k, v in d.items()})).run())
"""
done: list[str] = []
bad: list[str] = []


def check(ok, what, more=""):
    print(f"  {'ok ' if ok else 'BAD'} {what}{'' if ok or not more else f': {more}'}", flush=True)
    done.append(what)
    if not ok:
        bad.append(what)
    return ok


def until(what, seconds=60):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        with contextlib.suppress(OSError, ValueError):
            if got := what():
                return got
        time.sleep(0.2)
    return None


def free_port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


class Quiet(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *a):
        pass


class Home:
    """The launcher with its folders, as in the image."""

    def __init__(self, work, python, releases, keys):
        self.work, self.python, self.port = work, python, free_port()
        self.data, self.code = work / "data", work / "code"
        for f in (self.data, self.code, work / "music"):
            f.mkdir()
        self.log = work / "log.txt"
        self.settings = {
            "uid": os.getuid(), "gid": os.getgid(), "image": "99.0.0", "app": str(work / "app"), "code": str(self.code), "keys": str(keys), "releases": releases,
            "answer_seconds": 60, "settle_seconds": 2,
        }  # fmt: skip
        self.env = {
            "PATH": os.environ["PATH"], "HOME": str(work), "LC_ALL": "C.UTF-8", "TMPDIR": tempfile.gettempdir(), "PYTHONUNBUFFERED": "1", "DATA_DIR": str(self.data),
            "MUSIC_DIR": str(work / "music"), "HTTP_PORT": str(self.port), "OUTSIDE": "0", "RENDERER_FILTER": "none", "BONJOUR": "0",
            "UPDATE_CHECK": "0", "METADATA_ONLINE": "1", "WAX_RELEASES_URL": releases,
        }  # fmt: skip
        self.process = None

    def start(self):
        with open(self.log, "ab") as log:
            self.process = subprocess.Popen(
                [sys.executable, "-c", RUN, str(self.python), json.dumps(self.settings)], cwd=self.work, env=self.env, stdin=subprocess.DEVNULL, stdout=log, stderr=log
            )

    def stop(self):
        if self.process and self.process.poll() is None:
            self.process.send_signal(signal.SIGTERM)
            try:
                self.process.wait(20)
            except subprocess.TimeoutExpired:
                self.process.kill()
                self.process.wait()

    def ask(self, path, body=None):
        req = urllib.request.Request(
            f"http://127.0.0.1:{self.port}{path}", data=None if body is None else json.dumps(body).encode(), headers={"Content-Type": "application/json"}
        )
        try:
            with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(req, timeout=10) as r:
                return json.load(r)
        except urllib.error.HTTPError as e:
            return {"refused": e.code, "said": e.read(500).decode(errors="replace")}

    def runs(self, version):
        t = time.monotonic()
        ok = until(lambda: self.ask("/api/status").get("version") == version)
        return check(ok, f"{version} answers, after {time.monotonic() - t:.1f} s", self.end())

    def state(self):
        return json.loads((self.code / "state.json").read_text())

    def outcome(self, word, to):
        ok = until(lambda: (r := self.state().get("result")) and r.get("outcome") == word and r.get("to") == to)
        return check(ok, f"the launcher says {word}, {to}", json.dumps(self.state()) + self.end())

    def settled(self):
        return check(until(lambda: self.state().get("trial", 1) is None), "no longer on trial")

    def end(self):
        return "\n" + "\n".join(self.log.read_text(errors="replace").splitlines()[-12:])

    def unpacked(self):
        return self.log.read_text(errors="replace").count("the program is unpacked ")

    def server(self):
        """(process id, its first word) of what the launcher started."""
        for p in Path("/proc").glob("[0-9]*"):
            with contextlib.suppress(OSError, IndexError, ValueError):
                if int((p / "stat").read_text().rsplit(")", 1)[1].split()[1]) == self.process.pid:
                    return int(p.name), (p / "cmdline").read_bytes().split(b"\0")[0].decode()
        return 0, ""

    def is_program(self, yes):
        pid, word = self.server()
        check((word == "wax-player") == yes, "it is the program" if yes else "it is Python's server", word)
        if pid:
            memory = re.search(r"VmRSS:\s+(\d+)", Path(f"/proc/{pid}/status").read_text())
            print(f"      {int(memory[1]) // 1024 if memory else '?'} MB, {len(os.listdir(f'/proc/{pid}/fd'))} open files")
        return pid

    def update(self, version, runtime):
        (self.data / "update-check.json").write_text(json.dumps({"latest": version, "about": {"runtime": runtime}, "checked": 1}))
        return self.ask("/api/update", {"version": version, "confirm": version})


def releases(python, app, out, key):
    """Three signed releases, made by the repository's own make_release.py: the program, one with a byte changed, and its Python has to be there for 99.0.0."""
    os.environ["DATA_DIR"] = str(out.parent / "tools-data")  # the server's config makes its folders as it is read
    sys.path.insert(0, str(python))
    from tools import make_release

    runtime = json.loads((python / "launcher/runtime.json").read_text())["runtime"]
    files = {f.relative_to(app).as_posix(): f.read_bytes() for f in app.rglob("*") if f.is_file()}
    spoiled = dict(files)
    for n in files:
        if n.startswith("server/program/"):
            b = bytearray(files[n])
            b[len(b) // 2] ^= 1
            spoiled[n] = bytes(b)
    for version, content in (("99.0.1", files), ("99.0.2", spoiled)):
        folder = out / f"v{version}"
        make_release.make(content, version, folder, runtime, manual_since="99.0.1")
        make_release.sign(folder, key)
    print(f"  the archive: {(out / 'v99.0.1/wax-player-99.0.1.zip').stat().st_size:,} bytes")
    return runtime


def whole_way(home, runtime):
    home.start()
    try:
        if not home.runs("99.0.0"):
            return
        home.is_program(False)
        print("1. an update to the program")
        home.update("99.0.1", runtime)
        home.runs("99.0.1")
        home.outcome("updated", "99.0.1")
        home.is_program(True)
        home.settled()
        print("2. an update whose program is damaged")
        home.update("99.0.2", runtime)
        home.outcome("failed", "99.0.2")
        check("its program is not the one of this version" in home.log.read_text(errors="replace"), "it was the starter that refused it", home.end())
        home.runs("99.0.1")
        print("3. back to Python")
        home.ask("/api/update/back", {"version": "99.0.0", "confirm": "99.0.0"})
        home.runs("99.0.0")
        home.outcome("went_back", "99.0.0")
        home.is_program(False)
        home.settled()
        print("4. forward again")
        home.ask("/api/update/back", {"version": "99.0.1", "confirm": "99.0.1"})
        home.runs("99.0.1")
        home.is_program(True)
        home.settled()
        print("5. stopped and started")
        home.stop()
        check(home.process.returncode == 0, "it ends with 0", home.process.returncode)
        home.start()
        home.runs("99.0.1")
        pid = home.is_program(True)
        print("6. a backup is restored")
        made = home.ask("/api/backup/now", {})
        listed = until(lambda: [b["name"] for b in home.ask("/api/backup").get("backups", [])], 20)
        if check(listed, "there is a backup", made):
            before, started = home.unpacked(), home.ask("/api/update").get("started")
            home.ask("/api/backup/restore", {"name": listed[0], "confirm": "RESTORE"})
            check(until(lambda: home.ask("/api/update").get("started", started) != started), "it started again", home.end())
            check(home.is_program(True) == pid, "in the same process")
            check(home.unpacked() == before + 1, "by server.py, which looked at the program again", home.end())
            home.runs("99.0.1")
    finally:
        home.stop()


def alone(app, work):
    """server.py --version, spoiled in one way each time."""
    packed = f"server/program/linux-{MACHINE}.xz"
    keep = (app / packed).read_bytes()
    text = (app / "server.py").read_text()
    there = Path(tempfile.gettempdir())
    left = {p.name for p in there.glob("wax-player-*")}

    def ends(what, code, words, text=text, program=keep):
        folder = work / "alone"
        shutil.copytree(app, folder)
        try:
            (folder / "server.py").write_text(text)
            (folder / packed).unlink() if program is None else (folder / packed).write_bytes(program)
            (folder / "data").mkdir()
            env = {"PATH": os.environ["PATH"], "HOME": str(folder), "DATA_DIR": str(folder / "data"), "WAX_VERSION": "99.0.1", "WAX_ROOT": "/etc", "LC_ALL": "C.UTF-8"}
            r = subprocess.run([sys.executable, "server.py", "--version"], cwd=folder, env=env, capture_output=True, text=True, timeout=60, check=False)
            check(r.returncode == code and words in r.stdout + r.stderr, what, f"{r.returncode} {r.stdout[-300:]} {r.stderr[-500:]}")
        finally:
            shutil.rmtree(folder)

    def packer(pieces):
        c = lzma.LZMACompressor()
        return b"".join([*(c.compress(p) for p in pieces), c.flush()])

    def changed(old, new):
        assert text.count(old) == 1, old
        return text.replace(old, new)

    def no_start(names):  # the system refuses it: a memory file, or to start any file
        return text.replace('if __name__ == "__main__":', "".join(f"def _no(*a, **k):\n    raise PermissionError(13, 'refused')\n\n\nos.{n} = _no\n" for n in names) + 'if __name__ == "__main__":')

    ends("as it is, with somebody else's WAX_ROOT", 0, "unpacked in memory")
    ends("no memory file is allowed: by a folder", 0, "unpacked in a folder of its own", no_start(["memfd_create"]))
    ends("nothing may be started", 1, "does not let it start its program", no_start(["execve"]))
    ends("another program in its place", 1, "is not the one of this version", program=packer([Path("/bin/true").read_bytes()]))
    ends("one that unpacks without an end", 1, "longer than it should be", program=packer([bytes(1 << 24)] * 20))
    ends("cut off", 1, "ends too early", program=keep[:1_000_000])
    ends("missing", 1, "a file of this version is missing", program=None)
    ends("another kind of computer", 1, "no program for this kind of computer", changed("machine = MACHINES.get(os.uname().machine.lower())", "machine = None"))
    ends("an older C library", 1, "needs a newer image", re.sub(r", \(2, \d+\)\),$", ", (99, 0)),", text, flags=re.M))
    check({p.name for p in there.glob("wax-player-*")} == left, "nothing is left in the folder for temporary files")


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("program", type=Path)
    p.add_argument("python", type=Path)
    p.add_argument("--make", type=Path, default=next(f for f in (HERE / "make.py", HERE.parent / "make.py") if f.is_file()))
    p.add_argument("--notices", type=Path, help="THIRD-PARTY.txt; without it a text of that size takes its place")
    a = p.parse_args()
    if sys.platform != "linux" or not MACHINE:
        p.error("a Linux machine with x86_64 or aarch64")
    with tempfile.TemporaryDirectory(prefix="starter-") as t:
        work = Path(t)
        print(f"{MACHINE}, {platform.release()}, {platform.libc_ver()[1]}, Python {platform.python_version()}, user {os.getuid()}")
        (work / "app").mkdir()
        for n in ("server", "static"):
            shutil.copytree(a.python / n, work / "app" / n, ignore=shutil.ignore_patterns("__pycache__"))
        shutil.copyfile(a.python / "server.py", work / "app/server.py")
        sums = work / "sums"
        sums.write_text(f"{hashlib.sha256(a.program.read_bytes()).hexdigest()}  {MACHINE}/server\n")
        notices = a.notices or work / "notices.txt"
        if not a.notices:
            notices.write_text("In place of the texts of what is inside the program.\n" * 2000)
        app = work / "new"
        made = [sys.executable, str(a.make), str(work / "app"), str(app), "--notices", str(notices), "--credits", str(a.python / "docs/credits.md")]
        subprocess.run([*made, "--sums", str(sums), "--one-machine", f"{MACHINE}={a.program.resolve()}"], check=True)
        keys, out = work / "keys", work / "releases"
        keys.mkdir()
        key = work / "key.pem"
        subprocess.run(["openssl", "genrsa", "-out", str(key), "3072"], check=True, capture_output=True)
        subprocess.run(["openssl", "rsa", "-in", str(key), "-pubout", "-out", str(keys / "release-key.pub")], check=True, capture_output=True)
        runtime = releases(a.python, app, out, key)
        web = http.server.ThreadingHTTPServer(("127.0.0.1", 0), functools.partial(Quiet, directory=str(out)))
        threading.Thread(target=web.serve_forever, daemon=True).start()
        try:
            whole_way(Home(work, a.python, f"http://127.0.0.1:{web.server_port}", keys), runtime)
        finally:
            web.shutdown()
        print("server.py alone")
        alone(app, work)
    print("".join(f"  BAD {b}\n" for b in bad) + f"{len(done)} counted, {len(bad)} differ")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
