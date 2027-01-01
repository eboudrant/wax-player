"""What the server says is kept for an admin to save (server/serverlog.py): for some days, without what anybody searched, and never in the way."""

import contextlib
import io
import json
import logging
import os
import socket
import stat
import struct
import sys
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.request
from pathlib import Path
from unittest import mock

from server import admins, config, files, serverlog
from server.handler import Handler, Server


class LogTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.data = Path(tmp.name)
        self.out = io.StringIO()
        for name in ("stdout", "stderr"):
            p = mock.patch.object(sys, name, self.out)
            p.start()
            self.addCleanup(p.stop)
        self.addCleanup(serverlog.stop)  # before the streams are put back
        serverlog.start(self.data)

    def kept(self) -> list[str]:
        return [line[21:] for line in serverlog.everything().decode().splitlines()]

    def test_what_is_said_goes_on_and_is_kept_with_its_time(self):
        print("\n  Wax Player 1.2.3 is running")
        print("    library: /music")
        print("a trouble", file=sys.stderr)
        self.assertEqual(self.out.getvalue(), "\n  Wax Player 1.2.3 is running\n    library: /music\na trouble\n")
        self.assertEqual(self.kept(), ["Wax Player 1.2.3 is running", "  library: /music", "a trouble"])
        self.assertRegex(serverlog.everything().decode(), r"^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d  Wax Player")
        log = logging.Logger("one")
        log.addHandler(logging.StreamHandler(sys.stdout))
        log.warning("an episode gets no waveform")
        self.assertEqual(self.kept()[-1], "an episode gets no waveform")

    def test_when_nobody_takes_what_is_said(self):
        """The reader of the output is gone, or the disk that it goes to is full: the server goes on, and the day's file has the line."""

        class Gone(io.StringIO):
            def write(self, text):
                raise error

            def flush(self):
                raise error

        for error in (BrokenPipeError("nobody reads it"), OSError(28, "no space left"), ValueError("closed")):
            with self.subTest(error=error), mock.patch.object(sys, "stdout", serverlog._Copies(Gone())):
                print("  a line", flush=True)
                self.assertEqual(self.kept()[-1], "a line")
                sys.stdout.flush()

    def test_no_request_and_nothing_searched(self):
        for line in (
            "  09:12:13  GET    /api/search?q=secret  ->  200",
            "  09:12:13  GET    /api/search?q=secret  ->  500",
            "  09:12:13  outside GET    /api/secret  ->  404",
            '  "GET /api/search?q=secret words HTTP/1.1" 400 -',
            "  code 400, message Bad request syntax ('GET /api/search?q=secret words HTTP/1.1')",
        ):
            print(line)
        self.assertEqual(self.kept(), [])
        print("  error on GET /api/search?q=secret: ValueError('x')")
        print("  error on GET /api/tags/secret/more: ValueError('x')")
        self.assertEqual(self.kept(), ["error on GET /api/search ValueError('x')", "error on GET /api/tags ValueError('x')"])

    def test_the_real_lines_of_a_request_are_left_out(self):
        h = Handler.__new__(Handler)
        h.command, h.path = "GET", "/api/search?q=secret"
        h.log_message('"%s" %s %s', "GET /api/search?q=secret HTTP/1.1", "200", "-")
        self.assertIn("secret", self.out.getvalue())
        self.assertEqual(self.kept(), [])

    def test_one_line_stays_one_line(self):
        print("a name\x1b[2J\r\u202eevil " + "x" * 5000)
        self.assertEqual(len(self.kept()), 1)
        self.assertTrue(self.kept()[0].startswith("a name?[2J??evil xxx"))
        self.assertEqual(len(self.kept()[0]), serverlog.LONGEST)

    def test_lines_of_two_threads_are_not_mixed(self):
        def say(word):
            for _ in range(200):
                print(word * 20)

        both = [threading.Thread(target=say, args=(w,)) for w in "ab"]
        [t.start() for t in both]
        [t.join() for t in both]
        self.assertEqual(sorted(self.kept()), ["a" * 20] * 200 + ["b" * 20] * 200)

    def test_old_days_go_and_a_day_has_an_end(self):
        def day(ago):
            return time.strftime("%Y-%m-%d", time.localtime(time.time() - ago * 86_400))

        serverlog.stop()
        (self.data / "log").mkdir()
        for ago in (1, serverlog.DAYS - 1, serverlog.DAYS + 1, -400):  # the last one from when the clock was wrong
            (self.data / "log" / f"{day(ago)}.log").write_text(f"{day(ago)} 10:00:00  {ago} days ago\n")
        (self.data / "log" / "mine.txt").write_text("not ours")
        serverlog.start(self.data)
        with mock.patch.object(serverlog, "MOST", 300):
            for n in range(50):
                print("line", n)
        kept = self.kept()
        self.assertEqual(kept[:3], [f"{serverlog.DAYS - 1} days ago", "1 days ago", "line 0"])
        self.assertEqual(kept[-1], serverlog.FULL)
        self.assertLess(len(kept), 15)
        self.assertTrue((self.data / "log" / "mine.txt").exists())
        self.assertEqual([x["text"] for x in serverlog.last(2)["lines"]], kept[-2:])
        self.assertEqual(len(serverlog.last(1000)["lines"]), len(kept))

    @unittest.skipIf(os.name == "nt", "no modes there")
    def test_for_the_servers_user_alone(self):
        print("x")
        f = next((self.data / "log").iterdir())
        self.assertEqual((stat.S_IMODE(f.stat().st_mode), stat.S_IMODE(f.parent.stat().st_mode)), (0o600, 0o700))

    def test_python_may_say_something_while_a_line_is_written(self):
        real = serverlog._write

        def write(line):
            print("Exception ignored in ...", file=sys.stderr)
            real(line)

        with mock.patch.object(serverlog, "_write", write):
            t = threading.Thread(target=print, args=("one",), daemon=True)
            t.start()
            t.join(5)
            self.assertFalse(t.is_alive(), "it waits for itself")
        self.assertEqual(self.kept(), ["one"])

    def test_no_track_that_plays_and_not_who_signed_in(self):
        print("  media GET /api/files/12?x=1 Range=- agent=x")
        print("  sign-in: g***@family.example came in (Firefox)")
        self.assertEqual(self.kept(), ["sign-in: g***@... came in (Firefox)"])

    def test_a_disk_that_takes_nothing_stops_nobody(self):
        print("before")
        with mock.patch.object(serverlog, "_write", side_effect=OSError(28, "full")):
            print("meanwhile")
        print("after")
        self.assertIn("meanwhile", self.out.getvalue())
        self.assertEqual(self.kept(), ["before", "after"])


class AnswerTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        for p in (mock.patch.object(config, "DATA_DIR", Path(tmp.name)), mock.patch.object(Handler, "log_request", lambda *a: None)):
            p.start()
            self.addCleanup(p.stop)
        self.addCleanup(serverlog.stop)
        serverlog.start(Path(tmp.name))
        serverlog.keep("  something went wrong")
        self.server = Server(("127.0.0.1", 0), Handler)
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def ask(self, path, **headers):
        request = urllib.request.Request(f"http://127.0.0.1:{self.server.server_port}{path}", headers=headers)
        try:
            with urllib.request.urlopen(request) as a:
                return a.status, a.read(), a.headers
        except urllib.error.HTTPError as e:
            with e:
                return e.code, e.read(), e.headers

    def test_the_page_and_the_file(self):
        status, said, _ = self.ask("/api/log")
        self.assertEqual((status, [x["text"] for x in json.loads(said)["lines"]]), (200, ["something went wrong"]))
        status, said, headers = self.ask("/api/log/file")
        self.assertEqual((status, said), (200, serverlog.everything()))
        self.assertTrue(headers["Content-Type"].startswith("text/plain"))
        self.assertRegex(headers["Content-Disposition"], r'^attachment; filename="wax-player-log-\d{4}-\d\d-\d\d-\d{4}\.txt"$')

    def test_who_leaves_in_the_middle_is_no_line(self):
        for _ in range(3):
            s = socket.create_connection(("127.0.0.1", self.server.server_port))
            s.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER, struct.pack("ii", 1, 0))  # a reset
            s.close()
        time.sleep(0.3)
        self.assertEqual(self.ask("/api/log")[0], 200)
        self.assertEqual(len(serverlog.last()["lines"]), 1)

    def test_an_error_does_not_repeat_what_was_sent(self):
        with mock.patch.object(Handler, "_server_log", side_effect=ValueError("secret")):
            self.assertEqual(self.ask("/api/log?q=secret")[0], 500)
        with mock.patch.object(Handler, "parse_request", side_effect=ValueError("secret")), contextlib.suppress(OSError):
            self.ask("/api/log")
        said = serverlog.everything().decode()
        self.assertNotIn("secret", said)
        self.assertEqual(said.count("ValueError at mock.py"), 2, said)

    def test_what_ffmpeg_says_names_no_file(self):
        f = Path("/music/An Artist/02 My Song.flac")
        said = files.unnamed(f"Error opening input file {f}.\n[flac] 02 My Song.flac: broken".encode(), f)
        self.assertEqual(said, "Error opening input file the file.\n[flac] the file: broken")

    def test_at_home_and_for_an_admin_only(self):
        for path in ("/api/log", "/api/log/file"):
            self.assertEqual(self.ask(path, **{"Cf-Ray": "x"})[0], 403)
            with mock.patch.object(admins, "may", return_value=False):
                self.assertEqual(self.ask(path)[0], 403)
        self.assertEqual(self.ask("/api/log/other")[0], 404)


class EdgesTest(unittest.TestCase):
    def test_an_error_says_what_it_came_from_unless_that_was_put_aside(self):
        def failing(aside):
            try:
                try:
                    raise KeyError("inner")
                except KeyError:
                    if aside:
                        raise ValueError("outer") from None
                    raise ValueError("outer")  # noqa: B904
            except ValueError as e:
                return serverlog.what(e)

        self.assertRegex(failing(False), r"^ValueError at test_serverlog.py:\d+ failing, after KeyError at test_serverlog.py:\d+$")
        self.assertNotIn("KeyError", failing(True))

    def test_nothing_is_written_once_it_has_stopped_and_a_folder_that_is_gone_says_nothing(self):
        self.addCleanup(serverlog.stop)
        serverlog.stop()
        with serverlog._lock:
            serverlog._write("too late")
        self.assertEqual(serverlog.everything(), b"")
        with mock.patch.object(serverlog, "_folder", Path("/nonexistent/log")):
            self.assertEqual((serverlog._days(), serverlog.last()["lines"]), ([], []))


if __name__ == "__main__":
    unittest.main()
