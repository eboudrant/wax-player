"""The launcher, seen from the server (launcher/launcher.py, docs/self-update.md).

In the Docker image the server is started by a launcher that stays root. It gives the server one end of a pipe (its number in
WAX_LAUNCHER_FD) for short lines, and answers in a file only it can write (WAX_LAUNCHER_STATE). From a checkout there is neither, and
nothing here does anything. The pipe survives the restart of a restore (os.execv), and is not passed on to ffmpeg."""

from __future__ import annotations

import json
import os
from pathlib import Path

from server import config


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
    """What the image offers the app's code (launcher/runtime.json)."""
    n = os.environ.get("WAX_LAUNCHER_RUNTIME", "")
    return int(n) if n.isdigit() else 0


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
