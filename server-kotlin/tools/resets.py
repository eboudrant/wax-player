"""Connections that are gone before they are looked at: does the server close them? On Linux, where the system shows a program's open files.

resets.py [--count 500] [--work DIR] [--python COMMAND] COMMAND

Starts COMMAND on the invented data of pair.py, with the port for outside on. To each of its two ports COUNT connections, each reset at once (SO_LINGER 0), in rows so quick that some are gone before the server takes them. Then the files that the program
has open are counted: as many as before, give or take a few. And each port still answers an ordinary request. Last line: N counted, M differ."""

import argparse
import http.client
import os
import shlex
import shutil
import socket
import struct
import sys
import tempfile
import time
from pathlib import Path

import pair


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--count", type=int, default=500)
    p.add_argument("--work", help="a folder that is kept, for the invented music")
    p.add_argument("--python", default=f"{shlex.quote(sys.executable)} server.py", help="what makes the data")
    p.add_argument("command")
    a = p.parse_args()
    pair.shut_in()
    work = Path(a.work or tempfile.mkdtemp(prefix="resets-")).resolve()
    here = work / "resets"
    shutil.rmtree(here, ignore_errors=True)
    music = pair.both.music(work)
    pair.make_data(a.python, here / "new", music)
    server = pair.Running("the server", a.command, here / "new", music)
    try:
        server.until("its ports", server.is_open)
        server.until("the end of its scan", server.has_read)
        return look(server.proc.pid, (server.home, server.door), a.count)
    finally:
        server.stop()
        shutil.rmtree(here if a.work else work, ignore_errors=True)


def look(pid: int, ports: tuple[int, ...], count: int) -> int:
    counted = wrong = 0

    def files() -> dict[str, str]:
        out = {}
        for n in os.listdir(f"/proc/{pid}/fd"):
            try:
                out[n] = os.readlink(f"/proc/{pid}/fd/{n}")
            except OSError:
                pass  # closed meanwhile
        return out

    def check(what: str, good: bool, more: str) -> None:
        nonlocal counted, wrong
        counted, wrong = counted + 1, wrong + (not good)
        print(f"{'ok  ' if good else 'FAIL'} {what}: {more}", flush=True)

    def answers(port: int) -> str:
        c = http.client.HTTPConnection("127.0.0.1", port, timeout=20)
        try:
            c.request("GET", "/api/hello")
            r = c.getresponse()
            r.read()
            return str(r.status)
        except (OSError, http.client.HTTPException) as e:
            return repr(e)
        finally:
            c.close()

    for port in ports:
        first = answers(port)
        time.sleep(1)
        before = files()
        refused = 0
        for _ in range(count):
            s = socket.socket()
            s.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER, struct.pack("ii", 1, 0))
            s.settimeout(10)
            try:
                s.connect(("127.0.0.1", port))
            except OSError:
                refused += 1
            s.close()
        until = time.monotonic() + 15
        while len(after := files()) > len(before) + 3 and time.monotonic() < until:
            time.sleep(0.25)
        more = [x for n, x in after.items() if n not in before]
        check(f"port {port}, {count} resets", len(after) <= len(before) + 3, f"{len(before)} files open before, {len(after)} after ({sum(x.startswith('socket') for x in more)} new sockets), {refused} not taken")
        then = answers(port)
        check(f"port {port}, an ordinary request", then == first and then.isdigit(), f"{first}, and then {then}")
    print(f"{counted} counted, {wrong} differ")
    return 1 if wrong else 0


if __name__ == "__main__":
    sys.exit(main())
