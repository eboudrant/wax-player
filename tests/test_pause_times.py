"""The line in the server's log for each pause and play (server/pausetimes.py)."""

import contextlib
import io
import re
import threading
import time
import unittest
from unittest import mock

import test_pause_play as base

from server import pausetimes
from server.pausetimes import PauseTimes
from server.upnp.device import UpnpError


class LineTest(unittest.TestCase):
    def setUp(self):
        self.t = PauseTimes()
        self.now = 100.0
        p = mock.patch.object(pausetimes.time, "monotonic", lambda: self.now)
        p.start()
        self.addCleanup(p.stop)

    def lines(self, do) -> list[str]:
        with contextlib.redirect_stdout(out := io.StringIO()):
            do()
        return [re.sub(r"^  \d\d:\d\d:\d\d ", "", x) for x in out.getvalue().splitlines()]

    def test_a_pause(self):
        def do():
            self.t.came("pause", self.now, 0.4)
            self.now += 0.4
            self.t.step("sent", "pause")
            self.t.seen(False, self.now)  # a poll from before the device took it
            self.now += 0.3
            self.t.step("taken", "pause")
            self.now += 0.5
            self.t.seen(True, self.now)
            self.now += 1
            self.t.seen(False, self.now)
            self.t.seen(False, self.now)

        self.assertEqual(self.lines(do), ["pause: waited 0.40 s for the player, sent at 0.40 s, taken at 0.70 s, the device says so at 2.20 s"])

    def test_refused_first_replaced_failed_and_never_said(self):
        def do():
            self.t.came("resume", self.now, 0)
            self.t.step("sent", "play")
            self.t.refused("play")
            self.t.refused("play")
            self.t.step("sent", "play")
            self.t.step("taken", "play")
            self.t.came("pause", self.now, 0)
            self.t.failed("pause")
            self.t.failed("pause")
            self.t.came("pause", self.now, 0)
            self.t.step("taken", "play")
            self.t.refused("play")
            self.t.failed("resume")
            self.t.step("taken", "pause")
            self.now += pausetimes.GIVE_UP + 1
            self.t.seen(True, self.now)

        self.assertEqual(
            self.lines(do),
            [
                "play: sent at 0.00 s, taken at 0.00 s, refused 2 times, then another command came",
                "pause: not done",
                "pause: taken at 0.00 s, the device does not say so after 15 s",
            ],
        )


class PlayerLineTest(base.PausePlayTest):
    def told_log(self, do) -> str:
        with contextlib.redirect_stdout(out := io.StringIO()):
            do()
        return out.getvalue()

    def test_a_pause_and_a_play_of_ours(self):
        def do():
            for command in (self.pl.pause, self.pl.resume):
                self.pl.command_came(command.__name__)
                command()
                self.pl._poll()

        lines = self.told_log(do).splitlines()
        self.assertEqual(len(lines), 2)
        for line, name in zip(lines, ("pause", "play"), strict=True):
            self.assertRegex(line, rf"^  \d\d:\d\d:\d\d {name}: sent at 0\.\d\d s, taken at 0\.\d\d s, the device says so at 0\.\d\d s$")
            self.assertNotIn("Song", line)

    def test_it_waited_for_the_player(self):
        held = threading.Event()

        def hold():
            with self.pl.lock:
                held.set()
                time.sleep(0.2)

        def do():
            t = threading.Thread(target=hold)
            t.start()
            held.wait()
            self.pl.command_came("pause")
            self.pl.pause()
            self.pl._poll()
            t.join()

        self.assertRegex(self.told_log(do), r"pause: waited 0\.[12]\d s for the player, sent at 0\.[12]\d s")

    def test_the_radio(self):
        self.radio("play")

        def do():
            self.pl.command_came("pause")
            self.pl.pause()

        self.assertRegex(self.told_log(do), r"pause: sent at .*, taken at .*, the device says so")

    def test_other_commands_and_polls_write_nothing(self):
        def do():
            self.pl.command_came("next")
            self.pl.pause()  # not a client's: the device test, or the sleep timer
            self.pl._poll()

        self.assertEqual(self.told_log(do), "")

    def test_a_refused_one(self):
        def do():
            self.pl.command_came("pause")
            with mock.patch.object(self.dev, "call", side_effect=UpnpError("gone")), self.assertRaises(UpnpError):
                self.pl.pause()
            self.pl.times.failed("pause")

        self.assertRegex(self.told_log(do), r"pause: sent at .*, not done")


for _name in dir(base.PausePlayTest):  # its pretend device is used here, not its tests
    if _name.startswith("test_") and _name not in PlayerLineTest.__dict__:
        setattr(PlayerLineTest, _name, None)
