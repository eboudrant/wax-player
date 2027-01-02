"""The switch of the port for outside (Settings > Wax Everywhere): it alone opens it, and never without an admin PIN."""

import itertools
import json
import os
import socket
import threading
import time
import unittest
from pathlib import Path
from unittest import mock

import test_door

from server import access, admins, config, door, signin

NAME = "music.example.com"
READY = {
    "host": NAME,
    "client_id": "123.apps.googleusercontent.com",
    "client_secret": "s3cret",
    "people": [{"address": "kim@example.com", "profile": "main"}],
}
AWAY = {"X_Forwarded_For": "8.8.8.8"}


class SwitchTest(test_door.Doors):
    def setUp(self):
        super().setUp()
        for p in (mock.patch.object(config, "OUTSIDE_PORT", 0), mock.patch.object(door, "LOOK", 0.02), mock.patch("builtins.print")):
            p.start()
            self.addCleanup(p.stop)
        self.addCleanup(door.stop)

    @property
    def file(self) -> Path:
        return self.root / "google-signin.json"

    def saved(self, **more):
        signin._save("google-signin.json", {**READY, **more})

    def post(self, path, body, **h):
        status, _, said = self.ask(self.home, "POST", path, json.dumps(body), Content_Type="application/json", **h)
        return status, json.loads(said)

    def turn(self, on, **h):
        return self.post("/api/outside/switch", {"on": on}, **h)

    def shown(self):
        return json.loads(self.ask(self.home, "GET", "/api/outside")[2])

    def closes(self):
        until = time.monotonic() + 5
        while door.is_open() and time.monotonic() < until:
            time.sleep(0.01)
        self.assertFalse(door.is_open())

    def opened(self):
        self.pin()
        self.saved()
        self.assertEqual(self.turn(True)[0], 200)
        self.assertTrue(door.is_open())

    def until(self, true, seconds=5):
        end = time.monotonic() + seconds
        while not true() and time.monotonic() < end:
            time.sleep(0.01)
        self.assertTrue(true())

    def ends(self, server):
        """Its thread ends for a reason of its own."""
        with mock.patch.object(server, "service_actions", side_effect=OSError("odd")), mock.patch.object(threading, "excepthook"):
            self.until(lambda: not server.serves)

    def test_a_port_that_stopped_by_itself_is_opened_anew(self):
        self.opened()
        first = door._server
        with mock.patch.object(door.invitation, "end") as invitations:
            self.ends(first)
            self.until(lambda: door.is_open())
        self.assertEqual(invitations.call_count, 1)
        self.assertIsNot(door._server, first)
        self.assertEqual(first.socket.fileno(), -1, "closed")
        with socket.create_connection(("127.0.0.1", door._server.server_address[1]), timeout=5) as c:
            c.sendall(b"GET /auth/ HTTP/1.0\r\n\r\n")
            self.assertIn(b"HTTP/1", c.recv(100), "it answers")

    def test_one_that_stops_at_once_each_time_is_tried_less_and_less(self):
        self.opened()
        made, real = [], door.DoorServer.serve_forever

        def serve(server, *_):
            made.append(time.monotonic())
            real(server, 0.01)

        odd = mock.patch.object(door.DoorServer, "service_actions", side_effect=OSError("odd"))
        quiet = mock.patch.object(threading, "excepthook")
        with (
            odd,
            quiet,
            mock.patch.object(door.DoorServer, "serve_forever", serve),
            mock.patch.object(door, "LONGEST", 0.5),
            mock.patch("builtins.print") as said,
        ):
            time.sleep(2.5)  # the first one looks up twice a second
            self.until(lambda: not door.is_open())  # each try has it open for a moment
            waits = [b - a for a, b in itertools.pairwise(made)]
            self.assertTrue(2 <= len(made) <= 8, made)
            self.assertGreater(waits[-1], waits[0])
            stopped, again = (sum(words in str(c) for c in said.call_args_list) for words in ("stopped by itself", "open again"))
            self.assertIn(stopped - again, (0, 1), "said once, and once more only when it was seen open meanwhile")
            self.assertGreater(stopped, 0)
            door.stop()

    def test_a_port_that_is_taken_for_a_while(self):
        self.opened()
        real, tries = door.DoorServer, []

        def taken(*args):
            tries.append(1)
            if len(tries) < 3:
                raise OSError(48, "taken")
            return real(*args)

        with mock.patch.object(door, "DoorServer", taken):
            self.ends(door._server)
            self.until(door.is_open)
        self.assertEqual(len(tries), 3)

    def waits(self):
        """It stopped by itself, and cannot be opened for now."""
        self.opened()
        p = mock.patch.object(door, "DoorServer", side_effect=OSError(48, "taken"))
        p.start()
        self.ends(door._server)
        self.until(lambda: door._server is None)
        self.assertFalse(door.is_open())
        return p

    def test_the_pin_goes_while_it_waits(self):
        p = self.waits()
        (self.root / "admin.json").unlink()
        self.until(lambda: door._looker is None)
        p.stop()
        time.sleep(0.2)
        self.assertEqual((door.is_open(), door._server, signin._settings()["on"]), (False, None, False))

    def test_the_switch_while_it_waits(self):
        p = self.waits()
        self.assertEqual(self.turn(False)[1]["open"], False)
        self.assertIsNone(door._looker)
        p.stop()
        time.sleep(0.2)
        self.assertFalse(door.is_open(), "off is off")
        with mock.patch.object(door, "LOOK", 30):  # not by the next look: by the switch
            self.assertEqual(self.turn(True)[1]["open"], True)

    def test_switched_on_again_while_it_waits_is_open_at_once(self):
        p = self.waits()
        looker = door._looker

        def still_taken(*a, **kw):  # for the one that waits: else it may open the port a moment before the switch does
            if threading.current_thread().name == "door-look":
                raise OSError(48, "taken")
            return real(*a, **kw)

        again = mock.patch.object(door, "DoorServer", still_taken)
        with door._following:  # it does not try meanwhile
            p.stop()
            real = door.DoorServer
            again.start()
        self.addCleanup(again.stop)
        with mock.patch.object(door, "_look"):
            self.assertEqual(self.turn(True)[1]["open"], True)
        self.assertIsNot(door._looker, looker)

    def test_closed_with_the_server_while_it_waits(self):
        p = self.waits()
        door.stop()
        door.stop()
        p.stop()
        time.sleep(0.2)
        self.assertEqual((door.is_open(), door._server, door._looker), (False, None, None))

    def test_no_thread_to_be_had(self):
        self.pin()
        real = threading.Thread.start
        for name in ("door", "door-look"):
            with self.subTest(name):

                def start(thread, name=name):
                    if thread.name == name:
                        raise RuntimeError("can't start new thread")
                    real(thread)

                with mock.patch.object(threading.Thread, "start", start):
                    self.saved()
                    self.assertEqual(self.turn(True)[1]["open"], False)
                self.assertIsNone(door._server)
                door.stop()  # comes back
                self.assertEqual(self.turn(False)[0], 200)

    def test_a_fresh_server_is_closed_whatever_the_file_of_the_project_says(self):
        for asked, never in ((False, False), (True, False), (False, True)):
            with mock.patch.multiple(config, OUTSIDE_ASKED=asked, OUTSIDE_NEVER=never):
                door.start()
                self.assertEqual((door.is_open(), access.own_door, self.file.exists()), (False, False, False))
                self.assertEqual(self.ask(self.home, "GET", "/api/status", **AWAY)[0], 200, "home as it was")

    def test_what_the_word_in_the_file_means(self):
        for word, asked, never in (
            ("", False, False),
            (" ", False, False),
            ("1", True, False),
            ("True", True, False),
            ("on", True, False),
            ("0", False, True),
            ("off", False, True),
            ("disabled", False, True),
        ):
            said = {**os.environ, "OUTSIDE": word, "DATA_DIR": str(self.root), "PYTHONPATH": str(test_door.Path(config.__file__).parent.parent)}
            out = test_door.subprocess.run(
                [test_door.sys.executable, "-c", "from server import config; print(config.OUTSIDE_ASKED, config.OUTSIDE_NEVER)"],
                env=said,
                capture_output=True,
                text=True,
                check=True,
            )
            self.assertEqual(out.stdout.split(), [str(asked), str(never)], word)

    def test_first_a_pin(self):
        self.saved()
        self.assertEqual(self.shown(), {"on": False, "pin": False, "forbidden": False, "why": ""}, "nobody's address")
        for path, body in (
            ("switch", {"on": True}),
            ("address", {"host": NAME}),
            ("client", {"client_id": "9.apps.googleusercontent.com", "client_secret": "x"}),
            ("people", {"address": "sam@example.com", "profile": "main"}),
            ("people/remove", {"address": "kim@example.com"}),
            ("browsers/remove", {"id": "x"}),
            ("check", {}),
        ):
            status, said = self.post(f"/api/outside/{path}", body)
            self.assertEqual((status, said), (409, {"error": signin.PIN_FIRST}), path)
        self.assertEqual(signin._settings(), READY, "as it was")
        with self.assertRaises(signin.SetupError):
            signin.switch(True)
        self.pin()
        self.assertEqual(self.turn(True)[1]["open"], True)
        self.assertEqual(self.shown()["people"][0]["address"], "kim@example.com")

    def test_off_where_it_never_was_on_writes_nothing(self):
        self.assertEqual(self.turn(False)[0], 200)
        self.assertFalse(self.file.exists())
        self.saved()
        self.turn(False)
        self.assertEqual((signin._settings(), access.own_door), (READY, False))
        self.assertEqual(self.ask(self.home, "GET", "/api/status", **AWAY)[0], 200)

    def test_the_pin_stays_while_it_is_on(self):
        self.opened()
        for port_open in (True, False):
            if not port_open:
                door.stop()  # as when another program has the port
            status, said = self.post("/api/admin/pin", {"pin": "", "current": "1357"})
            self.assertEqual((status, "Settings > Wax Everywhere" in said["error"], admins.locked()), (409, True, True))
        self.assertEqual(self.post("/api/admin/pin", {"pin": "5079", "current": "1357", "token": True})[0], 200, "another one is fine")
        signin.switch(False)
        self.token = admins.unlock("5079")
        self.assertEqual(self.post("/api/admin/pin", {"pin": "", "current": "5079"})[0], 200)

    def test_the_pins_file_deleted_by_hand_closes_it(self):
        with mock.patch.object(door, "_look"):
            self.opened()
            (self.root / "admin.json").unlink()
            self.assertEqual((signin._settings()["on"], signin.is_on()), (True, False), "before anybody has looked")
        door._look(door._looker)
        self.closes()
        self.assertEqual((signin._settings()["on"], self.shown()["why"]), (False, "pin"))
        self.assertTrue(access.own_door)
        self.assertEqual(self.ask(self.home, "GET", "/api/status", **AWAY)[0], 403, "home's port does not take its place")
        self.pin("5079")
        door.follow()
        self.assertEqual((door.is_open(), self.shown()["why"]), (False, "pin"), "not again by itself, and the page says why")
        self.assertEqual((self.turn(True)[1]["open"], self.shown()["why"]), (True, ""))

    def test_a_new_pin_at_once_does_not_leave_it_open(self):
        with mock.patch.object(door, "_look"):  # nobody looks in between
            self.opened()
            (self.root / "admin.json").unlink()
            self.pin("5079")
            self.assertEqual((signin.is_on(), signin._settings()["on"]), (False, False))
            door.follow()
            self.assertFalse(door.is_open())

    def test_no_new_pin_when_the_switch_cannot_be_turned_off(self):
        with mock.patch.object(door, "_look"):
            self.opened()
            (self.root / "admin.json").unlink()
            with mock.patch.object(signin, "_save", side_effect=OSError(28, "No space left on device")):
                self.assertEqual(self.post("/api/admin/pin", {"pin": "5079"})[0], 500)
                self.assertFalse(admins.locked())
                door.follow()
            self.assertEqual((door.is_open(), signin.is_on()), (False, False))
            self.file.write_text("{ broken")
            self.assertEqual(self.post("/api/admin/pin", {"pin": "5079"})[0], 500)

    def test_a_pin_that_cannot_be_read_counts_as_one(self):
        self.opened()
        (self.root / "admin.json").write_text("{ broken")
        self.assertTrue(signin.is_on())
        time.sleep(0.1)
        self.assertTrue(door.is_open())
        self.assertEqual(self.turn(False)[0], 403)
        (self.root / "admin.json").unlink()
        self.closes()

    def test_a_data_folder_that_is_away_for_a_moment(self):
        self.opened()
        with mock.patch.object(config, "DATA_DIR", self.root / "away"):
            self.assertFalse(signin.is_on(), "nobody is signed in")
            door.follow()
            self.assertTrue(access.own_door, "home's port does not open to outside meanwhile")
            self.assertEqual(self.post("/api/outside/switch", {"on": False})[0], 500, "off would not be kept, and it says so")
            self.assertFalse((self.root / "away").exists())
        self.assertTrue(signin._settings()["on"], "nothing was written")
        self.assertEqual((door.is_open(), signin.is_on()), (True, True), "and it goes on")

    def test_settings_that_are_damaged_while_it_is_open(self):
        self.opened()
        self.file.write_text("{ broken")
        self.closes()

    def test_turned_on_by_an_older_version_in_between(self):
        self.pin()
        self.saved(on=False, by=signin.BY[False])  # by this one; then back to 26.22, which keeps what it does not know
        self.saved(**{**signin._settings(), "on": True})
        door.start()
        self.assertEqual((door.is_open(), self.shown()["why"]), (False, "update"))

    def test_an_update_opens_nothing_by_itself(self):
        for asked, pin, stays, why in ((False, True, False, "update"), (False, False, False, "update"), (True, False, False, "update"), (True, True, True, "")):
            with self.subTest(asked=asked, pin=pin), mock.patch.object(config, "OUTSIDE_ASKED", asked):
                (self.root / "admin.json").unlink(missing_ok=True)
                self.file.unlink(missing_ok=True)
                self.token = ""
                if pin:
                    self.pin()
                self.saved(on=True)  # by 26.22
                self.assertFalse(signin.is_on(), "not before it was looked at")
                door.start()
                self.assertEqual((door.is_open(), signin.is_on(), self.shown()["on"], self.shown()["why"]), (stays, stays, stays, why))
                self.assertEqual(signin._settings()["people"], READY["people"], "what was typed stays")
                self.assertTrue(access.own_door)
        with mock.patch.object(config, "OUTSIDE_ASKED", False):
            door.start()
        self.assertTrue(door.is_open(), "later the switch alone counts")

    def test_an_update_that_cannot_write_opens_nothing(self):
        self.pin()
        self.saved(on=True)
        with mock.patch.object(config, "OUTSIDE_ASKED", True), mock.patch.object(signin, "_save", side_effect=OSError(30, "Read-only file system")):
            door.start()
        self.assertEqual((door.is_open(), access.own_door), (False, True))

    def test_forbidden_by_the_file_of_the_project(self):
        self.opened()
        with mock.patch.object(config, "OUTSIDE_NEVER", True):
            self.assertFalse(signin.is_on())
            self.closes()
            self.assertEqual((self.shown()["on"], self.shown()["forbidden"]), (True, True))
            self.assertEqual(self.turn(False)[0], 200, "off works")
            status, said = self.turn(True)
            self.assertEqual((status, "OUTSIDE" in said["error"]), (400, True))
        door.follow()
        self.assertFalse(door.is_open(), "and stays off once the line is gone")

    def test_nobody_is_signed_in_without_a_pin(self):
        self.opened()
        signin._save("signed-in.json", {"sessions": {signin._hash("k"): {"address": "kim@example.com", "mark": "m", "used": time.time()}}, "known": {}})
        self.saved(on=True, by=signin.BY[True], people=[{"address": "kim@example.com", "profile": "main", "number": "1", "mark": "m"}])
        self.assertEqual(signin.by_key("k")["profile"], "main")
        (self.root / "admin.json").unlink()
        self.assertIsNone(signin.by_key("k"))


if __name__ == "__main__":
    unittest.main()
