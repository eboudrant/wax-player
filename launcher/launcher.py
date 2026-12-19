#!/usr/bin/env python3
"""wax-player's launcher: the container's first process (docs/self-update.md).

It starts the server as the NAS's user, passes Docker's stop on to it, and, when the server's page asks, brings a newer release:
fetch from the project's GitHub releases, check its signature, rehearse it, switch, and go back if it does not start.

Standard library only, plus the image's `openssl`. It stays root, so that the app cannot write the code it runs:
  /app      the code the image was built with (root's)
  /code     downloaded versions and state.json (root's; the app reads them)
  /data     the app's. Never read here: the server asks through a pipe this process opened, and this process answers in state.json.
The only network access is fetch(), in a process of its own without rights, and only once an update was asked for.

  launcher.py <uid> <gid> [server options]      run by docker-entrypoint.sh
  launcher.py --fetch <url> <limit>             the helper: that address on stdout, at most <limit> bytes
"""

from __future__ import annotations

import errno
import hashlib
import json
import os
import queue
import re
import shutil
import signal
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import zipfile
from collections import deque
from dataclasses import dataclass, field
from pathlib import Path

HERE = Path(__file__).resolve().parent
RELEASES = "https://github.com/eboudrant/wax-player/releases/download"
VERSION_RE = re.compile(r"(\d{1,3})\.(\d{1,3})\.(\d{1,3})")
REQUEST_RE = re.compile(rb"(update|back) (\d{1,3}\.\d{1,3}\.\d{1,3})|(ready) (\d{1,5})")
NAME_RE = re.compile(r"server\.py|(?:server|static)(?:/[A-Za-z0-9_@+-][A-Za-z0-9_.@+-]*)+")
SHA_RE = re.compile(r"[0-9a-f]{64}")
MAX_LIST = 256 * 1024  # release.json
MAX_SIGNATURE = 4096
MAX_ZIP = 20 * 1024 * 1024
MAX_UNPACKED = 80 * 1024 * 1024
MAX_FILES = 3000
MAX_LINE = 64  # a request
NOBODY = 65534


class UpdateError(Exception):
    """Told to the owner as it is. `outcome` is what the page goes by."""

    def __init__(self, message: str, outcome: str = "failed"):
        super().__init__(message)
        self.outcome = outcome


@dataclass
class Settings:
    uid: int
    gid: int
    args: list[str] = field(default_factory=list)
    image: str = "dev"  # the version of the code in the image
    app: Path = Path("/app")
    code: Path = Path("/code")
    keys: Path = HERE
    releases: str = RELEASES
    runtime: int = 1
    answer_seconds: float = 600  # for a new version to answer: it backs the data up first
    settle_seconds: float = 120  # on trial for that long after its first answer
    stop_seconds: float = 8  # Docker waits 10
    fetch_seconds: float = 900


def parse(version) -> tuple[int, ...] | None:
    m = VERSION_RE.fullmatch(version) if isinstance(version, str) else None
    return tuple(int(x) for x in m.groups()) if m else None


def newer(a: str, b: str) -> bool:
    pa, pb = parse(a), parse(b)
    return bool(pa and pb and pa > pb)


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def say(text: str) -> None:
    print(f"wax-player launcher: {text}", flush=True)


# ── the helper: the network, without rights ───────────────


class _SameScheme(urllib.request.HTTPRedirectHandler):
    """https stays https, also where GitHub sends the download."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        if urllib.parse.urlsplit(newurl).scheme != urllib.parse.urlsplit(req.full_url).scheme:
            raise urllib.error.URLError("redirected to another kind of address")
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def fetch_main(url: str, limit: int) -> int:
    """Exit codes: 0 done, 3 cut short, 4 too big, 5 not there (404), 6 no answer."""
    if urllib.parse.urlsplit(url).scheme not in ("https", "http"):
        return 6
    opener = urllib.request.build_opener(_SameScheme)
    req = urllib.request.Request(url, headers={"User-Agent": "wax-player"})
    try:
        with opener.open(req, timeout=30) as r:
            expected = r.headers.get("Content-Length")
            size = 0
            while chunk := r.read(64 * 1024):
                size += len(chunk)
                if size > limit:
                    return 4
                sys.stdout.buffer.write(chunk)
            sys.stdout.buffer.flush()
            return 3 if expected is not None and expected.isdigit() and int(expected) != size else 0
    except urllib.error.HTTPError as e:
        return 5 if e.code == 404 else 6
    except OSError as e:
        print(e, file=sys.stderr)
        return 6
    except Exception as e:  # noqa: BLE001 - http.client's own errors: an answer that is not one
        print(e, file=sys.stderr)
        return 3


# ── the signed list ───────────────────────────────────────


def signed(keys: Path, folder: Path) -> bool:
    """folder/release.json is signed by one of the image's keys (one, or two while a key is being replaced)."""
    for key in sorted(keys.glob("release-key*.pub")):
        r = subprocess.run(
            ["openssl", "dgst", "-sha256", "-verify", str(key), "-signature", str(folder / "release.json.sig"), str(folder / "release.json")],
            stdin=subprocess.DEVNULL, capture_output=True, timeout=30, check=False,
        )  # fmt: skip
        if r.returncode == 0:
            return True
    return False


def read_list(raw: bytes) -> dict:
    """release.json, once its signature is good: every field that is used, of the right kind."""
    try:
        d = json.loads(raw)
        files, archive = d["files"], d["zip"]
        good = (
            d["app"] == "wax-player"
            and parse(d["version"]) is not None
            and type(d["runtime"]) is int
            and d["runtime"] >= 1
            and type(archive["size"]) is int
            and 0 < archive["size"] <= MAX_ZIP
            and SHA_RE.fullmatch(archive["sha256"])
            and "server.py" in files
            and len(files) <= MAX_FILES
            and all(NAME_RE.fullmatch(n) and ".." not in n and SHA_RE.fullmatch(h) for n, h in files.items())
        )
    except (ValueError, KeyError, TypeError, AttributeError):
        good = False
    if not good:
        raise UpdateError("The release's list of files is not one this version understands. Nothing was changed.")
    return d


def whole(keys: Path, folder: Path, version: str, runtime: int) -> bool:
    """A version's folder is what was signed: this version, these files, each as it was, and no other."""
    try:
        if folder.is_symlink() or not signed(keys, folder):
            return False
        d = read_list((folder / "release.json").read_bytes())
        if d["version"] != version or d["runtime"] > runtime:
            return False
        there = {p.relative_to(folder).as_posix() for p in folder.rglob("*") if p.is_symlink() or not p.is_dir()}
        if there != {*d["files"], "release.json", "release.json.sig"}:
            return False
        return all(not (folder / n).is_symlink() and sha256((folder / n).read_bytes()) == h for n, h in d["files"].items())
    except (OSError, UpdateError, subprocess.SubprocessError):
        return False


def _sync(path: Path) -> None:
    fd = os.open(path, os.O_RDONLY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


def unpack(archive: Path, files: dict[str, str], into: Path) -> None:
    """The zip's files, which must be exactly the list's, each with its SHA-256."""
    bad = UpdateError("The download is not what the release lists. Nothing was changed.")
    try:
        with zipfile.ZipFile(archive) as z:
            infos = z.infolist()
            if sorted(i.filename for i in infos) != sorted(files) or sum(i.file_size for i in infos) > MAX_UNPACKED:
                raise bad
            for i in infos:
                data = z.read(i)
                if sha256(data) != files[i.filename]:
                    raise bad
                f = into / i.filename
                f.parent.mkdir(parents=True, exist_ok=True)
                with open(f, "xb") as out:
                    out.write(data)
                    out.flush()
                    os.fsync(out.fileno())
    except (zipfile.BadZipFile, EOFError, ValueError, RuntimeError, NotImplementedError) as e:
        raise bad from e


# ── the server ────────────────────────────────────────────


class Server:
    """One running version: its process, its pipe to us, its last lines."""

    def __init__(self, s: Settings, version: str, folder: Path, env: dict, events: queue.SimpleQueue):
        self.version = version
        self.tail: deque[str] = deque(maxlen=12)
        self._events = events
        self._stop_seconds = s.stop_seconds
        r, w = os.pipe()
        try:
            self.process = subprocess.Popen(
                [sys.executable, str(folder / "server.py"), *s.args], cwd=folder, env={**env, "WAX_LAUNCHER_FD": str(w)}, pass_fds=(w,),
                stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, start_new_session=True, **as_user(s.uid, s.gid),
            )  # fmt: skip
        except BaseException:
            os.close(r)
            raise
        finally:
            os.close(w)
        self._log = threading.Thread(target=self._copy_log, daemon=True)
        self._log.start()
        threading.Thread(target=self._requests, args=(r,), daemon=True).start()
        threading.Thread(target=self._wait, daemon=True).start()

    def _copy_log(self) -> None:
        for line in self.process.stdout:
            sys.stdout.buffer.write(line)
            sys.stdout.buffer.flush()
            text = line.decode("utf-8", "replace").strip()
            if text:
                self.tail.append(text[:200])

    def _requests(self, fd: int) -> None:
        """Lines of at most MAX_LINE bytes; what is longer is skipped to its end."""
        line, skipping = b"", False
        with os.fdopen(fd, "rb", buffering=0) as pipe:
            while chunk := pipe.read(4096):
                for part in chunk.splitlines(keepends=True):
                    line = b"" if skipping else line + part
                    if len(line) > MAX_LINE:
                        line, skipping = b"", True
                        self._events.put(("request", self, b""))
                    if part.endswith(b"\n"):
                        if not skipping:
                            self._events.put(("request", self, line.strip()))
                        line, skipping = b"", False

    def _wait(self) -> None:
        self.process.wait()
        self._log.join(timeout=2)  # its last words
        self._events.put(("ended", self, None))

    def stop(self) -> None:
        if self.process.poll() is None:
            self.process.terminate()
            try:
                self.process.wait(self._stop_seconds)
            except subprocess.TimeoutExpired:
                pass
        self.sweep()

    def sweep(self) -> None:
        """What is left of it: the ffmpegs it had started, whose parent we become (we are the container's first process)."""
        pid = self.process.pid
        try:
            os.killpg(pid, signal.SIGKILL)
        except (ProcessLookupError, PermissionError):
            pass
        self.process.wait()
        try:
            while os.waitpid(-pid, 0)[0]:
                pass
        except ChildProcessError:
            pass


def as_user(uid: int, gid: int) -> dict:
    """subprocess options to run as that user, when we may."""
    return {"user": uid, "group": gid, "extra_groups": []} if os.getuid() == 0 else {}


# ── the launcher ──────────────────────────────────────────


class Launcher:
    def __init__(self, s: Settings):
        self.s = s
        self.events: queue.SimpleQueue = queue.SimpleQueue()
        self.server: Server | None = None
        self.state: dict = {}
        self._lock = threading.Lock()  # the state: the preparing thread writes its steps
        self._preparing = False
        self._deadline = 0.0
        self._answered = False
        self._stopping = False
        self.off = self._why_off()

    # the folders

    def _why_off(self) -> str:
        """'' when updates are possible, else why the image's own code runs, and only that."""
        if not parse(self.s.image):
            return "not_release"
        if self.s.uid == 0:
            return "root"  # nothing would separate the app from the code
        if not list(self.s.keys.glob("release-key*.pub")) or not shutil.which("openssl"):
            return "no_key"
        me = os.getuid()
        try:
            self.s.code.mkdir(exist_ok=True)
            os.chown(self.s.code, me, -1)
            self.s.code.chmod(0o755)
            st = self.s.code.stat()
            if st.st_uid != me or st.st_mode & 0o022:
                return "code_folder"
            self._versions.mkdir(exist_ok=True)
            self._empty_incoming()
        except OSError:
            return "code_folder"
        return ""

    @property
    def _versions(self) -> Path:
        return self.s.code / "versions"

    @property
    def _incoming(self) -> Path:
        return self.s.code / "incoming"

    def _empty_incoming(self) -> None:
        shutil.rmtree(self._incoming, ignore_errors=True)
        self._incoming.mkdir()

    def folder(self, version: str) -> Path:
        return self.s.app if version == self.s.image else self._versions / version

    def available(self, version: str) -> bool:
        if version == self.s.image:
            return True
        return bool(parse(version)) and whole(self.s.keys, self.folder(version), version, self.s.runtime)

    def _prune(self) -> None:
        """The current version and the one before stay."""
        for p in self._versions.iterdir():
            if p.name not in (self.state.get("current"), self.state.get("previous")):
                shutil.rmtree(p, ignore_errors=True)

    # the state: written by us alone, read by the app

    def _load(self) -> dict:
        try:
            d = json.loads((self.s.code / "state.json").read_text())
        except (OSError, ValueError):
            return {}
        return d if isinstance(d, dict) else {}

    def save(self, **changes) -> bool:
        """False when it could not be written (a full disk): what runs goes on running, and is what the next start finds."""
        with self._lock:
            self.state.update(changes)
            tmp = self.s.code / "state.tmp"
            try:
                with open(tmp, "w") as f:
                    json.dump(self.state, f, indent=2)
                    f.flush()
                    os.fsync(f.fileno())
                tmp.chmod(0o644)
                tmp.replace(self.s.code / "state.json")
                _sync(self.s.code)
            except OSError as e:
                say(f"state.json could not be written: {e}")
                return False
            return True

    def _result(self, outcome: str, old: str, new: str, message: str, log=()) -> dict:
        say(message)
        return {"outcome": outcome, "from": old, "to": new, "message": message, "at": time.time(), "log": list(log)}

    # what runs

    def choose(self) -> str:
        """The version to start, at the container's start."""
        image = self.s.image
        if self.off:
            return image
        self.state = self._load()
        current, previous = self.state.get("current") or "", self.state.get("previous") or ""
        if self.state.get("image") != image or not current:
            # the first start, or the owner changed the image's number: what they asked for last
            keep = current if current != image and self.available(current) else ""
            self.save(image=image, current=image, previous=keep, trial=None, step=None)
            return image
        trial = self.state.get("trial")
        self.save(step=None)
        if trial:
            if trial["tries"] >= 2:
                return self._give_up(trial, "it did not start twice")
            self.save(trial={**trial, "tries": trial["tries"] + 1})
        if self.available(current):
            return current
        back = previous if previous and previous != current and self.available(previous) else image
        self.save(
            current=back, previous="", trial=None,
            result=self._result("repaired", current, back, f"The files of {current} were damaged, so {back} runs. Your data was not touched."),
        )  # fmt: skip
        return back

    def _env(self, version: str) -> dict:
        ours = {"STATE": str(self.s.code / "state.json"), "OFF": self.off, "RUNTIME": str(self.s.runtime)}
        return {**os.environ, "WAX_VERSION": version, **{f"WAX_LAUNCHER_{k}": v for k, v in ours.items()}}

    def start(self, version: str) -> None:
        self._answered = False
        self._deadline = time.monotonic() + self.s.answer_seconds if self.state.get("trial") else 0
        self.server = Server(self.s, version, self.folder(version), self._env(version), self.events)

    # an update

    def _fetch(self, version: str, name: str, limit: int) -> bytes:
        url = f"{self.s.releases}/v{version}/{name}"
        keep = {k: v for k, v in os.environ.items() if k.lower() in ("path", "https_proxy", "http_proxy", "no_proxy", "ssl_cert_file", "ssl_cert_dir")}
        try:
            r = subprocess.run(
                [sys.executable, "-I", str(Path(__file__).resolve()), "--fetch", url, str(limit)], stdin=subprocess.DEVNULL, capture_output=True,
                timeout=self.s.fetch_seconds, cwd="/", env=keep, check=False, **as_user(NOBODY, NOBODY),
            )  # fmt: skip
        except subprocess.TimeoutExpired as e:
            raise UpdateError(f"{version} took too long to download. Nothing was changed.") from e
        if r.returncode == 0:
            return r.stdout
        why = {
            3: f"The download of {version} was cut short.",
            4: f"The download of {version} is bigger than it should be.",
            5: f"{version} has no download for wax-player to update itself.",
        }.get(r.returncode, f"{version} could not be downloaded: GitHub did not answer.")
        raise UpdateError(f"{why} Nothing was changed.")

    def _step(self, state: str, version: str) -> None:
        self.save(step={"state": state, "to": version, "at": time.time()})

    def prepare(self, version: str) -> None:
        """Bring a version into versions/, whole and checked, while the server goes on. Nothing there is started before this ends."""
        if self.available(version):  # still there: an update after going back
            return
        self._step("downloading", version)
        self._empty_incoming()
        new = self._incoming / "new"
        new.mkdir()
        (new / "release.json").write_bytes(self._fetch(version, "release.json", MAX_LIST))
        (new / "release.json.sig").write_bytes(self._fetch(version, "release.json.sig", MAX_SIGNATURE))
        if not signed(self.s.keys, new):
            raise UpdateError(f"{version} could not be checked: the signature is not wax-player's. Nothing was changed.")
        d = read_list((new / "release.json").read_bytes())
        if d["version"] != version:
            raise UpdateError(f"The release {version} holds another version. Nothing was changed.")
        if d["runtime"] > self.s.runtime:
            raise UpdateError(f"{version} needs a new image. Nothing was changed.", "needs_image")
        archive = self._incoming / "download.zip"
        data = self._fetch(version, f"wax-player-{version}.zip", d["zip"]["size"])
        if len(data) != d["zip"]["size"] or sha256(data) != d["zip"]["sha256"]:
            raise UpdateError("The download is not what the release lists. Nothing was changed.")
        archive.write_bytes(data)
        self._step("checking", version)
        unpack(archive, d["files"], new)
        self.rehearse(version, new)
        if not whole(self.s.keys, new, version, self.s.runtime):
            raise UpdateError(f"{version} could not be written. Nothing was changed.")
        for p in (new / "release.json", new / "release.json.sig", *(p for p in new.rglob("*") if p.is_dir()), new):
            _sync(p)
        target = self._versions / version
        shutil.rmtree(target, ignore_errors=True)
        new.rename(target)
        _sync(self._versions)
        self._empty_incoming()

    def rehearse(self, version: str, folder: Path) -> None:
        """`server.py --version` with an empty data folder, as the app's user: it loads every module."""
        with tempfile.TemporaryDirectory(prefix="wax-rehearsal-") as data:
            if os.getuid() == 0:
                os.chown(data, self.s.uid, self.s.gid)
            env = {**self._env(version), "DATA_DIR": data, "PYTHONDONTWRITEBYTECODE": "1"}
            env.pop("BACKUP_DIR", None)
            try:
                r = subprocess.run(
                    [sys.executable, str(folder / "server.py"), "--version"], cwd=folder, env=env, stdin=subprocess.DEVNULL,
                    stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=60, check=False, **as_user(self.s.uid, self.s.gid),
                )  # fmt: skip
                out = r.stdout.decode("utf-8", "replace").strip()
                if r.returncode == 0 and f"wax-player {version}" in out:
                    return
            except subprocess.TimeoutExpired:
                out = "no answer"
        say(f"the rehearsal of {version} said: {out[-600:]}")
        raise UpdateError(f"{version} does not work on this NAS: it did not pass its rehearsal. Nothing was changed.")

    def _prepare(self, version: str) -> None:
        try:
            self.prepare(version)
            self.events.put(("prepared", self.server, version))
        except UpdateError as e:
            self.events.put(("not_prepared", self.server, (version, str(e), e.outcome)))
        except Exception as e:  # noqa: BLE001 - whatever it was, the server goes on
            full = isinstance(e, OSError) and e.errno in (errno.ENOSPC, errno.EDQUOT)
            say(f"{type(e).__name__}: {e}")
            self.events.put(
                (
                    "not_prepared",
                    self.server,
                    (version, f"{'No space is left' if full else 'An error'}: {version} was not installed. Nothing was changed.", "failed"),
                )
            )

    def switch(self, version: str, kind: str) -> None:
        """Stop this version, start that one on trial."""
        old, before = self.state["current"], dict(self.state)
        say(f"{old} -> {version}")
        written = self.save(
            current=version, previous=old, skipped={k: v for k, v in (self.state.get("skipped") or {}).items() if k != version},
            trial={"version": version, "from": old, "before": self.state.get("previous") or "", "tries": 1, "kind": kind},
            step={"state": "starting", "to": version, "at": time.time()},
        )  # fmt: skip
        if not written:  # the next start would not know of it: not now
            self.state = before
            self.save(step=None, result=self._result("failed", old, version, f"No space is left to note the change: {old} stays."))
            return
        self.server.stop()
        self.start(version)

    def _give_up(self, trial: dict, why: str, log=()) -> str:
        """The version on trial failed: the one before is the current one again. Returns it."""
        new, old = trial["version"], trial["from"]
        back = old if self.available(old) else self.s.image
        message = f"{new} did not start: {why}. Back on {back}, nothing was lost."
        before = trial.get("before") or ""
        self.save(
            current=back, previous=before if before not in (back, new) and self.available(before) else "", trial=None, step=None,
            skipped={**(self.state.get("skipped") or {}), new: "failed"}, result=self._result("rolled_back", old, new, message, log),
        )  # fmt: skip
        return back

    def _probe(self, server: Server, port: int) -> None:
        """The version on trial said it listens: does it answer, with its own number?"""
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        while self.server is server and server.process.poll() is None:
            try:
                with opener.open(f"http://127.0.0.1:{port}/api/status", timeout=10) as r:
                    if json.loads(r.read(1024 * 1024)).get("version") == server.version:
                        self.events.put(("answered", server, None))
                        return
            except (OSError, ValueError, AttributeError):
                pass
            time.sleep(1)

    # what happens

    def request(self, server: Server, line: bytes) -> None:
        m = REQUEST_RE.fullmatch(line)
        if not m:
            say("a request was not understood, and refused")
            return
        if m[3]:
            port = int(m[4])
            if self.state.get("trial") and not self._answered and 0 < port < 65536:
                threading.Thread(target=self._probe, args=(server, port), daemon=True).start()
            return
        kind, version = m[1].decode(), m[2].decode()
        current = self.state.get("current", "")
        if self.off or self._preparing or self.state.get("trial"):
            say(f"{kind} refused: {'updates are off' if self.off else 'another one is under way'}")
        elif kind == "back" and version == self.state.get("previous") and version != current:
            if self.available(version):
                self.switch(version, "back")
            else:
                self.save(previous="", result=self._result("failed", current, version, f"The files of {version} are damaged: {current} stays."))
        elif kind == "update" and newer(version, current):
            self._preparing = True
            self.save(result=None)  # the last update's: this one gets its own
            self._step("downloading", version)
            threading.Thread(target=self._prepare, args=(version,), daemon=True).start()
        else:
            say(f"{kind} refused: not a newer version, nor the one before")

    def handle(self, what: str, server: Server | None, value) -> int | None:
        """One event. Returns the exit code when the container is to end."""
        if what == "stop":
            self._stopping = True
            self.server.stop()
            return 0
        if what in ("prepared", "not_prepared"):
            self._preparing = False
            if what == "prepared":
                self.switch(value, "update")
            else:
                version, message, outcome = value
                self.save(step=None, result=self._result(outcome, self.state["current"], version, message))
            return None
        if server is not self.server:
            return None  # the last words of a version that was stopped
        trial = self.state.get("trial")
        if what == "request":
            self.request(server, value)
        elif what == "answered" and trial:
            self._answered = True
            self._deadline = time.monotonic() + self.s.settle_seconds
            old, new, back = trial["from"], trial["version"], trial["kind"] == "back"
            message = f"Went back from {old} to {new}." if back else f"Updated from {old} to {new}."
            skipped = {**(self.state.get("skipped") or {}), **({old: "left"} if back else {})}
            self.save(step=None, skipped=skipped, result=self._result("went_back" if back else "updated", old, new, message))
        elif what == "ended":
            server.sweep()
            if trial:
                self._back(trial, "it ended by itself")
            else:
                code = server.process.returncode
                return code if code >= 0 else 128 - code
        elif what == "late":
            if trial and self._answered:
                self.save(trial=None)
                self._prune()
                self._deadline = 0
            elif trial:
                self._back(trial, f"it did not answer within {round(self.s.answer_seconds / 60)} minutes")
        return None

    def _back(self, trial: dict, why: str) -> None:
        self.server.stop()
        back = self._give_up(trial, why, self.server.tail)
        self.start(back)

    def run(self) -> int:
        for sig in (signal.SIGTERM, signal.SIGINT):
            signal.signal(sig, lambda *_: self.events.put(("stop", None, None)))
        version = self.choose()
        if self.off:
            say(f"the image's code runs, {version}; updates from the page are off ({self.off})")
        else:
            say(f"starting {version}" + ("" if version == self.s.image else f" (image {self.s.image})"))
        self.start(version)
        while True:
            try:
                event = self.events.get(timeout=max(0.0, self._deadline - time.monotonic()) if self._deadline else None)
            except queue.Empty:
                event = ("late", self.server, None)
            code = self.handle(*event)
            if code is not None:
                return code


def main(argv: list[str]) -> int:
    if argv[:1] == ["--fetch"]:
        return fetch_main(argv[1], int(argv[2]))
    os.umask(0o022)  # the app reads what is written here
    runtime = json.loads((HERE / "runtime.json").read_text())["runtime"]
    return Launcher(Settings(
        uid=int(argv[0]), gid=int(argv[1]), args=argv[2:], image=os.environ.get("WAX_VERSION") or "dev", runtime=runtime,
        releases=os.environ.get("WAX_RELEASES_URL", RELEASES).rstrip("/"),  # for the tests: what comes from there must be signed all the same
        settle_seconds=float(os.environ.get("WAX_TRIAL_SECONDS") or Settings.settle_seconds),
    )).run()  # fmt: skip


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
