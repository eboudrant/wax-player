"""The server starts again while a browser, or another client that plays by itself, plays: its music goes on, when what it says is a place in its own
queue. Anything else, and it is told that nothing plays, as before."""

import json
import os
import tempfile
import threading
import time
import unittest
from pathlib import Path
from unittest import mock

from server import browser, config, database, history, player, renderers, streammagic
from server.upnp.device import AVT, MEDIA_RENDERER, Device, Service

CLIENT, OTHER = "client-0123456789", "client-9876543210"


class Room(Device):
    """Another device of the house."""

    def __init__(self):
        super().__init__("http://127.0.0.1:1/d", "uuid:room", "Room", "Maker", "", MEDIA_RENDERER, {AVT: Service(AVT, "", "")})
        self.transport, self.uri = "STOPPED", ""

    def call(self, service_type, action, **args):
        if action == "SetAVTransportURI":
            self.uri = args["CurrentURI"]
        if action in ("Play", "Pause", "Stop"):
            self.transport = {"Play": "PLAYING", "Pause": "PAUSED_PLAYBACK", "Stop": "STOPPED"}[action]
        if action == "GetTransportInfo":
            return {"CurrentTransportState": self.transport}
        if action == "GetPositionInfo":
            return {"TrackURI": self.uri, "RelTime": "0:00:40", "TrackDuration": "0:03:20"}
        return {}


class Client:
    """Plays what it is told, by the rules of shared/cases/play-here.json, and counts what is heard to break."""

    def __init__(self, client=CLIENT, tab="tab-1", says=True):
        self.client, self.tab, self.says = client, tab, says
        self.uri = self.next_uri = ""
        self.state, self.pos, self.cmd, self.load, self.seek = "STOPPED", 0.0, 0, -1, -1
        self.volume = 80
        self.breaks = 0  # a track loaded, a jump, or silence

    def report(self) -> dict:
        r = {"cmd": self.cmd, "uri": self.uri, "state": self.state, "position": self.pos, "duration": 200, "volume": self.volume}
        return {**r, "load": self.load, "seek": self.seek} if self.says else r

    def ends(self):
        """The track is over: on to the next one, if it has one."""
        if self.next_uri:
            self.uri, self.next_uri, self.pos = self.next_uri, "", 0.0
        else:
            self.state = "ENDED"

    def take(self, d: dict):
        if not d["active"]:
            self.breaks += self.state == "PLAYING"
            self.uri, self.state = "", "STOPPED"
            return
        if d["uri"] != self.uri or d["load"] != self.load:
            self.breaks += 1
            self.pos = 0.0
        elif d["seek"]["seq"] != self.seek:
            self.breaks += 1
            self.pos = d["seek"]["to"]
        if d["want"] != "PLAYING" and self.state == "PLAYING":
            self.breaks += 1
        self.cmd, self.uri, self.load, self.next_uri, self.seek = d["cmd"], d["uri"], d["load"], d["next_uri"], d["seek"]["seq"]
        self.state = d["want"] if d["uri"] else "STOPPED"


class GoesOnTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        saved = (renderers.SETTINGS_FILE, config.DATA_DIR, player.POLL_ZONES, player.player)
        self.addCleanup(self._back, saved)
        renderers.SETTINGS_FILE, config.DATA_DIR, player.POLL_ZONES, player.player = self.root / "settings.json", self.root, False, None
        self._forget()
        database.connect(self.root / "library.db", self.root / "user.db")
        c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (1, 'A\x1fa', 'Album', 'Artist', 'A')")
        for n in range(1, 6):
            c.execute(
                "INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)"
                " VALUES (?, ?, 'A', 0, 0, ?, 'Artist', 'Album', ?, 200, 1)",
                (n, f"A/0{n}.flac", f"Song {n}", n),
            )
        c.commit()

    def _back(self, saved):
        self._forget()
        renderers.SETTINGS_FILE, config.DATA_DIR, player.POLL_ZONES, player.player = saved

    @staticmethod
    def _forget():
        player._zones.clear()
        with renderers._lock:
            for udn in [u for u in renderers._devices if u.startswith("browser:")]:
                renderers._devices.pop(udn)
                renderers._seen_at.pop(udn, None)

    def sync(self, c: Client, claim=False, whose="") -> dict:
        """As the handler does it (server/handler.py _browser)."""
        pl = player.browser_zone(browser.udn_of(c.client, whose), bool(whose), whose)
        dev = browser.register(c.client, "Chrome on Mac", "", whose)
        if not claim:
            pl.goes_on(dev, c.tab, c.report())
        d = dev.sync(c.tab, c.report(), claim=claim)
        if not claim:
            pl.follow()
        c.take(d)
        return d

    def pl(self, c: Client, whose="") -> player.Player:
        return player.browser_zone(browser.udn_of(c.client, whose), bool(whose), whose)

    def plays(self, c: Client, tracks=(1, 2, 3), index=0, pos=70.0, whose="") -> player.Player:
        self.sync(c, claim=True, whose=whose)
        pl = self.pl(c, whose)
        pl.device = renderers.get(browser.udn_of(c.client, whose))
        pl.play_tracks(list(tracks), index)
        self.sync(c, whose=whose)
        for at in (1.0, pos):
            c.pos = at
            self.sync(c, whose=whose)
            pl._poll()
        self.sync(c, whose=whose)
        self.assertEqual((c.state, bool(c.next_uri)), ("PLAYING", index + 1 < len(tracks)))
        c.breaks = 0
        return pl

    def restart(self, away=5.0):
        """The server stops, and starts again `away` seconds later."""
        for pl in list(player._zones.values()):
            pl._save_queue()
        self._forget()
        c = database.conn()
        c.execute("UPDATE u.listens SET ended_at = ended_at - ?", (away,))
        for f in (self.root / "queues").glob("*.json"):
            os.utime(f, (time.time() - away,) * 2)
        c.commit()
        history.setup(c)

    # ── it goes on ──

    def test_in_the_middle_of_a_track_nothing_is_heard_and_the_listen_goes_on(self):
        c = Client()
        pl = self.plays(c)
        pl.seek(90)
        self.sync(c)
        c.breaks, c.pos = 0, 100.0
        self.sync(c)
        pl._poll()
        listens = database.query("SELECT id FROM u.listens")
        self.restart()
        c.pos = 112.0
        d = self.sync(c)
        self.assertEqual((c.breaks, c.state, d["volume"]), (0, "PLAYING", 80))
        self.assertTrue(d["next_uri"].startswith("/media/2.flac"), "the next one is in the first answer already")
        pl = self.pl(c)
        pl._poll()
        s = pl.state()
        self.assertEqual((s["playing"], s["position"], s["track"]["title"], s["queue_length"]), (True, 112, "Song 1", 3))
        self.assertEqual(database.query("SELECT id FROM u.listens"), listens, "one listen, not two")
        self.assertEqual(database.query("SELECT outcome FROM u.listens")[0]["outcome"], "playing")
        pl.pause()
        self.sync(c)
        self.assertEqual(c.state, "PAUSED_PLAYBACK", "a command reaches it")

    def test_the_next_track_began_by_itself_while_the_server_was_away(self):
        c = Client()
        self.plays(c)
        self.restart()
        c.ends()
        c.pos = 8.0
        d = self.sync(c)
        self.assertEqual((c.breaks, c.uri.split("?")[0], d["next_uri"].split("?")[0]), (0, "/media/2.flac", "/media/3.flac"))
        pl = self.pl(c)
        pl._poll()
        self.assertEqual((pl.index, pl.state()["track"]["title"], pl.state()["playing"]), (1, "Song 2", True))
        c.ends()  # and the joint after it
        self.sync(c)
        pl._poll()
        self.assertEqual((c.breaks, pl.index), (0, 2))

    def test_a_place_that_is_neither_the_saved_one_nor_the_next(self):
        c = Client()
        pl = self.plays(c, (1, 2, 3, 4, 5), 3)
        self.restart()
        f = pl.queue_file
        f.write_text(json.dumps({**json.loads(f.read_text()), "index": 0}))
        self.sync(c)
        pl = self.pl(c)
        for _ in range(3):
            pl._poll()
            self.sync(c)
        self.assertEqual((c.breaks, pl.index, pl.state()["track"]["title"]), (0, 3, "Song 4"))

    def test_paused_meanwhile_it_stays_paused_at_its_place(self):
        c = Client()
        self.plays(c)
        self.restart(away=9 * 3600)
        c.state = "PAUSED_PLAYBACK"
        self.sync(c)
        pl = self.pl(c)
        pl._poll()
        self.assertEqual((c.breaks, c.state, pl.state()["position"], pl.state()["playing"]), (0, "PAUSED_PLAYBACK", 70, False))
        pl.resume()
        self.sync(c)
        self.assertEqual((c.state, c.pos, c.breaks), ("PLAYING", 70, 0))

    def test_the_track_was_over_and_the_page_had_no_next_one(self):
        c = Client()
        self.plays(c)
        self.restart(away=60)
        c.next_uri = ""
        c.ends()
        d = self.sync(c)
        self.assertEqual((d["uri"].split("?")[0], d["want"]), ("/media/2.flac", "PLAYING"))
        self.assertEqual(self.pl(c).index, 1)

    def test_the_last_track_was_over(self):
        c = Client()
        self.plays(c, (1, 2), 1)
        self.restart(away=60)
        c.ends()
        self.assertEqual(self.sync(c)["uri"], "")

    def test_two_devices_go_on_each_with_its_own_queue(self):
        a, b = Client(), Client(OTHER)
        self.plays(a)
        self.plays(b, (4, 5), 0)
        self.restart()
        self.sync(b)
        self.sync(a)
        self.assertEqual((a.breaks, b.breaks), (0, 0))
        self.assertEqual([self.pl(c).state()["track"]["title"] for c in (a, b)], ["Song 1", "Song 4"])

    def test_after_an_hour_of_silence_the_device_is_made_anew_and_goes_on_the_same_way(self):
        c = Client()
        player.end_browser(self.plays(c))
        self.assertIsNone(renderers.get(browser.udn_of(CLIENT)))
        self.sync(c)
        self.assertEqual((c.breaks, c.state), (0, "PLAYING"))

    # ── the queue meanwhile ──

    def test_the_queue_was_changed_before_it_came_back(self):
        c = Client()
        self.plays(c)
        self.restart()
        pl = self.pl(c)
        pl.remove(1)
        self.assertTrue(self.sync(c)["next_uri"].startswith("/media/3.flac"), "the next one is the new queue's")
        self.assertEqual(c.breaks, 0)

    def test_its_track_was_taken_from_the_queue(self):
        c = Client()
        self.plays(c)
        self.restart()
        pl = self.pl(c)
        with pl.lock:
            pl._hand_over(stop=False)
        self.assertEqual((self.sync(c)["uri"], c.state), ("", "STOPPED"))

    def test_one_queue_for_all_is_on_another_device(self):  # and this one has its own
        c = Client()
        self.plays(c)
        self.restart()
        renderers.save_settings(renderer_udn="uuid:speaker", queue_mode="shared")
        self.sync(c)
        self.assertEqual((c.breaks, c.state), (0, "PLAYING"))

    # ── tabs ──

    def test_a_silent_tab_that_comes_first_makes_room_for_the_one_that_plays(self):
        c, silent = Client(), Client(tab="tab-2")
        self.plays(c)
        self.restart()
        self.sync(silent)
        self.sync(c)
        self.assertEqual((c.breaks, c.state), (0, "PLAYING"))
        self.assertFalse(self.sync(silent)["active"])
        both = Client(tab="tab-3")
        both.uri, both.state, both.load, both.seek, both.cmd = c.uri, "PLAYING", c.load, c.seek, c.cmd
        self.assertFalse(self.sync(both)["active"], "the first that says so has it")

    def test_the_volume_stays_that_of_the_tab_that_plays(self):
        c, silent = Client(), Client(tab="tab-2")
        c.volume, silent.volume = 20, 100
        self.plays(c)
        self.restart()
        self.sync(silent)
        self.assertEqual(self.sync(c)["volume"], 20)

    def test_a_tab_that_was_given_music_keeps_it(self):
        c, first = Client(), Client(tab="tab-2")
        self.plays(c)
        self.restart()
        self.sync(first, claim=True)
        pl = self.pl(c)
        pl.device = renderers.get(browser.udn_of(CLIENT))
        pl.play_tracks([4, 5], 0)
        self.sync(c)
        self.assertEqual((c.state, self.sync(first)["uri"].split("?")[0]), ("STOPPED", "/media/4.flac"))

    # ── not taken ──

    def test_only_the_very_address_that_the_server_gave(self):
        c = Client()
        self.plays(c)
        self.restart()
        right = c.uri
        entry = right.split("e=")[1]
        for uri in (
            f"http://192.0.2.5:80{right}",
            f"//192.0.2.5{right}",
            f"{right}&x=1",
            f"/x{right}",
            f"/media/1.mp3?e={entry}",
            f"/media/2.flac?e={entry}",
            "/media/1.flac?e=999999",
            "",
            None,
            7,
            [right],
        ):
            c.uri, c.state = uri, "PLAYING"
            self.assertEqual(self.sync(c)["uri"], "", uri)
            self.assertTrue(renderers.get(browser.udn_of(CLIENT)).untouched, uri)
            c.cmd = c.load = c.seek = 3
        c.uri, c.state = right, "PLAYING"
        self.assertEqual(self.sync(c)["uri"], right)

    def test_the_numbers_have_to_be_numbers(self):
        c = Client()
        self.plays(c)
        good = c.report()
        for key in ("cmd", "load", "seek"):
            for bad in (None, True, "3", 3.0, 3.5, -1, browser.COUNT_MOST + 1, 10**30, [3], float("nan")):
                self.assertIsNone(browser.counters({**good, key: bad}), (key, bad))
        self.assertIsNone(browser.counters({**good, "load": 0}))
        self.assertEqual(browser.counters({**good, "seek": 0}), (good["cmd"], good["load"], 0))

    def test_a_client_that_does_not_say_the_numbers_is_told_what_it_was_told_before(self):
        c = Client(says=False)
        self.plays(c)
        self.restart()
        d = self.sync(c)
        self.assertEqual((d["cmd"], d["uri"], d["load"], d["want"], d["seek"]["seq"], d["next_uri"]), (0, "", 0, "STOPPED", 0, ""))

    def test_another_person_has_another_queue(self):
        c = Client()
        self.plays(c, whose="kim@example.com")
        self.restart()
        for whose in ("lee@example.com", ""):
            copy = Client()
            copy.__dict__.update(c.__dict__)
            self.assertEqual(self.sync(copy, whose=whose)["uri"], "", whose)
        self.sync(c, whose="kim@example.com")
        self.assertEqual((c.breaks, c.state), (0, "PLAYING"))

    # ── nobody expects music ──

    def test_the_hour_of_the_sleep_timer_passed_while_the_server_was_away(self):
        for state in ("PLAYING", "ENDED"):
            with self.subTest(state):
                self._forget()
                c = Client()
                pl = self.plays(c)
                pl.sleep.at = time.time() - 600
                pl.version += 1
                self.restart(away=900)
                c.state = state
                self.sync(c)
                self.assertNotEqual(c.state, "PLAYING")
                if state == "PLAYING":
                    pl = self.pl(c)
                    pl._poll()
                    self.assertEqual((c.state, pl.state()["position"]), ("PAUSED_PLAYBACK", 70), "at its place")

    def test_the_hour_that_passed_is_known_until_the_music_goes_on(self):
        c = Client()
        pl = self.plays(c)
        pl.sleep.at = time.time() - 600
        pl.version += 1
        self.restart(away=900)
        self.pl(c).add([5])  # the queue is saved before the page is back
        self.restart()
        self.sync(c)
        self.assertEqual(c.state, "PAUSED_PLAYBACK")
        pl = self.pl(c)
        pl._poll()
        self.assertIsNone(pl.state()["sleep"], "no timer is shown")
        pl.resume()
        self.sync(c)
        pl._poll()
        self.sync(c)
        self.restart()  # and then it is over: once is enough
        c.breaks = 0
        self.sync(c)
        self.assertEqual((c.breaks, c.state), (0, "PLAYING"))

    def test_another_browser_of_the_same_name_starts_nothing_here(self):
        c, o = Client(), Client(OTHER)
        pl = self.plays(c, (1, 2, 3))
        self.plays(o, (1, 2, 3))
        pl._close_listen("stopped")
        self.restart(away=5)
        os.utime(self.pl(c).queue_file, (time.time() - 9 * 3600,) * 2)
        self._forget()
        c.state = "ENDED"
        self.assertEqual(self.sync(c)["uri"], "")

    def test_what_went_quiet_sounds_again_only_when_the_server_was_away_for_a_short_time(self):
        for state, away, then in (
            ("TRANSITIONING", 60, "PLAYING"),
            ("TRANSITIONING", 9 * 3600, "PAUSED_PLAYBACK"),
            ("ENDED", 60, "PLAYING"),
            ("ENDED", 9 * 3600, "STOPPED"),
            ("PLAYING", 9 * 3600, "PLAYING"),
        ):
            with self.subTest(f"{state} after {away} s"):
                self._forget()
                c = Client()
                self.plays(c)
                self.restart(away=away)
                c.state = state
                self.sync(c)
                self.assertEqual(c.state, then)

    def test_the_end_of_the_music_stays_the_end(self):
        """A page says "ENDED" for hours: that alone starts nothing."""
        for repeat in ("off", "one", "all"):
            for tracks in ((1, 2, 3), (1, 2), (1,)):
                with self.subTest(f"asleep after the track, repeat {repeat}, {len(tracks)} tracks"):
                    self._forget()
                    for f in (self.root / "queues").glob("*.json"):  # the one before had its own repeat
                        f.unlink()
                    c = Client()
                    pl = self.plays(c, tracks)
                    pl.repeat = repeat
                    pl.set_sleep(after="track")
                    c.pos = 199.0
                    self.sync(c)
                    pl._poll()
                    self.sync(c)
                    c.ends()
                    self.assertEqual(c.state, "ENDED")
                    self.sync(c)
                    pl._poll()
                    c.state = "ENDED"
                    self.restart(away=60)
                    self.sync(c)
                    self.assertEqual(c.state, "STOPPED")

    def test_a_track_that_is_over_and_of_which_nothing_is_written_down(self):
        """In incognito nobody can tell whether the music had ended before: silent, and the queue as it was."""
        c = Client()
        self.plays(c)
        database.conn().execute("DELETE FROM u.listens")
        self.restart(away=5)
        c.state = "ENDED"
        self.assertEqual(self.sync(c)["uri"], "")

    def test_a_track_added_after_the_end_waits_for_play(self):
        c = Client()
        pl = self.plays(c, (1, 2), 1, pos=199.0)
        c.ends()
        self.sync(c)
        pl._poll()
        self.assertTrue(pl.ended)
        pl.add([4])
        self.restart(away=60)
        c.state = "ENDED"
        self.assertEqual(self.sync(c)["uri"], "")
        self.assertTrue(self.pl(c).ended, "nothing is changed by a page that is not taken by its word")

    def test_music_in_another_browser_says_nothing_about_this_one(self):
        c, o = Client(), Client(OTHER)
        self.plays(c)
        self.plays(o, (4, 5), 0)
        self.restart(away=9 * 3600)
        c_db = database.conn()
        c_db.execute("UPDATE u.listens SET ended_at = ? WHERE title = 'Song 4'", (time.time(),))
        c_db.commit()
        c.state = "TRANSITIONING"
        self.sync(c)
        self.assertEqual(c.state, "PAUSED_PLAYBACK")

    def test_either_the_listen_or_the_queue_says_when_the_server_was_there(self):
        for listen, queue, then in ((60, 9000, "PLAYING"), (9000, 60, "PLAYING"), (9000, 9000, "PAUSED_PLAYBACK")):
            with self.subTest(f"{listen} {queue}"):
                self._forget()
                c = Client()
                self.plays(c)
                self.restart(away=listen)
                os.utime(next((self.root / "queues").glob("*.json")), (time.time() - queue,) * 2)
                c.state = "TRANSITIONING"
                self.sync(c)
                self.assertEqual(c.state, then)

    def test_what_is_told_to_be_quiet_is_told_so_as_a_command(self):
        c = Client()
        self.plays(c)
        self.restart(away=9 * 3600)
        c.state, had = "TRANSITIONING", c.cmd
        self.assertEqual(self.sync(c)["cmd"], had + 1)

    # ── what stays behind ──

    def test_a_command_that_was_quicker_counts(self):
        c = Client()
        self.plays(c)
        self.restart()
        pl = self.pl(c)
        dev = browser.register(CLIENT, "Chrome on Mac")
        saved, counters = (pl.index, pl.version), browser.counters

        def meanwhile(report):  # after the first look, before the word is taken
            dev.cmd += 1
            return counters(report)

        with mock.patch.object(browser, "counters", meanwhile):
            self.assertFalse(pl.goes_on(dev, c.tab, c.report()))
        self.assertEqual((pl.index, pl.version, dev.uri), (*saved, ""))
        c.ends()  # and with another place than the saved one
        browser.forget(dev.udn)
        dev = browser.register(CLIENT, "Chrome on Mac")
        with mock.patch.object(browser, "counters", meanwhile):
            self.assertFalse(pl.goes_on(dev, c.tab, c.report()))
        self.assertEqual((pl.index, pl.version), saved)

    def test_the_place_that_moved_is_saved_and_the_poll_looks_at_once(self):
        c = Client()
        self.plays(c)
        self.restart()
        c.ends()
        pl = self.pl(c)
        pl._wake.clear()
        before, told = pl.version, pl._told
        self.sync(c)
        self.assertGreater(pl.version, before)
        self.assertGreater(pl._told, told, "a poll that asked before is out of date")
        self.assertTrue(pl._wake.is_set())

    def test_the_end_that_was_is_over_when_a_page_plays_again(self):
        c = Client()
        pl = self.plays(c)
        pl.ended = pl.user_stopped = True
        self.restart()
        self.sync(c)
        pl = self.pl(c)
        self.assertEqual((pl.ended, pl.user_stopped), (False, False))

    def test_an_old_player_with_a_new_device_tells_the_next_track_again(self):
        c = Client()
        self.plays(c)
        browser.forget(browser.udn_of(CLIENT))
        self.assertTrue(self.sync(c)["next_uri"].startswith("/media/2.flac"))

    def test_a_number_beyond_all_numbers(self):
        c = Client()
        self.plays(c)
        self.restart()
        c.pos = 10**400
        self.sync(c)
        self.assertEqual((c.state, renderers.get(browser.udn_of(CLIENT)).position), ("PLAYING", 0.0))

    # ── both at once ──

    def test_a_sync_and_the_poll_at_the_same_time(self):
        c = Client()
        self.plays(c)
        for _ in range(30):
            self.restart()
            pl, stop = self.pl(c), threading.Event()
            pl.restore()

            def poll(pl=pl, stop=stop):
                while not stop.is_set():
                    pl.poll_once()

            threads = [threading.Thread(target=poll, daemon=True) for _ in range(2)]
            for t in threads:
                t.start()
            told = threading.Thread(target=self.sync, args=(c,), daemon=True)
            told.start()
            told.join(5)
            self.assertFalse(told.is_alive(), "each waits for the other")
            stop.set()
            for t in threads:
                t.join(5)
                self.assertFalse(t.is_alive())
            pl.poll_once()
            self.assertEqual((c.breaks, c.state, pl.state()["playing"]), (0, "PLAYING", True))

    def test_the_request_goes_the_same_way(self):
        """server/handler.py: a sync asks the player, choosing this browser does not."""
        from server import handler

        c = Client()
        self.plays(c)
        self.restart()
        h = mock.Mock(spec=handler.Handler)
        h._place.side_effect = lambda client: player.browser_zone(browser.udn_of(client))
        h._person.return_value, h._outside.return_value = "", False
        body = {"client": CLIENT, "tab": "tab-1", "name": "x", "report": c.report()}
        with mock.patch.object(player.Player, "goes_on") as asked:
            handler.Handler._browser(h, True, body)
            asked.assert_not_called()
        self._forget()
        self.assertEqual(handler.Handler._browser(h, False, body)["uri"], c.uri)

    def test_play_works_right_after_the_first_word(self):
        """Its player has its device with the answer to its first sync, not a moment later."""
        from server import handler

        h = mock.Mock(spec=handler.Handler)
        h._place.side_effect = lambda client: player.browser_zone(browser.udn_of(client))
        h._person.return_value, h._outside.return_value = "", False
        body = {"client": CLIENT, "tab": "tab-1", "name": "x", "report": {"cmd": 0, "uri": "", "state": "STOPPED"}}

        def is_there():
            self.assertEqual(handler.Handler._browser(h, False, body)["uri"], "")
            return self.pl(Client())

        is_there().play_tracks([1, 2])  # never seen before
        self.assertIn("/media/1.", handler.Handler._browser(h, False, body)["uri"])
        self.restart()
        is_there().resume()  # the server started again: its queue is there
        self.assertIn("/media/1.", handler.Handler._browser(h, False, body)["uri"])

    def test_a_browser_that_comes_back_goes_on_in_its_track(self):
        """Its page was closed and its device forgotten, while its player is still here and thinks that it plays."""
        self.plays(Client(), pos=70.0)
        browser.forget(browser.udn_of(CLIENT))
        c = Client()
        with mock.patch.object(player.Player, "_seek_once_playing") as to:
            self.sync(c)
            pl = self.pl(c)
            pl.resume()
            d = self.sync(c)
        self.assertEqual(("/media/1." in d["uri"], d["want"]), (True, "PLAYING"))
        to.assert_called_once_with(70.0)

    # ── the server was there all the time, the client was not ──

    def away(self, c: Client, seconds: float, bye=False) -> browser.BrowserDevice:
        """Nothing is heard of it for so long; the player has given it up when that was long enough."""
        dev = renderers.get(browser.udn_of(c.client))
        if bye:
            dev.bye(c.tab)
        else:
            dev.seen -= seconds
        dev.heard -= seconds
        pl = self.pl(c)
        played = pl.transport == "PLAYING"
        with mock.patch("builtins.print"):
            pl.poll_once()
            if seconds >= player.GONE_SECONDS:
                pl._silent_since = time.time() - seconds
                pl.poll_once()
                self.assertEqual(pl._vanished, played)
        return dev

    def test_opened_anew_it_stays_quiet_and_play_goes_on_from_there(self):
        for seconds, bye in ((300, False), (3000, False), (1800, True)):
            with self.subTest(seconds=seconds, bye=bye):
                pl = self.plays(Client(), index=1)
                self.away(Client(), seconds, bye)
                c = Client(tab="tab-2")
                d = self.sync(c)
                self.assertEqual((d["want"], d["position"], d["uri"].split(".")[0]), ("PAUSED_PLAYBACK", 70.0, "/media/2"))
                c.pos = d["position"]
                self.sync(c)
                pl.poll_once()
                s = pl.state()
                self.assertEqual((s["playing"], s["position"], s["track"]["title"], s["queue_length"]), (False, 70, "Song 2", 3))
                pl.resume()
                d = self.sync(c)
                self.assertEqual((d["want"], c.state, c.pos, c.uri.split(".")[0]), ("PLAYING", "PLAYING", 70.0, "/media/2"))
                self._forget()

    def test_a_command_right_after_it_is_here_again_counts(self):
        for command, title in ((lambda pl: pl.resume(), "Song 2"), (lambda pl: pl.play_tracks([4, 5], 0), "Song 4")):
            pl = self.plays(Client(), index=1)
            self.away(Client(), 300)
            c = Client()
            self.assertEqual(self.sync(c)["want"], "PAUSED_PLAYBACK")
            command(pl)  # no poll in between
            self.assertEqual(self.sync(c)["want"], "PLAYING")
            pl.poll_once()
            self.assertEqual((pl.state()["playing"], pl.state()["track"]["title"]), (True, title))
            self._forget()

    def test_loaded_again_at_once_or_silent_for_a_moment_it_goes_on(self):
        for seconds, bye in ((1, True), (60, False), (100, True)):
            self.plays(Client())
            self.away(Client(), seconds, bye)
            self.assertEqual(self.sync(Client())["want"], "PLAYING", (seconds, bye))
            self._forget()

    def test_one_that_played_on_is_not_cut(self):
        for state, seconds, following in (("PLAYING", 300, False), ("PLAYING", 3000, True), ("TRANSITIONING", 300, True), ("TRANSITIONING", 300, False)):
            with self.subTest(state=state, seconds=seconds, following=following):
                c = Client()
                pl = self.plays(c)
                if following:
                    c.ends()
                c.state, c.pos = state, 33.0
                self.away(c, seconds)
                d = self.sync(c)
                self.assertEqual((d["want"], c.breaks), ("PLAYING", 0))
                c.state = "PLAYING"
                self.sync(c)
                pl.poll_once()
                self.assertEqual((pl.state()["playing"], pl.state()["track"]["title"]), (True, "Song 2" if following else "Song 1"))
                self._forget()

    def test_what_has_gone_quiet_stays_quiet(self):
        for state, seconds in (("PAUSED_PLAYBACK", 300), ("TRANSITIONING", 700), ("STOPPED", 300)):
            c = Client()
            self.plays(c)
            c.state, c.pos = state, 0.0 if state == "STOPPED" else 95.0
            self.away(c, seconds)
            d = self.sync(c)
            self.assertEqual((d["want"], d["position"]), ("PAUSED_PLAYBACK", 70.0 if state == "STOPPED" else 95.0), state)
            self._forget()

    def test_told_something_while_it_was_away_it_plays_on(self):
        def moved(c, pl):
            c.state = "TRANSITIONING"
            pl.set_volume(30)

        for name, before, told, at, uri in (
            ("the volume", 30, lambda c, pl: pl.set_volume(30), 95.0, "/media/1"),
            ("the volume, and it waits for data", 30, moved, 95.0, "/media/1"),
            ("another place", 30, lambda c, pl: pl.seek(20), 20.0, "/media/1"),
            ("another album", 125, lambda c, pl: pl.play_tracks([4, 5], 0), 0.0, "/media/4"),
        ):
            with self.subTest(name):
                c = Client()
                pl = self.plays(c)
                dev = renderers.get(browser.udn_of(c.client))
                told(c, pl)
                c.pos = 95.0
                dev.seen -= before + 100
                dev.heard -= before + 100
                d = self.sync(c)
                self.assertEqual((d["want"], c.state, c.uri.split(".")[0]), ("PLAYING", "PLAYING", uri))
                self.assertEqual(c.pos, at)
                self._forget()

    def test_a_play_it_was_given_while_silent_counts(self):
        """Paused and silent for 100 seconds, then Play, and it comes back half a minute later."""
        for command, title in ((lambda pl: pl.resume(), "Song 1"), (lambda pl: pl.play_tracks([4, 5], 0), "Song 4")):
            c = Client()
            pl = self.plays(c)
            pl.pause()
            self.sync(c)
            dev = renderers.get(browser.udn_of(c.client))
            dev.seen -= 100
            dev.heard -= 100
            command(pl)
            dev.seen -= 30
            dev.heard -= 30
            self.assertEqual(self.sync(c)["want"], "PLAYING", title)
            self.sync(c)
            pl.poll_once()
            self.assertEqual((pl.state()["playing"], pl.state()["track"]["title"]), (True, title))
            self._forget()

    def test_chosen_as_the_device_right_after_the_silence(self):
        for state, want in (("PLAYING", "PLAYING"), ("STOPPED", "PAUSED_PLAYBACK")):
            c = Client()
            self.plays(c)
            dev = self.away(c, 300)
            c.state = state
            c.uri = c.uri if state == "PLAYING" else ""
            dev.sync(c.tab, {}, claim=True)  # it sends no report with it
            self.assertEqual(self.sync(c)["want"], want)
            self._forget()

    def test_chosen_while_a_room_plays_the_music_comes_here(self):
        """Not its own old music, which nobody asked for, and not silence."""
        for bye in (True, False):
            with self.subTest(bye=bye), mock.patch.dict(streammagic._known, {"uuid:room": False}):
                pl = self.plays(Client())
                dev = self.away(Client(), 300, bye)
                room, there = Room(), player.zone("uuid:room")
                with renderers._lock:
                    renderers._devices["uuid:room"] = room
                there.device = room
                ours = mock.patch.object(player.Player, "_is_our_host", lambda s, u: True)
                with ours, mock.patch.object(player.Player, "_base_url", lambda s: "" if browser.is_browser(s.device) else "http://127.0.0.1:8780"):
                    there.play_tracks([4, 5], 0)
                    there.poll_once()
                    c = Client(tab="tab-2")
                    dev.sync(c.tab, {}, claim=True)
                    player.choose(c.client, there, dev.udn)
                    d = self.sync(c)
                    self.assertEqual((d["want"], d["uri"].split(".")[0], room.transport), ("PLAYING", "/media/4", "STOPPED"))
                    self.assertEqual([e.track for e in pl.queue], [4, 5])
                with renderers._lock:
                    renderers._devices.pop("uuid:room")
                self._forget()

    def test_a_goodbye_is_over_with_the_next_report(self):
        c = Client()
        self.plays(c)
        renderers.get(browser.udn_of(c.client)).bye(c.tab)
        self.assertEqual(self.sync(c)["want"], "PLAYING")
        c.state = "TRANSITIONING"
        self.away(c, 300)
        self.assertEqual((self.sync(c)["want"], c.breaks), ("PLAYING", 0))

    def test_after_a_goodbye_only_what_sounds_goes_on(self):
        """A client that went on somewhere else and comes back with its music, and a page that the browser kept and shows again."""
        for state, want in (("PLAYING", "PLAYING"), ("TRANSITIONING", "PAUSED_PLAYBACK"), ("ENDED", "PAUSED_PLAYBACK")):
            c = Client()
            self.plays(c)
            self.away(c, 300, bye=True)
            c.state = state
            self.assertEqual((self.sync(c)["want"], c.breaks), (want, 0), state)
            self._forget()

    def test_its_track_was_over_before_it_heard_of_a_command(self):
        for volume, want in ((None, "STOPPED"), (30, "PAUSED_PLAYBACK")):
            c = Client()
            pl = self.plays(c)
            if volume:
                pl.set_volume(volume)
            c.next_uri = ""
            c.ends()
            self.away(c, 300)
            self.assertEqual(self.sync(c)["want"], want)
            self._forget()

    def test_a_report_about_no_track_of_its_own_is_not_playing_on(self):
        for state, uri in (("PLAYING", ""), ("TRANSITIONING", "/media/9.flac?e=x")):
            c = Client()
            self.plays(c)
            c.state, c.uri = state, uri
            self.away(c, 300)
            self.assertEqual(self.sync(c)["want"], "PAUSED_PLAYBACK", state)
            self._forget()

    def test_the_pause_is_a_command_of_its_own(self):
        """What the page reports before it has heard of it does not count."""
        c = Client()
        self.plays(c)
        c.state = "PAUSED_PLAYBACK"
        dev = self.away(c, 300)
        cmd, late = dev.cmd, {**c.report(), "state": "PLAYING"}
        self.assertEqual(dev.sync(c.tab, c.report())["cmd"], cmd + 1)
        self.assertEqual((dev.sync(c.tab, late)["want"], dev.transport), ("PAUSED_PLAYBACK", "PAUSED_PLAYBACK"))

    def test_play_was_pressed_there_while_the_server_was_away(self):
        c = Client()
        pl = self.plays(c)
        pl.pause()
        self.sync(c)
        c.state = "PLAYING"
        dev = self.away(c, 300)
        cmd = dev.cmd
        d = dev.sync(c.tab, c.report())
        self.assertEqual((d["want"], d["cmd"]), ("PAUSED_PLAYBACK", cmd), "as before: its own command follows")
        self.assertEqual(dev.transport, "PLAYING")


if __name__ == "__main__":
    unittest.main()
