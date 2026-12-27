"""The server is told to stop while it answers: who pressed "Go back" gets the whole answer (server/handler.py last_answers)."""

import json
import os
import socket
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import urllib.request
from pathlib import Path

from server import handler

ROOT = Path(__file__).resolve().parent.parent

# server.py as it is, but for one command: like "Go back", it has the server stopped before its answer is out
STOPS = """
import os, signal, sys, time
import server.handler as h
def post(self):
    self.rfile.read(int(self.headers["Content-Length"]))
    time.sleep(0.05)  # the launcher reads the line and looks at what it is to start
    os.kill(os.getpid(), signal.SIGTERM)
    time.sleep(float(os.environ["ANSWER_AFTER"]))
    self.send_json({"words": "x" * 5000})
h.Handler._post = post
from server import renderers
renderers.start = lambda: None  # no search for players: it would reach those of the house
import importlib.util
spec = importlib.util.spec_from_file_location("wax_cli", "server.py")
cli = importlib.util.module_from_spec(spec)
spec.loader.exec_module(cli)
sys.argv = ["server.py"]
cli.main()
"""


class StopTest(unittest.TestCase):
    def test_it_waits_for_what_is_answered_and_no_longer(self):
        self.assertTrue(handler.last_answers(0))
        go, inside = threading.Event(), threading.Event()

        class Slow(handler.Handler):
            def _do_post(self):
                inside.set()
                go.wait(10)

        t = threading.Thread(target=lambda: Slow.do_POST(object.__new__(Slow)))
        t.start()
        self.assertTrue(inside.wait(5))
        self.assertFalse(handler.last_answers(0.05), "a command that takes long does not hold it")
        go.set()
        self.assertTrue(handler.last_answers(5))
        t.join()

    def stopped_by(self, answer_after: float) -> tuple[bytes, float]:
        with socket.socket() as s:
            s.bind(("127.0.0.1", 0))
            port = s.getsockname()[1]
        with tempfile.TemporaryDirectory() as data:
            env = {**os.environ, "DATA_DIR": data, "MUSIC_DIR": data + "/music", "HTTP_PORT": str(port), "OUTSIDE_PORT": "0", "METADATA_ONLINE": "0",
                   "UPDATE_CHECK": "0", "RENDERER_FILTER": "none", "BONJOUR": "0", "ANSWER_AFTER": str(answer_after)}  # fmt: skip
            server = subprocess.Popen([sys.executable, "-c", STOPS], cwd=ROOT, env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            self.addCleanup(server.kill)
            url = f"http://127.0.0.1:{port}"
            for _ in range(300):
                try:
                    urllib.request.urlopen(url + "/api/status", timeout=2).close()
                    break
                except OSError:
                    time.sleep(0.05)
            began = time.monotonic()
            request = urllib.request.Request(url + "/api/update/back", b"{}", {"Content-Type": "application/json"})
            try:
                with urllib.request.urlopen(request, timeout=10) as r:
                    said = r.read()
            except OSError:
                said = b""
            server.wait(10)
            return said, time.monotonic() - began

    def test_the_answer_is_whole(self):
        said, _ = self.stopped_by(0.3)
        self.assertEqual(len(json.loads(said or b"{}").get("words", "")), 5000)

    def test_a_long_answer_is_not_waited_for(self):
        said, took = self.stopped_by(8)
        self.assertEqual(said, b"")
        self.assertLess(took, 5)


if __name__ == "__main__":
    unittest.main()
