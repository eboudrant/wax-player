"""The line in the server's log for each pause and play (server/pausetimes.py)."""

import contextlib
import io
import re
import threading
import time
import unittest
from unittest import mock

import test_pause_play as base

from server import handler, pausetimes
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
            with self.t.client("pause"):
                self.now += 0.4
                self.t.waited()
                self.t.command(1)
                self.t.step("sent")
                self.t.seen(False, self.now)  # a poll from before the device took it
                self.now += 0.3
                self.t.step("taken")
            self.now += 0.5
            self.t.seen(True, self.now)
            self.now += 1
            self.t.seen(False, self.now)
            self.t.seen(False, self.now)

        self.assertEqual(self.lines(do), ["pause: waited 0.40 s for the player, sent at 0.40 s, taken at 0.70 s, the device says so at 2.20 s"])

    def test_refused_first_replaced_failed_and_never_said(self):
        def do():
            with self.t.client("resume"):
                self.t.command(1)
                self.t.step("sent")
                self.t.refused()
                self.t.step("sent")
                self.t.refused()
                self.t.step("taken")
            with contextlib.suppress(UpnpError), self.t.client("pause"):
                self.t.command(2)
                self.t.step("sent")
                self.t.refused()
                raise UpnpError("no")
            with self.t.client("pause"):
                self.t.command(3)
                self.t.step("taken")
            self.now += pausetimes.GIVE_UP + 1
            self.t.seen(True, self.now)

        self.assertEqual(
            self.lines(do),
            [
                "play: sent at 0.00 s, taken at 0.00 s, refused 2 times, then another command came",
                "pause: sent at 0.00 s, refused once, not done",
                "pause: taken at 0.00 s, the device does not say so after 15 s",
            ],
        )

    def test_two_pauses_that_cross(self):
        """The first is taken, or fails, while the second waits: that is not the second one's."""
        for fails in (False, True):
            with self.subTest(fails=fails):
                self.cross(fails)

    def cross(self, fails: bool):
        def second():
            with self.t.client("pause"):
                self.t.command(2)
                came.set()
                first.join()
                self.now += 0.5
                self.t.step("taken")

        def do_first():
            with contextlib.suppress(UpnpError), self.t.client("pause"):
                self.t.command(1)
                self.t.step("sent")
                other.start()
                came.wait()
                self.now += 0.7
                self.t.refused()
                self.t.step("taken")
                if fails:
                    raise UpnpError("no")

        came, first, other = threading.Event(), threading.Thread(target=do_first), threading.Thread(target=second)

        def do():
            first.start()
            first.join()
            other.join()
            self.t.seen(False, self.now)

        self.assertEqual(self.lines(do), ["pause: sent at 0.00 s, then another command came", "pause: taken at 1.20 s, the device says so at 1.20 s"])

    def test_the_hour_is_when_it_came(self):
        with contextlib.redirect_stdout(out := io.StringIO()), mock.patch.object(pausetimes.time, "time", lambda: self.now):
            with self.t.client("pause"):
                self.t.command(1)
                came = time.strftime("%H:%M:%S", time.localtime(self.now))
            self.now += 3600
            self.t.command(2)  # a stop, or a new track
        self.assertEqual(out.getvalue(), f"  {came} pause: then another command came\n")


class PlayerLineTest(base.PausePlayTest):
    def told_log(self, do) -> str:
        with contextlib.redirect_stdout(out := io.StringIO()):
            do()
        return out.getvalue()

    def test_a_pause_and_a_play_of_ours(self):
        def do():
            for command in (self.pl.pause, self.pl.resume):
                with self.pl.times.client(command.__name__):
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
            with self.pl.times.client("pause"):
                self.assertIsNone(self.pl.tell_other("pause", {}))
                self.pl.pause()
            self.pl._poll()
            t.join()

        self.assertRegex(self.told_log(do), r"pause: waited 0\.[12]\d s for the player, sent at 0\.[12]\d s")

    def test_the_radio(self):
        self.radio("play")

        def do():
            with self.pl.times.client("pause"):
                self.pl.pause()

        self.assertRegex(self.told_log(do), r"pause: sent at .*, taken at .*, the device says so")

    def test_other_commands_and_polls_write_nothing(self):
        def do():
            with self.pl.times.client("next"), mock.patch.object(self.pl, "_play_at", return_value={}):
                self.pl.next()
            self.pl.pause()  # not a client's: the device test, or the sleep timer
            self.pl._poll()

        self.assertEqual(self.told_log(do), "")

    def test_a_client_that_hung_up_while_the_device_took_it(self):
        h = handler.Handler.__new__(handler.Handler)
        h.path, h.headers = "/api/player/pause", {}
        h.read_json, h._zone, h.send_json = dict, lambda: self.pl, mock.Mock(side_effect=BrokenPipeError)

        def do():
            with mock.patch.object(handler.admins, "anyone", return_value=True), self.assertRaises(BrokenPipeError):
                h._post()
            self.pl._poll()

        self.assertRegex(self.told_log(do), r"taken at \S+ s, the device says so")

    def test_a_failed_one(self):
        def do():
            with mock.patch.object(self.dev, "call", side_effect=UpnpError("gone")), self.assertRaises(UpnpError), self.pl.times.client("pause"):
                self.pl.pause()

        self.assertRegex(self.told_log(do), r"pause: sent at 0\.\d\d s, not done")

    def test_a_play_that_gave_way_to_a_stop(self):
        def do():
            with self.pl.times.client("resume"), mock.patch.object(self.pl, "_command", return_value=None):
                self.pl.resume()
            self.pl.stop()
            self.pl._play_at(1)  # the server by itself, long after
            self.pl._poll()

        self.assertRegex(self.told_log(do), r"^  \S+ play: then another command came\n$")


for _name in dir(base.PausePlayTest):  # its pretend device is used here, not its tests
    if _name.startswith("test_") and _name not in PlayerLineTest.__dict__:
        setattr(PlayerLineTest, _name, None)


class OnlyThisCommandTest(LineTest):
    """A line is about one pause or play of a client: nothing else writes into it."""

    def test_a_command_of_the_server_itself_gets_no_line(self):
        def do():
            self.t.command(1)
            self.t.step("sent")
            self.t.waited()
            self.t.seen(True, self.now)

        self.assertEqual(self.lines(do), [])

    def test_a_step_counts_the_first_time_only(self):
        def do():
            with self.t.client("resume"):
                self.t.command(1)
                self.t.command(1)
                self.t.step("sent")
                self.now += 1
                self.t.step("sent")
                self.t.step("taken")
            self.t.seen(False, self.now)
            self.t.seen(True, self.now)

        self.assertEqual(self.lines(do), ["play: sent at 0.00 s, taken at 1.00 s, the device says so at 1.00 s"])


for name in [n for n in vars(LineTest) if n.startswith("test_")]:
    setattr(OnlyThisCommandTest, name, None)


if __name__ == "__main__":
    unittest.main()
