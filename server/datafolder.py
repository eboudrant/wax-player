"""Before the server starts: can it write in its data folder? A NAS often says no at first, and a traceback once a second helps nobody. So it
says in the log which folder, which user and what to press, once, and waits: when it may write there, it starts by itself.
It changes no permission itself, and is asked before server/config.py is read, which makes folders."""

from __future__ import annotations

import contextlib
import errno
import os
import sys
import time
from pathlib import Path

IMAGE_USER = 999  # docker-entrypoint.sh: when root owns the folder and nobody is named
AGAIN = 30.0  # seconds between two looks
ROOM = 65_536  # bytes: the start itself writes about as much
ROOM_ANEW = 4_000_000  # when the databases are made, or did not open
TEST = ".write-test"
FULL = (errno.ENOSPC, errno.EDQUOT)
SETTINGS = ".env"  # to be read, never written
DATABASES = ("library.db", "user.db")  # without these there is no start
LIBRARY, OWNERS = (tuple(name + end for end in ("", "-wal", "-shm")) for name in DATABASES)
# without one of these it starts, and something of it does not work: tests/test_datafolder.py finds a name that is missing here
OTHERS = ("art", "backups", "calibration", "devicetest", "episode", "episode-meters", "log", "meters", "queues", "smaller", "waveform")
OTHERS += (
    *LIBRARY,
    "settings.json",
    "admin.json",
    "debug-mcp.key",
    "debug-mcp-update.key",
    "discogs.json",
    "google-drive.json",
    "google-signin.json",
    "signed-in.json",
    "devices.json",
    "update-check.json",
)


def place() -> Path:
    return Path(os.environ["DATA_DIR"]) if "DATA_DIR" in os.environ else Path(__file__).parent.parent / "data"


def refused(folder: Path, room: int = ROOM) -> OSError | None:
    """Why nothing can be written in the folder, tried with a small file that is taken away again. None: it can."""
    test = folder / TEST
    try:
        folder.mkdir(parents=True, exist_ok=True)
        try:
            with test.open("wb") as f:
                f.write(bytes(room))
        finally:
            with contextlib.suppress(OSError):  # it may write there and take nothing away: that will do
                test.unlink(missing_ok=True)
    except OSError as e:
        return e
    return None


def _is(ask) -> bool:
    try:
        return ask()
    except OSError:  # it may not even look: Python 3.12 and 3.13 say so
        return True


def _shut(folder: Path, names: tuple[str, ...], write: bool = True) -> list[str]:
    """Those that are there and may not be read, or changed."""
    there = [folder / n for n in names if _is((folder / n).exists)]
    return [f.name for f in there if not os.access(f, os.R_OK | (os.W_OK if write else 0) | (os.X_OK if _is(f.is_dir) else 0))]


def _in_a_container() -> bool:
    return "WAX_LAUNCHER_FD" in os.environ or Path("/.dockerenv").exists()


def _user() -> str:
    return f"user {os.getuid()}, group {os.getgid()}" if hasattr(os, "getuid") else "the user that started it"


def _what_to_do(folder: Path) -> list[str]:
    if not _in_a_container():
        return [f"Give that user the right to read and write in {folder} and in all that is in it."]
    if hasattr(os, "getuid") and os.getuid() == IMAGE_USER:
        return [
            f"{IMAGE_USER} is none of your users. Find the numbers of your own user: `id <name>` over SSH says them (uid and gid).",
            "Then write them in the environment list of the project's file, and build and start the project again:",
            "  - PUID=<uid>",
            "  - PGID=<gid>",
            "On a Synology they are often 1026 and 100, but another person's NAS user can have them: the data folder is given to that user.",
        ]
    return [
        f'The folder on your NAS or computer is the one before ":{folder}" in the file of the project. On a Synology:',
        "1. Control Panel > Shared Folder: select the shared folder that it is in, often \"docker\". Edit > Permissions: tick Read/Write on your",
        "   own user's row, also when its group has it already. Save.",
        "2. If that is not enough, File Station: right-click the data folder, Properties > Permission. Your own user needs Read & Write there, with",
        '   "Apply to this folder, sub-folders and files" ticked.',
        "Elsewhere: give that user the right to read and write there. Do not delete the folder: your likes and history are in it.",
    ]  # fmt: skip


def look(folder: Path, opened: bool = True) -> tuple[bool, list[str]]:
    """Whether to start, and what to say in the log. `opened`: False when the databases did not open for want of room."""
    there = all(_is((folder / n).exists) for n in DATABASES)
    if no := refused(folder, ROOM if there and opened else ROOM_ANEW):
        if no.errno in FULL:  # with data it may still play what there is, as it always did
            return there and opened, [f"The disk with the data folder is full: {folder}", "Make some room there."]
        if no.errno in (errno.EACCES, errno.EPERM):
            return False, _told("write in its data folder", folder)
        return False, [f"Wax Player cannot write in its data folder: {folder}", f"The system says: {no.strerror or type(no).__name__}."]
    if shut := _shut(folder, (SETTINGS, *LIBRARY), write=False):
        return False, _told(f"read {', '.join(shut)} in its data folder", folder)
    if shut := _shut(folder, OWNERS):
        return False, _told(f"change {', '.join(shut)} in its data folder", folder)
    if shut := _shut(folder, OTHERS):
        return True, _told(f"write in {', '.join(shut)}, in its data folder", folder)
    return True, []


def _told(what: str, folder: Path) -> list[str]:
    return [f"Wax Player may not {what}: {folder}", f"It runs as {_user()}.", *_what_to_do(folder)]


def _say(lines: list[str]) -> None:
    print("\n" + "\n".join(f"  {line}" for line in lines) + "\n", flush=True)


def wait(folder: Path | None = None, opened: bool = True, sleep=time.sleep) -> None:
    """Comes back when the server can start. Each trouble is said once, not at each look."""
    folder = folder or place()
    said: list[str] = []
    try:
        while True:
            start, lines = look(folder, opened)
            if lines and lines != said:
                more = [] if start else [f"Nothing was changed. Wax Player looks again every {AGAIN:.0f} seconds, and starts by itself then."]
                _say([*lines, *more])
            if start:
                if said:
                    print("  The data folder is all right now: Wax Player starts", flush=True)
                return
            said = lines
            sleep(AGAIN)
    except KeyboardInterrupt:
        print("\n  stopped", flush=True)
        sys.exit(1)
