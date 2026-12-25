"""Ports for the servers a test starts in a process of its own. The test finds them, and the server takes them a moment later: in between, another
test running at the same time (tools/run_tests.py, or a second run on this computer) must not get them.

So they come from below the ones a system gives by itself (from 32768 on Linux, 49152 on macOS) to every outgoing connection and every test
server on port 0, and each is this process's until it ends: a lock on a file, which the system lets go of whatever happens."""

import fcntl
import random
import socket
import tempfile
from pathlib import Path

FIRST, LAST = 20000, 32000
_held = []  # the locks, for as long as this process lives


def _mine(port: int) -> bool:
    folder = Path(tempfile.gettempdir()) / "wax-test-ports"
    folder.mkdir(exist_ok=True)
    f = open(folder / str(port), "w")  # noqa: SIM115 - held until the process ends
    try:
        fcntl.flock(f, fcntl.LOCK_EX | fcntl.LOCK_NB)
        with socket.socket() as s:
            s.bind(("127.0.0.1", port))
    except OSError:  # another test's, or some other program's
        f.close()
        return False
    _held.append(f)
    return True


def free_ports(n: int) -> list[int]:
    found = []
    for port in random.sample(range(FIRST, LAST), LAST - FIRST):
        if len(found) == n:
            break
        if _mine(port):
            found.append(port)
    return found


def free_port() -> int:
    return free_ports(1)[0]
