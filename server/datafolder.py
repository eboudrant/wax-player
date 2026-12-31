"""Before the server starts: can it write in its data folder? A NAS often says no at first, and a traceback once a second helps nobody. So it
says in the log which folder, which user and what to press, once, and waits: when it may write there, it starts by itself.
It changes no permission itself, and is asked before server/config.py is read, which makes folders."""

from __future__ import annotations

import errno
import os
import sys
import time
from pathlib import Path

AGAIN = 30.0  # seconds between two looks
ROOM = 65_536  # bytes: the start itself writes about as much
FULL = (errno.ENOSPC, errno.EDQUOT)
DATABASES = ("library.db", "user.db")  # without these there is no start
FILES = tuple(name + end for name in DATABASES for end in ("", "-wal", "-shm"))
# without one of these it starts, and something of it does not work: tests/test_datafolder.py finds a name that is missing here
OTHERS = ("art", "backups", "calibration", "devicetest", "episode", "episode-meters", "meters", "queues", "smaller", "waveform")
OTHERS += ("settings.json", "admin.json", "discogs.json", "google-drive.json", "google-signin.json", "signed-in.json", "devices.json", "update-check.json")


def place() -> Path:
    return Path(os.environ["DATA_DIR"]) if "DATA_DIR" in os.environ else Path(__file__).parent.parent / "data"


def refused(folder: Path) -> OSError | None:
    """Why nothing can be written in the folder, tried with a small file that is taken away again. None: it can."""
    test = folder / f".write-test-{os.getpid()}"
    try:
        folder.mkdir(parents=True, exist_ok=True)
        try:
            with test.open("wb") as f:
                f.write(bytes(ROOM))
        finally:
            test.unlink(missing_ok=True)
    except OSError as e:
        return e
    return None


def _shut(folder: Path, names: tuple[str, ...]) -> list[str]:
    """Those that are there and may not be read and changed."""
    there = [n for n in names if (folder / n).exists()]
    return [n for n in there if not os.access(folder / n, os.R_OK | os.W_OK | (os.X_OK if (folder / n).is_dir() else 0))]


def _in_a_container() -> bool:
    return "WAX_LAUNCHER_FD" in os.environ or Path("/.dockerenv").exists()


def _user() -> str:
    return f"user {os.getuid()}, group {os.getgid()}" if hasattr(os, "getuid") else "the user that started it"


def _what_to_do(folder: Path) -> list[str]:
    if not _in_a_container():
        return [f"Give that user the right to read and write in {folder} and in all that is in it."]
    return [
        f'The folder on your NAS or computer is the one before ":{folder}" in the file of the project. On a Synology:',
        "1. Control Panel > Shared Folder: select the shared folder that it is in, often \"docker\". Edit > Permissions: tick Read/Write on your",
        "   own user's row, also when its group has it already. Save.",
        "2. If that is not enough, File Station: right-click the data folder, Properties > Permission. Your own user needs Read & Write there, with",
        '   "Apply to this folder, sub-folders and files" ticked.',
        "Elsewhere: give that user the right to read and write there. Do not delete the folder: your likes and history are in it.",
    ]  # fmt: skip


def look(folder: Path, full_will_do: bool = True) -> tuple[bool, list[str]]:
    """Whether to start, and what to say in the log. `full_will_do`: a full disk is no reason to wait when there is data already."""
    if no := refused(folder):
        if no.errno in FULL:
            start = full_will_do and all((folder / n).exists() for n in DATABASES)  # it may still play what there is, as it always did
            return start, [f"The disk with the data folder is full: {folder}", "Make some room there."]
        if no.errno in (errno.EACCES, errno.EPERM):
            return False, [f"Wax Player may not write in its data folder: {folder}", f"It runs as {_user()}.", *_what_to_do(folder)]
        return False, [f"Wax Player cannot write in its data folder: {folder}", f"The system says: {no.strerror or type(no).__name__}."]
    if shut := _shut(folder, FILES):
        return False, [f"Wax Player may not change {', '.join(shut)} in its data folder: {folder}", f"It runs as {_user()}.", *_what_to_do(folder)]
    if shut := _shut(folder, OTHERS):
        return True, [f"Wax Player may not write in {', '.join(shut)}, in its data folder: {folder}", f"It runs as {_user()}.", *_what_to_do(folder)]
    return True, []


def _say(lines: list[str]) -> None:
    print("\n" + "\n".join(f"  {line}" for line in lines) + "\n", flush=True)


def wait_for_room() -> None:
    wait(full_will_do=False)


def wait(folder: Path | None = None, sleep=time.sleep, full_will_do: bool = True) -> None:
    """Comes back when the server can start. Each trouble is said once, not at each look."""
    folder = folder or place()
    said: list[str] = []
    while True:
        start, lines = look(folder, full_will_do)
        if lines and lines != said:
            _say([*lines, *([] if start else [f"Nothing was changed. Wax Player looks again every {AGAIN:.0f} seconds, and starts by itself then."])])
        if start:
            if said:
                print("  The data folder is all right now: Wax Player starts", flush=True)
            return
        said = lines
        try:
            sleep(AGAIN)
        except KeyboardInterrupt:
            print("\n  stopped", flush=True)
            sys.exit(1)
