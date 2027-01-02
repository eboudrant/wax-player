"""Does a server go on when nobody takes what it says? nolog.py --music FOLDER [--cwd FOLDER] COMMAND...

Twice: with its output on a pipe whose reader goes away, and on /dev/full, a disk without room (Linux). Then requests that write to the log and others that fail
inside (values of the wrong kind): each gets an answer, the program is still there after them, and ends when it is asked. Last line: N counted, M differ."""

import argparse
import http.client
import json
import os
import shutil
import signal
import socket
import subprocess
import sys
import tempfile
import time

ODD = (("/api/like", {"kind": "track", "id": {}, "liked": True}), ("/api/player/volume", {"volume": []}), ("/api/settings/scan_check", {"minutes": {"a": 1}}),
       ("/api/playlists", {"name": ["x"], "track_ids": {"x": [1]}}), ("/api/player/seek", {"position": {}}), ("/api/browser/sync", {"client": "c" * 20, "report": [1]}))  # fmt: skip


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--music", required=True)
    p.add_argument("--cwd")
    p.add_argument("command", nargs=argparse.REMAINDER)
    a = p.parse_args()
    seen: list[bool] = []

    def check(what: str, good: bool, more: object) -> None:
        seen.append(good)
        print(f"{'ok  ' if good else 'FAIL'} {what}: {more}", flush=True)

    def ask(port: int, method: str, path: str, body=None) -> int | str:
        c = http.client.HTTPConnection("127.0.0.1", port, timeout=20)
        try:
            c.request(method, path, None if body is None else json.dumps(body), {"Content-Type": "application/json"})
            r = c.getresponse()
            r.read()
            return r.status
        except (OSError, http.client.HTTPException) as e:
            return repr(e)
        finally:
            c.close()

    def run(what: str, out, gone) -> None:
        with socket.create_server(("127.0.0.1", 0)) as s:
            port = s.getsockname()[1]
        data = tempfile.mkdtemp(prefix="nolog-")
        words = [*a.command, "--port", str(port), "--data", f"{data}/library", "--music", a.music, "--offline"]
        server = subprocess.Popen(words, cwd=a.cwd, stdin=subprocess.DEVNULL, stdout=out, stderr=out)
        try:
            until = time.monotonic() + 60
            while ask(port, "GET", "/api/hello") != 200 and server.poll() is None and time.monotonic() < until:
                time.sleep(0.05)
            gone()
            said = [ask(port, "GET", "/api/status") for _ in range(20)]
            check(f"{what}, 20 that are logged", said == [200] * 20, sorted(set(map(str, said))))
            said = [ask(port, "POST", path, body) for path, body in ODD * 3]
            check(f"{what}, {len(said)} that fail inside", all(isinstance(x, int) for x in said), sorted(set(map(str, said))))
            check(f"{what}, and after them", ask(port, "GET", "/api/hello") == 200 and server.poll() is None, f"{'it runs' if server.poll() is None else f'it ended with {server.returncode}'}")
            server.send_signal(signal.SIGTERM)
            check(f"{what}, it ends when asked", server.wait(15) == 0, f"with {server.returncode}")
        except subprocess.TimeoutExpired:
            check(f"{what}, it ends when asked", False, "it did not")
        finally:
            if server.poll() is None:
                server.kill()
                server.wait()
            shutil.rmtree(data, ignore_errors=True)

    reads, writes = os.pipe()
    run("a pipe that nobody reads", writes, lambda: (os.close(reads), os.close(writes)))
    if os.path.exists("/dev/full"):
        with open("/dev/full", "wb") as full:
            run("a full disk", full, lambda: None)
    print(f"{len(seen)} counted, {seen.count(False)} differ")
    return 0 if all(seen) else 1


if __name__ == "__main__":
    sys.exit(main())
