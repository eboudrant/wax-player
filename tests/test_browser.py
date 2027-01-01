"""Playing in a web browser: the browser is a renderer driven by its page's syncs. Commands reach the page, its
reports move the player (gapless included), reports from before a command are ignored, only one tab plays, a closed
page is "not connected", files go out as they are, and listens are recorded."""

import json
import tempfile
import time
import unittest
from pathlib import Path
from unittest import mock

from server import browser, config, database, player, renderers

CLIENT = "client-0123456789"


class Page:
    """A browser page: applies what the server wants, reports what it plays."""

    def __init__(self, tab="tab-1"):
        self.tab, self.cmd, self.uri, self.next_uri, self.state, self.pos, self.seek_seq = tab, 0, "", "", "STOPPED", 0.0, 0
        self.active = None

    def sync(self, claim=False, state=None, pos=None, dur=200):
        if state:
            self.state = state
        if pos is not None:
            self.pos = pos
        report = {"cmd": self.cmd, "uri": self.uri, "state": self.state, "position": self.pos, "duration": dur, "volume": 80}
        d = browser.register(CLIENT, "Chrome on macOS").sync(self.tab, report, claim=claim)
        self.active = d["active"]
        if d["active"]:
            self.cmd, self.uri, self.next_uri = d["cmd"], d["uri"], d["next_uri"]
            self.state = {"PLAYING": "PLAYING", "PAUSED_PLAYBACK": "PAUSED_PLAYBACK"}.get(d["want"], "STOPPED") if self.uri else "STOPPED"
            if d["seek"]["seq"] > self.seek_seq:
                self.seek_seq, self.pos = d["seek"]["seq"], d["seek"]["to"]
        return d

    def end_of_track(self):
        """The track ends: the page goes on with the preloaded next one by itself."""
        self.uri, self.next_uri, self.pos = self.next_uri, "", 0.0


class BrowserTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        root = Path(self.tmp.name)
        self.saved = (renderers.SETTINGS_FILE, player.POLL_SECONDS, config.DATA_DIR)
        renderers.SETTINGS_FILE, player.POLL_SECONDS, config.DATA_DIR = root / "settings.json", 3600, root
        database.connect(root / "library.db", root / "user.db")
        c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (1, 'A\x1fa', 'Album', 'Artist', 'A')")
        for n, ext in ((1, "flac"), (2, "flac"), (3, "aiff")):
            c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)"
                      " VALUES (?, ?, 'A', 0, 0, ?, 'Artist', 'Album', ?, 200, 1)", (n, f"A/0{n}.{ext}", f"Song {n}", n))  # fmt: skip
        c.commit()
        self.page = Page()
        self.page.sync(claim=True)
        self.pl = player.Player(poll=False)
        self.pl.select(browser.udn_of(CLIENT))

    def tearDown(self):
        with renderers._lock:
            renderers._devices.pop(browser.udn_of(CLIENT), None)
        renderers.SETTINGS_FILE, player.POLL_SECONDS, config.DATA_DIR = self.saved
        self.tmp.cleanup()

    def test_commands_reach_the_page_and_its_reports_move_the_player(self):
        self.pl.play_tracks([1, 2], 0)
        d = self.page.sync()
        self.assertEqual((d["uri"], d["want"]), ("/media/1.flac?e=" + d["uri"].split("=")[1], "PLAYING"), "a relative URL")
        self.pl._poll()
        self.assertEqual(self.pl.state()["transport"], "TRANSITIONING", "until the page says it plays")
        self.page.sync(state="PLAYING", pos=12)
        self.pl._poll()
        s = self.pl.state()
        self.assertTrue(s["playing"])
        self.assertEqual((s["position"], s["track"]["title"], s["volume"]), (12, "Song 1", 80))
        self.assertTrue(self.page.sync()["next_uri"].startswith("/media/2.flac"), "the next track is preloaded (gapless)")
        self.pl.seek(150)
        self.assertEqual(self.page.sync()["seek"]["to"], 150)
        self.pl.pause()
        self.assertEqual(self.page.sync()["want"], "PAUSED_PLAYBACK")

    def test_play_with_an_empty_queue_is_refused(self):
        """The page has nothing to play: it is not told to, and nobody is told that it plays."""
        before = self.page.sync()["cmd"]
        with self.assertRaisesRegex(player.UpnpError, "nothing to play"):
            self.pl.resume()
        d = self.page.sync()
        self.assertEqual((d["want"], d["uri"], d["cmd"]), ("STOPPED", "", before))
        self.assertFalse(self.pl.state()["playing"])
        self.pl.add([1])
        self.assertEqual(self.pl.resume()["track"]["title"], "Song 1", "with music it plays")

    def test_the_track_that_was_there_before_the_music_moved_is_no_music(self):
        """The queue went to another device: Play here does not start its old track again, without a queue."""
        self.pl.play_tracks([1], 0)
        self.page.sync(state="PLAYING", pos=30)
        self.pl._poll()
        with self.pl.lock:
            self.pl._hand_over()
        self.page.sync()
        with self.assertRaisesRegex(player.UpnpError, "nothing to play"):
            self.pl.resume()
        self.assertEqual(self.page.sync()["want"], "STOPPED")

    def test_a_report_from_before_a_command_does_not_undo_it(self):
        self.pl.play_tracks([1], 0)
        self.page.sync(state="PLAYING", pos=30)
        stale = self.page.cmd
        self.pl.pause()
        report = {"cmd": stale, "uri": self.page.uri, "state": "PLAYING", "position": 31, "duration": 200}
        browser.register(CLIENT, "x").sync("tab-1", report)
        self.pl._poll()
        self.assertEqual(self.pl.state()["transport"], "PAUSED_PLAYBACK")

    def test_a_jump_just_before_the_next_track_is_none_in_that_one(self):
        self.pl.play_tracks([1, 2], 0)
        self.page.sync(state="PLAYING", pos=30)
        self.page.sync()
        self.pl.seek(150)
        self.pl.play_tracks([2], 0)  # before the page has asked again
        self.page.sync()
        self.assertEqual((self.pl.state()["track"]["id"], self.page.pos), (2, 0))
        self.pl.seek(20)
        self.page.sync()
        self.assertEqual(self.page.pos, 20)

    def test_gapless_and_the_listen_is_recorded(self):
        self.pl.play_tracks([1, 2], 0)
        self.page.sync()
        for pos in range(1, 200, 20):
            self.page.sync(state="PLAYING", pos=pos)
            self.pl._poll()
        self.page.end_of_track()
        self.page.sync(state="PLAYING", pos=1)
        self.pl._poll()
        self.assertEqual(self.pl.state()["track"]["title"], "Song 2", "the page moved on by itself")
        self.page.sync(state="ENDED", pos=200)
        self.pl._poll()
        self.assertEqual(self.pl.state()["transport"], "STOPPED")
        rows = database.query("SELECT title, outcome, renderer FROM u.listens ORDER BY id")
        self.assertEqual(rows[0]["title"], "Song 1")
        self.assertEqual(rows[0]["renderer"], "Chrome on macOS")

    def test_one_tab_plays_and_a_closed_page_is_not_connected(self):
        other = Page("tab-2")
        self.assertFalse(other.sync()["active"], "the tab that chose the browser plays, not this one")
        with mock.patch("time.time", return_value=browser.time.time() + browser.STALE + 1):
            self.assertTrue(other.sync()["active"], "the first tab is gone: another one takes over")
        dev = renderers.get(browser.udn_of(CLIENT))
        dev.seen = 0
        self.pl.poll_once()
        self.assertFalse(self.pl.state()["connected"])
        with self.assertRaises(player.UpnpError):
            self.pl.play_tracks([1], 0)

    def test_a_slow_background_tab_stays_connected_and_a_closing_one_says_so(self):
        self.pl.play_tracks([1], 0)
        self.page.sync(state="PAUSED_PLAYBACK", pos=10)
        with mock.patch("time.time", return_value=browser.time.time() + 65):  # a hidden tab syncs once a minute
            self.pl.poll_once()
        self.assertTrue(self.pl.state()["connected"])
        dev = renderers.get(browser.udn_of(CLIENT))
        dev.bye("another-tab")
        self.assertTrue(dev.alive, "only the playing tab's goodbye counts")
        dev.bye("tab-1")
        self.pl.poll_once()
        self.assertFalse(self.pl.state()["connected"])
        self.assertIn("not answering", self.pl.state()["error"])
        self.page.sync()  # reloaded: back at once
        self.pl.poll_once()
        self.assertTrue(self.pl.state()["connected"])

    def test_one_that_is_just_being_added_is_not_forgotten(self):
        """Two pages open at the same moment: the second is registered before the first has said anything. And one that closed goes, as before."""
        first = browser.register("first-browser-1", "Chrome")
        browser.register("second-browser-1", "Safari")
        self.assertIs(renderers.get(first.udn), first)
        first.sync("tab-1", {}, claim=True)
        first.bye("tab-1")
        browser.register("third-browser-1", "Firefox")
        self.assertIsNone(renderers.get(first.udn))
        with mock.patch.object(browser.time, "time", return_value=time.time() + browser.FORGET + 60):  # it never said anything: not kept for ever
            browser.register("fourth-browser-1", "Firefox")
            self.assertIsNone(renderers.get(browser.udn_of("second-browser-1")))

    def test_other_browsers_are_not_listed(self):
        browser.register("other-browser-1", "Safari on iPhone")
        mine = browser.udn_of(CLIENT)
        udns = [r["udn"] for r in renderers.status(mine, mine)["renderers"]]
        self.assertEqual(udns, [mine], "its own browser only")
        self.assertEqual(renderers.status(mine, browser.udn_of("other-browser-1"))["renderers"][0]["udn"], browser.udn_of("other-browser-1"))
        self.assertEqual(len(renderers.status(mine, "")["renderers"]), 0, "a browser is not listed on other pages")
        self.assertEqual(len(renderers.status(mine, "", "shared")["renderers"]), 0, "nor with one queue for all")
        renderers._devices.pop(browser.udn_of("other-browser-1"), None)
        with self.assertRaises(ValueError):
            browser.register("bad id!", "x")

    def test_an_app_says_what_it_plays_on(self):
        dev = browser.register("a-phone-0001", "Fernhill 9", "phone")
        self.assertEqual(dev.model, "Phone")
        dev.seen = 0
        with self.assertRaisesRegex(player.UpnpError, "on that phone"):
            dev.call(browser.AVT, "Play")
        self.assertEqual(browser.register("a-phone-0001", "Fernhill 9", "tablet").model, "Tablet")
        self.assertEqual(browser.register("a-phone-0001", "Fernhill 9", "fridge").model, "Web browser")
        renderers._devices.pop(browser.udn_of("a-phone-0001"), None)

    def test_the_shared_cases_are_what_the_server_says(self):
        cases = json.loads((Path(__file__).parent.parent / "shared/cases/play-here.json").read_text(encoding="utf-8"))["cases"]
        real = self.page.sync()
        for answer in (step["answer"] for case in cases for step in case["steps"] if step.get("answer", {}).get("active")):
            self.assertEqual({k: v for k, v in real.items() if k not in answer}.keys(), set(), "a field that the cases leave out")
            self.assertEqual(answer.keys(), real.keys())
            self.assertIn(answer["want"], browser.STATES)

    def test_files_go_out_as_they_are(self):
        self.pl.play_tracks([3], 0)
        self.assertTrue(self.page.sync()["uri"].startswith("/media/3.aiff?e="), "never converted")
        self.pl._poll()
        self.assertEqual(self.pl.state()["track"]["title"], "Song 3")


if __name__ == "__main__":
    unittest.main()
