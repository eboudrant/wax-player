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
from server.upnp.device import Device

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


class DeviceAloneTest(unittest.TestCase):
    """BrowserDevice without a player: what a report and a command do to it. The time is ours."""

    def setUp(self):
        self.now = 10_000.0
        self.said = []
        for p in (
            mock.patch.object(browser.time, "time", lambda: self.now),
            mock.patch("builtins.print", self.said.append),
            mock.patch.object(renderers, "_devices", {}),
            mock.patch.object(renderers, "_seen_at", {}),
            mock.patch.dict(browser.streammagic._known, {}),
        ):
            p.start()
            self.addCleanup(p.stop)
        self.dev = browser.register("alone-0123456789", "Firefox")

    def sync(self, tab="tab-1", claim=False, **report):
        report.setdefault("cmd", self.dev.cmd)
        report.setdefault("uri", self.dev.uri)
        return self.dev.sync(tab, report, claim=claim)

    def call(self, action, service=browser.AVT, **args):
        return self.dev.call(service, action, **args)

    def playing(self):
        self.sync(state="STOPPED")
        self.call("SetAVTransportURI", CurrentURI="/media/1.flac")
        self.call("Play")
        self.sync(state="PLAYING", position=10)

    def test_a_silence_is_written_down_once_and_why(self):
        self.sync()
        self.now += browser.STALE
        for _ in range(3):
            with self.assertRaisesRegex(player.UpnpError, "is Wax Player still open in that browser"):
                self.call("Play")
        self.sync()
        self.dev.bye("tab-1")
        with self.assertRaises(player.UpnpError):
            self.call("Play")
        self.assertEqual(
            self.said,
            [f"  Firefox: no sync for {browser.STALE:.0f} s (it was no_media_present): taken as closed",
             "  Firefox: its page closed (it was no_media_present): taken as closed"],
        )  # fmt: skip

    def test_the_commands_and_what_they_leave(self):
        self.playing()
        cmd = self.dev.cmd
        self.call("SetNextAVTransportURI", NextURI="/media/2.flac")
        self.assertEqual((self.dev.cmd, self.dev.next_uri), (cmd, "/media/2.flac"), "no command for the page")
        self.call("Play")
        self.assertEqual(self.dev.transport, "PLAYING", "it already plays")
        self.assertEqual(self.call("GetTransportInfo"), {"CurrentTransportState": "PLAYING"})
        self.assertEqual(self.call("GetPositionInfo")["RelTime"], "0:00:10")
        self.call("Stop")
        self.assertEqual((self.dev.want, self.dev.transport, self.dev.position), ("STOPPED", "STOPPED", 0.0))
        self.assertEqual(self.call("GetVolume", browser.RC), {"CurrentVolume": ""})
        self.call("SetVolume", browser.RC, DesiredVolume=130)
        self.assertEqual(self.call("GetVolume", browser.RC), {"CurrentVolume": "100"})
        self.call("SetVolume", browser.RC, DesiredVolume=-1)
        self.assertEqual(self.dev.volume, 0)
        cmd = self.dev.cmd
        with self.assertRaisesRegex(player.UpnpError, "Next is not supported in that browser"):
            self.call("Next")
        self.assertEqual(self.dev.cmd, cmd)

    def test_told_to_be_quiet(self):
        self.playing()
        cmd = self.dev.cmd
        self.dev.be_quiet()
        self.assertEqual(self.sync()["want"], "PAUSED_PLAYBACK")
        self.assertEqual(self.dev.cmd, cmd + 1)

    def test_what_a_report_may_say(self):
        self.playing()
        for report, kept in (
            ({"position": -5, "duration": "x", "state": "DANCING"}, (0.0, 0.0, "PLAYING")),
            ({"position": float("inf"), "duration": float("nan"), "state": ""}, (0.0, 0.0, "PLAYING")),
            ({"position": 10**999, "duration": None}, (0.0, 0.0, "PLAYING")),
            ({"position": "7", "duration": 20, "state": "PAUSED_PLAYBACK", "error": "x" * 300}, (7.0, 20.0, "PAUSED_PLAYBACK")),
        ):
            with self.subTest(report=report):
                self.sync(**report)
                self.assertEqual((self.dev.position, self.dev.duration, self.dev.transport), kept)
        self.assertEqual(len(self.dev.error), 200)
        self.sync(uri="/media/9.flac", position=99)
        self.assertEqual(self.dev.position, 7.0, "about a track it was told to leave")

    def test_the_volume_of_the_page_counts_until_one_is_set(self):
        self.playing()
        self.sync(volume=140)
        self.assertEqual(self.dev.volume, 100)
        self.sync(volume=3)
        self.assertEqual(self.dev.volume, 100)

    def test_opened_again_after_a_while_it_is_paused(self):
        for report, kept in (
            ({"state": "STOPPED", "uri": ""}, 10.0),  # reloaded: it has nothing, and its place stays
            ({"state": "PAUSED_PLAYBACK", "position": 12}, 12.0),
        ):
            with self.subTest(report=report):
                self.playing()
                cmd = self.dev.cmd
                self.now += browser.STALE
                d = self.sync(**report)
                self.assertEqual((d["want"], d["cmd"], d["position"]), ("PAUSED_PLAYBACK", cmd + 1, kept))

    def test_one_that_played_on_goes_on(self):
        for name, report, away, goes_on in (
            ("sounds", {"state": "PLAYING"}, 5000, True),
            ("sounds, nothing named", {"state": "PLAYING", "uri": ""}, 200, False),
            ("loading, not long away", {"state": "TRANSITIONING"}, browser.AWAY_SHORT, True),
            ("loading, long away", {"state": "TRANSITIONING"}, browser.AWAY_SHORT + 1, False),
            ("its track ended", {"state": "ENDED"}, 200, True),
            ("ended before a command", {"state": "ENDED", "cmd": 0}, 200, False),
            ("another track", {"state": "TRANSITIONING", "uri": "/media/9.flac"}, 200, False),
            ("paused", {"state": "PAUSED_PLAYBACK"}, 200, False),
        ):
            with self.subTest(name):
                self.playing()
                self.now += away
                self.assertEqual(self.sync(**report)["want"] != "PAUSED_PLAYBACK", goes_on)

    def test_a_page_that_said_goodbye_does_not_start_by_itself(self):
        self.playing()
        self.dev.bye("tab-1")
        self.now += browser.STALE
        self.assertEqual(self.sync(state="TRANSITIONING")["want"], "PAUSED_PLAYBACK")
        self.assertFalse(self.dev.closed, "it reported again")

    def test_chosen_again_after_a_while_it_is_not_taken_for_busy(self):
        self.playing()
        self.now += browser.STALE
        d = self.sync(claim=True, state="STOPPED")
        self.assertEqual((d["want"], self.dev.transport), ("PLAYING", "PAUSED_PLAYBACK"))

    def test_a_page_is_taken_by_its_word_only_when_nothing_was_told(self):
        report = {"cmd": 4, "load": 2, "seek": 0, "position": 30, "duration": 100, "state": "PLAYING", "volume": 120}
        self.assertTrue(self.dev.untouched)
        self.assertTrue(self.dev.take_word("tab-9", report, "/media/3.flac", True))
        self.assertEqual((self.dev.tab, self.dev.uri, self.dev.cmd, self.dev.load), ("tab-9", "/media/3.flac", 4, 2))
        self.assertEqual((self.dev.want, self.dev.transport, self.dev.position, self.dev.volume), ("PLAYING", "PLAYING", 30.0, 100))
        self.assertFalse(self.dev.take_word("tab-8", report, "/media/4.flac", True))
        self.assertEqual(self.dev.uri, "/media/3.flac")

    def test_anything_told_counts(self):
        for name, value in (("cmd", 1), ("load", 1), ("uri", "/media/1.flac"), ("next_uri", "/media/2.flac")):
            with self.subTest(name):
                dev = browser.BrowserDevice("told-0123456789", "x")
                setattr(dev, name, value)
                self.assertFalse(dev.untouched)
                self.assertFalse(dev.take_word("t", {"cmd": 4, "load": 1, "seek": 0, "state": "PLAYING"}, "/media/3.flac", True))
                self.assertEqual(dev.tab, "")

    def test_one_that_does_not_play_is_told_to_be_quiet(self):
        for state, cmd in (("PAUSED_PLAYBACK", 4), ("TRANSITIONING", 5)):
            with self.subTest(state=state):
                dev = browser.BrowserDevice("word-0123456789", "x")
                self.assertTrue(dev.take_word("t", {"cmd": 4, "load": 1, "seek": 0, "state": state}, "/media/1.flac", False))
                self.assertEqual((dev.want, dev.transport, dev.cmd, dev.volume), ("PAUSED_PLAYBACK", "PAUSED_PLAYBACK", cmd, None))

    def test_the_numbers_a_page_holds(self):
        held = {"cmd": 1, "load": 1, "seek": 0}
        self.assertEqual(browser.counters(held), (1, 1, 0))
        for bad in ({"cmd": 0}, {"load": 0}, {"seek": -1}, {"cmd": True}, {"load": 1.0}, {"seek": "0"}, {"cmd": browser.COUNT_MOST + 1}):
            self.assertIsNone(browser.counters({**held, **bad}), bad)
        self.assertIsNone(browser.counters({"cmd": 1, "load": 1}))

    def test_names_and_outside_devices(self):
        self.assertEqual(browser._clean_name("  a \n\t b " + "\ud800" + "x" * 80), ("a b " + "x" * 80)[:60])
        self.assertEqual(browser._clean_name(None), "Web browser")
        udn = browser.udn_of("alone-0123456789", "somebody")
        self.assertTrue(browser.is_outside(udn))
        self.assertFalse(browser.is_outside(self.dev.udn))
        self.assertFalse(browser.is_outside(None))
        self.assertEqual(self.dev.to_json()["udn"], self.dev.udn)
        self.assertTrue(browser.is_browser(self.dev))
        self.assertFalse(browser.is_browser(None))

    def test_browsers_long_gone_leave_the_list(self):
        other = Device("http://x/d.xml", "uuid:amp", "Amp", "", "", "", {})
        renderers._devices["uuid:amp"] = other
        browser.forget("uuid:amp")
        self.assertIn("uuid:amp", renderers._devices, "only a browser is forgotten so")
        self.now += browser.FORGET + 1
        new = browser.register("newer-0123456789", "Safari")
        self.assertEqual(set(renderers._devices), {"uuid:amp", new.udn})
        browser.forget(new.udn)
        self.assertEqual(set(renderers._devices), {"uuid:amp"})
        with self.assertRaisesRegex(ValueError, "bad browser id"):
            browser.register(None, "x")


if __name__ == "__main__":
    unittest.main()
