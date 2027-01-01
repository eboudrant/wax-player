"""That the library changed, told with what plays (server/news.py)."""

import http.client
import json
import math
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import test_events

from server import admins, config, database, hello, labels, news, player, profiles, renderers, scanner, userdata


class News(unittest.TestCase):
    def setUp(self):
        self.clock = 1000.0
        for p in (
            mock.patch.multiple(news, _told={}, _told_at=0.0, _covers=0, _covers_at=-math.inf, _scanned=False, _labels=(0, False), _labels_at=-math.inf),
            mock.patch.multiple(labels, _changes=0, _state={"running": False, "done": 0, "total": 0}),
            mock.patch.object(news.time, "monotonic", lambda: self.clock),
            mock.patch.object(scanner, "_state", {**scanner._state, "running": False}),
            mock.patch.object(database, "query", side_effect=AssertionError("a table was read")),
            mock.patch.object(database, "counts", side_effect=AssertionError("a table was read")),
        ):
            p.start()
            self.addCleanup(p.stop)

    def turn(self):
        return news.now()["library_turn"]

    def test_one_change_is_told_at_once_and_many_now_and_then(self):
        was = self.turn()
        self.assertEqual(self.turn(), was)
        self.clock += 60
        scanner.albums_changed()
        first = self.turn()
        self.assertNotEqual(first, was)
        said = set()
        for _ in range(40):  # four a second, for ten seconds
            self.clock += 0.25
            scanner.albums_changed()
            said.add(self.turn())
        self.assertEqual(len(said - {first}), 2)
        last = self.turn()
        scanner.albums_changed()
        self.assertEqual(self.turn(), last)
        self.clock += news.GAP
        self.assertNotEqual(self.turn(), last, "the last one is never left out")

    def test_a_tag_is_told_at_once(self):
        """Given on one device, seen on the others. A like is told by itself (`likes`), and is not one."""
        c, first = mock.Mock(), self.turn()
        self.clock += news.GAP
        userdata.changed(c, "album", "main", "key", 1.0)
        self.assertEqual(self.turn(), first)
        userdata.changed(c, "tag", "", "key", 1.0, "night")
        self.assertNotEqual(self.turn(), first)

    def test_covers_of_a_scan_are_told_at_its_end(self):
        was = self.turn()
        self.clock += 60
        scanner.cover_changed()
        one = self.turn()
        self.assertNotEqual(one, was)
        scanner._set(running=True)
        for _ in range(50):
            self.clock += 1
            scanner.cover_changed()
            self.assertEqual(self.turn(), one)
        scanner._set(running=False)
        self.assertNotEqual(self.turn(), one)

    def test_covers_that_come_by_themselves_are_told_now_and_then(self):
        was = self.turn()
        self.clock += 600
        scanner.cover_changed()
        said = [was, self.turn()]
        self.assertNotEqual(*said)
        for _ in range(300):  # one a second, for five minutes
            self.clock += 1
            scanner.cover_changed()
            if self.turn() != said[-1]:
                said.append(self.turn())
        self.assertEqual(len(said), 2 + 5)
        scanner.cover_changed()
        self.assertEqual(self.turn(), said[-1])
        scanner.albums_changed()
        self.clock += news.GAP
        self.assertNotEqual(self.turn(), said[-1], "what a person does is told at once")
        last, page = self.turn(), news.regrouped()
        self.clock += news.COVERS_GAP
        self.assertNotEqual(self.turn(), last, "the last one is never left out")
        self.assertEqual(news.regrouped(), page + 1, "the page's number goes with it")

    def labels_turn(self):
        return news.now()["labels_turn"]

    def test_labels_are_told_at_the_beginning_once_a_minute_and_at_the_end(self):
        said, library, told = [self.labels_turn()], self.turn(), 0.0
        for n in range(600):  # one each two seconds, for twenty minutes, looked at four times a second
            labels._changed(running=True, done=n, total=600)
            for _ in range(8):
                self.clock += 0.25
                if (turn := self.labels_turn()) != said[-1]:
                    said.append(turn)
                    self.assertGreaterEqual(self.clock, told + news.LABELS_GAP)
                    told = self.clock
        self.assertEqual(len(said), 1 + 20)
        labels._changed(done=600)
        self.assertEqual(self.labels_turn(), said[-1])
        labels._changed(running=False)
        self.assertNotEqual(self.labels_turn(), said[-1], "its end at once")
        self.assertEqual(self.turn(), library, "nobody reads the albums again for it")
        end = self.labels_turn()
        self.clock += 600
        self.assertEqual(self.labels_turn(), end, "and then it is quiet")
        for runs in (True, False, True):  # one after another within a minute
            labels._changed(running=runs)
            self.assertNotEqual(self.labels_turn(), end, "a beginning at once too")
            end = self.labels_turn()

    def test_a_short_search_that_nobody_saw_is_told(self):
        for _ in range(2):
            was = self.labels_turn()
            labels._changed(running=True, done=0, total=1)
            labels._changed(done=1)
            labels._changed(running=False)
            self.assertNotEqual(self.labels_turn(), was)

    def test_an_end_seen_half_is_told_whole(self):
        """The search runs in a thread of its own: a look may come between the two lines of `_changed`."""
        seen = []

        class Looked(dict):
            def update(state, *now, **more):
                seen.append(self.labels_turn())
                super().update(*now, **more)
                seen.append(self.labels_turn())

        for passed in (0, news.LABELS_GAP):
            labels._changed(running=True, done=0, total=1)
            self.labels_turn()
            self.clock += passed
            with mock.patch.object(labels, "_state", Looked(labels._state)):
                labels._changed(running=False)
                self.assertNotIn(self.labels_turn(), seen)

    def test_it_waits_for_nothing_on_the_share(self):
        with scanner._watch_lock:
            self.assertGreater(self.turn(), 0)

    def test_a_scan_tells_how_far_it_is(self):
        self.assertIsNone(news.now()["scan"])
        scanner._set(running=True, phase="reading tags", total=900, done=0)
        self.assertEqual(news.now()["scan"], {"phase": "reading tags", "done": 0, "total": 900}, "its beginning at once")
        for n in range(1, 400):
            self.clock += 0.01
            scanner._set(done=n)
            self.assertEqual(news.now()["scan"]["done"], 0)
        self.clock += 2
        scanner._set(done=500)
        self.assertEqual(news.now()["scan"]["done"], 500)
        was = self.turn()
        scanner.albums_changed()
        scanner._set(running=False)
        self.assertIsNone(news.now()["scan"], "its end too")
        self.assertNotEqual(self.turn(), was)

    def test_a_server_that_started_anew_says_another_number(self):
        was = self.turn()
        with mock.patch.multiple(news, _told={}, _key=bytes(16)):
            self.assertNotEqual(self.turn(), was)


class Choices(unittest.TestCase):
    def setUp(self):
        self.tmp = tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        for p in (
            mock.patch.object(config, "DATA_DIR", Path(tmp.name)),
            mock.patch.object(config, "METADATA_ONLINE", True),
            mock.patch.object(renderers, "SETTINGS_FILE", Path(tmp.name) / "settings.json"),
            mock.patch.object(profiles, "_known", {"main", "robin", "kim"}),
            mock.patch.multiple(news, _choices={}, _choices_of=()),
        ):
            p.start()
            self.addCleanup(p.stop)

    def turns(self):
        out = []
        for who in ("main", "robin", "kim"):
            with profiles.use(who):
                out.append(news.now()["choices_turn"])
        return out

    def changed(self, what):
        was = self.turns()
        what()
        now = self.turns()
        self.assertEqual(self.turns(), now)
        return [a != b for a, b in zip(was, now, strict=True)]

    def test_what_one_chose_is_told_to_that_one(self):
        for key, value in (("theme", "warm"), ("meter_look", "light"), ("cover_colors", "off")):
            self.assertEqual(self.changed(lambda key=key, value=value: profiles.keep(key, value, "robin")), [False, True, False], key)
        self.assertEqual(self.changed(lambda: profiles.keep("theme", "wax", "main")), [True, False, True], "who has not chosen follows the first one")
        self.assertEqual(self.changed(lambda: renderers.save_settings(max_volume=30)), [False] * 3)
        self.assertEqual(self.changed(lambda: profiles.keep("incognito", True, "robin")), [False] * 3)

    def test_who_there_is_and_the_pin_to_everybody(self):
        self.assertEqual(self.changed(profiles._changed), [True] * 3)
        self.assertEqual(self.changed(lambda: setattr(admins, "changes", admins.changes + 1)), [True] * 3)
        file = Path(self.tmp.name) / "admin.json"
        file.write_text(json.dumps({"salt": "00", "pin": "00", "devices": {}}))
        self.assertEqual(self.changed(file.unlink), [True] * 3, "deleted by hand: the way back from a forgotten PIN")
        self.assertEqual(self.changed(lambda: renderers.save_settings(podcasts=True)), [True] * 3)

    def test_the_settings_are_read_once_for_each_change(self):
        self.turns()
        with mock.patch.object(renderers, "load_settings", side_effect=AssertionError("the file was read")):
            self.turns()


class Route(test_events.RouteTest):
    """Its own tests run in test_events.py."""

    test_the_state_then_each_change_until_the_app_hangs_up = None
    test_one_too_many_is_refused = None


class Sent(Route):
    """Over the open connection, whatever plays."""

    def test_a_change_of_the_library_and_nothing_else(self):
        with mock.patch.object(news, "GAP", 0.0):
            c, r = self.listen()
            self.addCleanup(c.close)
            before = self.event(r)
            scanner.albums_changed()
            after = self.event(r)
        self.assertNotEqual(after.pop("library_turn"), before.pop("library_turn"))
        self.assertEqual(after, before)
        self.assertIn("library_news", hello.CAN)


class NoDevice(Route):
    """Nothing is chosen that could play."""

    def test_it_comes_all_the_same(self):
        self.zone.glance.side_effect = player.Player(poll=False, udn="").state
        self.zone.other = None
        c, r = self.listen()
        self.addCleanup(c.close)
        open_line = self.event(r)
        c = http.client.HTTPConnection(*self.httpd.server_address, timeout=5)
        self.addCleanup(c.close)
        c.request("GET", "/api/player")
        for said in (open_line, json.loads(c.getresponse().read())):
            self.assertIsNone(said["renderer"])
            self.assertGreater(said["library_turn"], 0)
            self.assertIsNone(said["scan"])


if __name__ == "__main__":
    unittest.main()
