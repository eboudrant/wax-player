"""The launcher, seen from the server (launcher/launcher.py, docs/self-update.md).

In the Docker image the server is started by a launcher that stays root. It gives the server one end of a pipe (its number in
WAX_LAUNCHER_FD) for short lines, and answers in a file only it can write (WAX_LAUNCHER_STATE). From a checkout there is neither, and
nothing here does anything. The pipe survives the restart of a restore (os.execv), and is not passed on to ffmpeg."""

from __future__ import annotations

import json
import os
import subprocess
import tempfile
from pathlib import Path

from server import config

KEYS = Path("/opt/wax-launcher")  # in the image, root's: the keys releases are signed with, and runtime.json


def _fd() -> int:
    n = os.environ.get("WAX_LAUNCHER_FD", "")
    return int(n) if n.isdigit() else -1


def tell(line: str) -> bool:
    """One line to the launcher. False when there is none."""
    fd = _fd()
    if fd < 0:
        return False
    try:
        os.write(fd, line.encode("ascii") + b"\n")  # short: written whole
    except OSError:
        return False
    return True


def ready() -> bool:
    """The server listens. The launcher asks /api/status on that port when this version is on trial."""
    return tell(f"ready {config.HTTP_PORT}")


def present() -> bool:
    """This server was started by the launcher: the Docker image, run as the guide says."""
    return _fd() >= 0


def off() -> str:
    """Why the launcher cannot update ('' when it can): not_release, root (PUID=0), no_key, code_folder."""
    return os.environ.get("WAX_LAUNCHER_OFF", "")


def runtime() -> int:
    """What the image offers the app's code (launcher/runtime.json): the page gives it a name, versions.base()."""
    n = os.environ.get("WAX_LAUNCHER_RUNTIME", "")
    return int(n) if n.isdigit() else 0


def fix() -> int:
    """Which fix of that image this one has (launcher/runtime.json, docs/version-names.md): 0 before there were any."""
    try:
        n = json.loads((KEYS / "runtime.json").read_text())["fix"]
    except (OSError, ValueError, KeyError, TypeError):
        return 0
    return n if type(n) is int and n > 0 else 0


def signed(raw: bytes, signature: bytes) -> bool:
    """`raw` (a release.json) is signed by one of the image's keys, as the launcher checks it."""
    keys = sorted(KEYS.glob("release-key*.pub"))
    if not keys or not signature:
        return False
    with tempfile.TemporaryDirectory(prefix="wax-signature-") as t:
        sig, data = Path(t) / "sig", Path(t) / "data"
        sig.write_bytes(signature)
        data.write_bytes(raw)
        for key in keys:
            try:
                r = subprocess.run(  # nosec B603 B607 - fixed arguments, the image's openssl
                    ["openssl", "dgst", "-sha256", "-verify", str(key), "-signature", str(sig), str(data)],
                    stdin=subprocess.DEVNULL, capture_output=True, timeout=30, check=False,
                )  # fmt: skip
            except (OSError, subprocess.SubprocessError):
                return False
            if r.returncode == 0:
                return True
    return False


def state() -> dict:
    """The launcher's answers: image, current, previous, trial, step, skipped, result. {} without one."""
    path = os.environ.get("WAX_LAUNCHER_STATE", "")
    if not path or not present():
        return {}
    try:
        d = json.loads(Path(path).read_text())
    except (OSError, ValueError):
        return {}
    return d if isinstance(d, dict) else {}
