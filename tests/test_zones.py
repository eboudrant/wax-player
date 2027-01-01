"""One player per device (zones): each page chooses its device, a browser plays only for itself, music that plays
goes along to the device chosen next, and the "shared" mode keeps one queue for every page, on a device of the house."""

import http.server
import json
import tempfile
import threading
import time
import unittest
import urllib.request
from pathlib import Path
from unittest import mock

from test_player_logic import ScriptedRenderer

from server import browser, config, database, player, renderers, streammagic
from server.handler import Handler

MAC, PHONE = "mac-browser-0001", "phone-browser-0002"


class Zones(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        root = Path(self.tmp.name)
        self.saved = (renderers.SETTINGS_FILE, player.POLL_SECONDS, config.DATA_DIR, config.PUBLIC_HOST, player.POLL_ZONES)
        renderers.SETTINGS_FILE, player.POLL_SECONDS, config.DATA_DIR, config.PUBLIC_HOST = root / "settings.json", 3600, root, "127.0.0.1"
        player.POLL_ZONES = False
        database.connect(root / "library.db", root / "user.db")
        c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (1, 'A\x1fa', 'Album', 'Artist', 'A')")
        for n in (1, 2, 3):
            c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)"
                      " VALUES (?, ?, 'A', 0, 0, ?, 'Artist', 'Album', ?, 200, 1)", (n, f"A/0{n}.flac", f"Song {n}", n))  # fmt: skip
        c.commit()
        self.evo = ScriptedRenderer(udn="uuid:evo")
        streammagic._known[self.evo.udn] = False
        player._action_cache[self.evo.udn] = {"SetAVTransportURI", "Play"}
        with renderers._lock:
            renderers._devices[self.evo.udn] = self.evo
        self.mac = self._browser(MAC, "Chrome on Mac")
        self.phone = self._browser(PHONE, "Safari on iPhone")

    def tearDown(self):
        with renderers._lock:
            for udn in (self.evo.udn, browser.udn_of(MAC), browser.udn_of(PHONE)):
                renderers._devices.pop(udn, None)
        player._zones.clear()
        player._chosen.clear()
        renderers.SETTINGS_FILE, player.POLL_SECONDS, config.DATA_DIR, config.PUBLIC_HOST, player.POLL_ZONES = self.saved
        self.tmp.cleanup()

    def _browser(self, client, name):
        dev = browser.register(client, name)
        dev.sync("tab", {}, claim=True)
        return dev

    def _room(self, udn, name):
        dev = ScriptedRenderer(udn=udn, host="10.0.0.21")
        dev.name = name
        streammagic._known[udn] = False
        player._action_cache[udn] = {"SetAVTransportURI", "Play"}
        with renderers._lock:
            renderers._devices[udn] = dev
        self.addCleanup(renderers._devices.pop, udn, None)
        return dev


class ZonesTest(Zones):
    def test_each_browser_plays_for_itself(self):
        mac = player.zone_for(MAC, browser.udn_of(MAC))
        player.choose(MAC, mac, browser.udn_of(MAC))
        mac.play_tracks([1, 2], 0)
        self.assertEqual(player.zone_for(PHONE, browser.udn_of(MAC)).zone_udn(), "", "another browser cannot use it")
        phone = player.zone_for(PHONE, browser.udn_of(PHONE))
        player.choose(PHONE, phone, browser.udn_of(PHONE))
        phone.play_tracks([3], 0)
        self.assertEqual((mac.state()["track"]["title"], phone.state()["track"]["title"]), ("Song 1", "Song 3"), "two queues")
        self.assertEqual(self.mac.want, "PLAYING")
        with self.assertRaises(player.UpnpError):
            player.choose(PHONE, phone, browser.udn_of(MAC))
        listed = [r["udn"] for r in renderers.status(phone.zone_udn(), browser.udn_of(PHONE))["renderers"]]
        self.assertIn(browser.udn_of(PHONE), listed)
        self.assertIn(self.evo.udn, listed)
        self.assertNotIn(browser.udn_of(MAC), listed, "the other browser is not listed")

    def test_music_that_plays_goes_along(self):
        mac = player.zone(browser.udn_of(MAC))
        player.choose(MAC, mac, browser.udn_of(MAC))
        mac.play_tracks([1, 2, 3], 1)
        self.mac.sync("tab", {"cmd": self.mac.cmd, "uri": self.mac.uri, "state": "PLAYING", "position": 42, "duration": 200})
        mac._poll()
        s = player.choose(MAC, mac, self.evo.udn)
        self.assertEqual((s["zone"], s["track"]["title"], s["queue_length"]), (self.evo.udn, "Song 2", 3))
        self.assertEqual(self.evo.transport, "PLAYING")
        self.assertEqual(self.mac.want, "STOPPED", "the browser went quiet")
        self.assertEqual(mac.state()["queue_length"], 0)
        self.assertEqual(player.default_udn(PHONE), self.evo.udn, "a new page starts on the last network device")

    def test_a_tap_put_right_at_once_takes_the_music_along(self):
        """The page still names the device it was on: its queue has gone to the one of the first tap."""
        room = self._room("uuid:room", "Kitchen")
        mac = player.zone(browser.udn_of(MAC))
        player.choose(MAC, mac, browser.udn_of(MAC))
        mac.play_tracks([1, 2, 3], 1)
        self.mac.sync("tab", {"cmd": self.mac.cmd, "uri": self.mac.uri, "state": "PLAYING", "position": 42, "duration": 200})
        mac._poll()
        player.choose(MAC, mac, self.evo.udn)
        s = player.choose(MAC, mac, room.udn)
        self.assertEqual((s["zone"], s["track"]["title"], s["queue_length"]), (room.udn, "Song 2", 3))
        self.assertEqual((room.transport, self.evo.transport), ("PLAYING", "STOPPED"))

    def test_a_tap_put_right_at_once_leaves_the_music_of_others(self):
        """Nothing went along with the first tap: what plays there is somebody else's, and stays."""
        room, evo = self._room("uuid:room", "Kitchen"), player.zone(self.evo.udn)
        evo.device = self.evo
        for to in (room.udn, browser.udn_of(MAC)):
            with self.subTest(to=to):
                mac = player.zone(browser.udn_of(MAC))
                player.choose(MAC, mac, browser.udn_of(MAC))
                evo.play_tracks([3], 0)  # in the living room
                player.choose(MAC, mac, self.evo.udn)
                s = player.choose(MAC, mac, to)
                self.assertEqual((s["zone"], s["queue_length"]), (to, 0))
                self.assertEqual((self.evo.transport, [e.track for e in evo.queue]), ("PLAYING", [3]))

    def test_an_album_begun_there_while_the_music_was_on_its_way_stays(self):
        mac = player.zone(browser.udn_of(MAC))
        player.choose(MAC, mac, browser.udn_of(MAC))
        mac.play_tracks([1, 2], 0)
        self.mac.sync("tab", {"cmd": self.mac.cmd, "uri": self.mac.uri, "state": "PLAYING", "position": 10, "duration": 200})
        mac._poll()
        evo, real = player.zone(self.evo.udn), mac._hand_over

        def hand_over(*args, **more):
            moved = real(*args, **more)
            evo.device = self.evo
            evo.play_tracks([3], 0)  # somebody else, in the living room
            return moved

        with mock.patch.object(mac, "_hand_over", hand_over):
            s = player.choose(MAC, mac, self.evo.udn)
        self.assertEqual((s["track"]["title"], [e.track for e in evo.queue]), ("Song 3", [3]))
        self.assertEqual(([e.track for e in mac.queue], self.mac.want), ([1, 2], "PLAYING"), "the music that was on its way goes on where it was")

    def test_a_choice_waits_for_one_that_leaves_the_same_device_and_for_no_other(self):
        mac, phone = player.zone(browser.udn_of(MAC)), player.zone(browser.udn_of(PHONE))
        mac.leaving.acquire()  # a choice from there waits for a silent device
        done = []
        same = threading.Thread(target=lambda: done.append(player.choose(MAC, mac, self.evo.udn)["zone"]))
        same.start()
        player.choose(PHONE, phone, browser.udn_of(PHONE))  # another room: at once
        same.join(0.2)
        self.assertEqual(done, [])
        mac.leaving.release()
        same.join(10)
        self.assertEqual(done, [self.evo.udn])

    def test_a_device_that_plays_keeps_its_music(self):
        evo = player.zone(self.evo.udn)
        player.choose(PHONE, evo, self.evo.udn)
        evo.play_tracks([3], 0)
        evo._poll()
        mac = player.zone(browser.udn_of(MAC))
        player.choose(MAC, player.zone(""), browser.udn_of(MAC))
        mac.play_tracks([1, 2], 0)
        self.mac.sync("tab", {"cmd": self.mac.cmd, "uri": self.mac.uri, "state": "PLAYING", "position": 10, "duration": 200})
        mac._poll()
        s = player.choose(MAC, mac, self.evo.udn)
        self.assertEqual(s["track"]["title"], "Song 3", "the Evo goes on with its own music")
        self.assertEqual(mac.state()["track"]["title"], "Song 1", "and the browser's music stays there")

    def test_a_paused_queue_stays_where_it_is(self):
        mac = player.zone(browser.udn_of(MAC))
        player.choose(MAC, mac, browser.udn_of(MAC))
        mac.play_tracks([1], 0)
        mac.pause()
        s = player.choose(MAC, mac, self.evo.udn)
        self.assertEqual(s["queue_length"], 0)
        self.assertEqual(mac.state()["queue_length"], 1)

    def test_shared_mode_is_one_queue_for_every_page(self):
        kitchen = self._room("uuid:kitchen", "Kitchen")
        player.set_queue_mode("shared")
        player.choose(PHONE, player.zone_for(PHONE, ""), self.evo.udn)
        evo = player.zone_for(PHONE, "uuid:kitchen")
        self.assertIs(evo, player.zone(self.evo.udn), "the page's own choice among the devices of the house does not count")
        evo.play_tracks([1, 2], 0)
        self.evo.transport = "PAUSED_PLAYBACK"
        evo._poll()
        s = player.choose(MAC, player.zone_for(MAC, ""), kitchen.udn)
        self.assertEqual((s["zone"], s["queue_length"], s["transport"]), (kitchen.udn, 2, "STOPPED"), "paused, moved")
        self.assertIs(player.zone_for(PHONE, ""), player.zone(kitchen.udn), "every page follows")
        with self.assertRaises(ValueError):
            player.set_queue_mode("other")

    # one queue for all, and a device that has given it away plays on by its own remote with what it still had

    def _given_away(self):
        """The queue was on the network device, 0:42 into its first track, and went to another one, where it waits."""
        player.set_queue_mode("shared")
        player.choose(PHONE, player.zone_for(PHONE, ""), self.evo.udn)
        evo = player.zone(self.evo.udn)
        evo.play_tracks([1, 2, 3], 0)
        self.had = [evo._item(i)[0] for i in range(3)]
        self.evo.rel, self.evo.transport = 42, "PAUSED_PLAYBACK"
        evo._poll()
        self.kitchen = self._room("uuid:kitchen", "Kitchen")
        player.choose(PHONE, player.zone_for(PHONE, ""), self.kitchen.udn)
        evo._poll()
        self.evo.calls.clear()
        return evo, player.zone(self.kitchen.udn)

    def _remote(self, evo, url, rel, polls=3):
        self.evo.transport, self.evo.uri, self.evo.rel = "PLAYING", url, rel
        for _ in range(polls):
            evo._poll()

    def _changes(self):
        return [c for c in self.evo.calls if not c.startswith("Get")]

    def test_the_queue_goes_to_the_device_that_plays_it(self):
        evo, kitchen = self._given_away()
        self.assertEqual(player.zone_for(MAC, "").state()["zone"], self.kitchen.udn)
        with mock.patch.object(player, "BY_HAND", 0):
            self._remote(evo, self.had[0], 43)
        s = player.zone_for(MAC, "").state()
        self.assertEqual((s["zone"], s["transport"], s["queue_length"], s["index"], s["position"]), (self.evo.udn, "PLAYING", 3, 0, 43))
        self.assertEqual((s["external"], s["track"]["title"], kitchen.state()["queue_length"]), (False, "Song 1", 0))
        self.assertEqual(self._changes(), [], "nothing is played anew")
        self._remote(evo, self.had[1], 3)
        self.assertEqual(player.zone_for(MAC, "").state()["track"]["title"], "Song 2")

    def test_it_goes_there_at_the_track_that_plays_and_from_a_device_that_is_gone(self):
        evo, kitchen = self._given_away()
        kitchen.device = None
        with mock.patch.object(player, "BY_HAND", 0):
            self._remote(evo, self.had[2], 5)
        self.assertEqual(player.zone_for(MAC, "").state()["track"]["title"], "Song 3")

    def test_the_queue_stays_where_it_plays(self):
        evo, kitchen = self._given_away()
        with mock.patch.object(player, "BY_HAND", 0):
            kitchen.transport, kitchen.connected = "PLAYING", True
            self._remote(evo, self.had[0], 43)
            self.assertEqual(len(kitchen.queue), 3)
            kitchen.transport = "PAUSED_PLAYBACK"
            self._remote(evo, self.had[0], 44)
            self.assertEqual(len(kitchen.queue), 3, "a pause in the kitchen is no wish to hear the other room")
            self.evo.transport = "PAUSED_PLAYBACK"
            evo._poll()
            self._remote(evo, self.had[0], 44)
            self.assertEqual((len(kitchen.queue), self.kitchen.transport), (0, "STOPPED"), "Play was pressed there")

    def test_a_device_that_vanished_while_it_played_is_waited_for(self):
        evo, kitchen = self._given_away()
        kitchen.transport = "PLAYING"
        with mock.patch.object(player, "BY_HAND", 0):
            for connected in (True, False):  # it is not missed at once
                kitchen.connected = connected
                self._remote(evo, self.had[0], 43)
                self.assertEqual(len(kitchen.queue), 3)
            with kitchen.lock:
                kitchen._gone()
            self._remote(evo, self.had[0], 160)
        self.assertEqual(len(evo.queue), 3)

    def test_a_device_not_asked_yet_after_a_start_may_play(self):
        evo, _ = self._given_away()
        other = player.zone(self._room("uuid:bath", "Bath").udn)
        player.choose(PHONE, player.zone_for(PHONE, ""), "uuid:bath")
        other.looked = False
        with mock.patch.object(player, "BY_HAND", 0), mock.patch.object(player, "_began", time.monotonic()):
            self._remote(evo, self.had[0], 43)
            self.assertEqual(len(other.queue), 3)
            other.looked = True
            self._remote(evo, self.had[0], 43)
        self.assertEqual(len(evo.queue), 3)

    def test_a_button_for_the_chosen_one_counts(self):
        evo, kitchen = self._given_away()
        self._remote(evo, self.had[0], 43)
        time.sleep(0.15)
        kitchen._new_command()
        with mock.patch.object(player, "BY_HAND", 0.1):
            evo._poll()
            self.assertEqual(len(kitchen.queue), 3, "counted anew")
            time.sleep(0.15)
            evo._poll()
        self.assertEqual(len(evo.queue), 3)

    def test_a_full_disk_loses_no_queue(self):
        evo, kitchen = self._given_away()
        full = mock.patch.object(renderers, "save_settings", side_effect=OSError(28, "No space left on device"))
        with mock.patch.object(player, "BY_HAND", 0), full, mock.patch("builtins.print") as said:
            self._remote(evo, self.had[0], 43)
        self.assertEqual((len(kitchen.queue), len(evo.queue)), (0, 3))
        self.assertIn("No space left", str(said.call_args_list))

    def test_a_speaker_that_once_left_its_group(self):
        evo, _ = self._given_away()
        player._moved_to[self.evo.udn] = "uuid:elsewhere"
        self.addCleanup(player._moved_to.clear)
        with mock.patch.object(player, "BY_HAND", 0):
            self._remote(evo, self.had[0], 43)
        self.assertEqual(player.zone_for(MAC, "").state()["queue_length"], 3)

    def test_what_is_not_of_this_queue_does_not_take_it(self):
        evo, kitchen = self._given_away()
        with mock.patch.object(player, "BY_HAND", 0):
            for url in (self.had[0].replace("127.0.0.1", "10.0.0.77"), "http://radio.test/stream", self.had[0].split("?")[0] + "?e=999999"):
                self._remote(evo, url, 43)
                self.assertEqual(len(kitchen.queue), 3, url)
            player.renderers.save_settings(queue_mode="device")
            self._remote(evo, self.had[0], 43)
            self.assertEqual(len(kitchen.queue), 3, "a queue for each device: each keeps its own")

    def test_a_moment_between_two_tracks_moves_nothing(self):
        evo, kitchen = self._given_away()
        self._remote(evo, self.had[0], 43)
        self.assertEqual(len(kitchen.queue), 3, "not at once")
        kitchen.transport, kitchen.connected = "PLAYING", False
        evo._poll()
        kitchen.transport = "STOPPED"
        with mock.patch.object(player, "BY_HAND", 0.1):
            evo._poll()
            self.assertEqual(len(kitchen.queue), 3, "counted anew")
            time.sleep(0.15)
            evo._poll()
        self.assertEqual(len(kitchen.queue), 0)

    def test_a_device_that_has_not_stopped_yet_does_not_take_it_back(self):
        """The queue goes to another device, and the first has not heard, or not done, the Stop."""
        player.set_queue_mode("shared")
        player.choose(PHONE, player.zone_for(PHONE, ""), self.evo.udn)
        evo = player.zone(self.evo.udn)
        evo.play_tracks([1, 2], 0)
        evo._poll()
        real = self.evo.call
        with mock.patch.object(self.evo, "call", lambda s, a, **k: {} if a == "Stop" else real(s, a, **k)), mock.patch.object(player, "BY_HAND", 0):
            player.choose(PHONE, player.zone_for(PHONE, ""), self._room("uuid:kitchen", "Kitchen").udn)
            kitchen = player.zone("uuid:kitchen")
            kitchen.transport = "STOPPED"
            for _ in range(3):
                evo._poll()
            self.assertEqual(len(kitchen.queue), 2)

    def test_automatic_is_a_queue_per_device_for_the_server(self):
        player.set_queue_mode("auto")
        self.assertEqual((player.queue_mode(), player.queue_auto()), ("device", True), "a client that does not know it sees what it knows")
        status = renderers.status("", "", player.queue_mode(), player.queue_auto())
        self.assertEqual((status["queue_mode"], status["queue_auto"]), ("device", True))
        self.assertIsNot(player.zone_for(MAC, browser.udn_of(MAC)), player.zone_for(PHONE, browser.udn_of(PHONE)))
        player.set_queue_mode("device")
        self.assertFalse(player.queue_auto())

    def test_which_devices_play(self):
        """The one chosen last first, no device asked, nobody else's browser."""
        kitchen, bath = self._room("uuid:kitchen", "Kitchen"), self._room("uuid:bath", "Bath")
        for dev in (kitchen, bath, self.evo):
            player.choose(PHONE, player.zone(""), dev.udn)
        player.zone(kitchen.udn).play_tracks([1], 0)
        player.zone(kitchen.udn).poll_once()
        bath.uri, bath.transport = "http://radio.test/live.mp3", "PLAYING"
        player.zone(bath.udn).poll_once()
        mac = player.zone(browser.udn_of(MAC))
        player.choose(MAC, mac, browser.udn_of(MAC))
        mac.play_tracks([2], 0)
        with mock.patch.object(ScriptedRenderer, "call", side_effect=AssertionError("no device is asked")):
            said = player.now_playing()
        self.assertEqual(
            [(d["udn"], d["name"], d["playing"], d["ours"]) for d in said["devices"]],
            [(self.evo.udn, "Scripted", False, False), (bath.udn, "Bath", True, False), (kitchen.udn, "Kitchen", True, True)],
        )
        with mock.patch.object(player.sonos, "leader", lambda udn: bath.udn if udn == kitchen.udn else udn):
            self.assertEqual([d["name"] for d in player.now_playing()["devices"]], ["Scripted", "Bath"], "a speaker plays through its leader")
        idle = player.zone(self.evo.udn)
        idle.external, idle.now = True, {"state": "play"}  # a source of its own, which its UPnP side does not tell of
        self.assertEqual([idle.sounds(), idle._playing_ours()], [True, False])
        idle.external, idle.now = False, None
        bath.transport = "PAUSED_PLAYBACK"
        player.zone(bath.udn).poll_once()
        with mock.patch.object(kitchen, "call", side_effect=player.UpnpError("switched off")):
            player.zone(kitchen.udn).poll_once()
        self.assertEqual([d["playing"] for d in player.now_playing()["devices"]], [False] * 3, "paused, and one that does not answer")

    def test_which_devices_play_is_not_known_right_after_a_start(self):
        pl = player.zone(self.evo.udn)
        with mock.patch.object(player, "_began", time.monotonic()):
            self.assertFalse(player.now_playing()["known"])
            pl.device = self.evo
            pl.poll_once()
            self.assertTrue(player.now_playing()["known"])
            player.zone("uuid:switched-off").poll_once()
            self.assertFalse(player.now_playing()["known"])
        with mock.patch.object(player, "_began", time.monotonic() - player.START_TAKES - 1):
            self.assertTrue(player.now_playing()["known"], "a device that is off is not waited for")

    def test_an_answer_does_not_wait_for_a_command(self):
        pl = player.zone(self.evo.udn)
        pl.device = self.evo
        held = threading.Event()
        done = threading.Event()

        def hold():
            with pl.lock:
                held.set()
                done.wait(5)

        t = threading.Thread(target=hold)
        t.start()
        held.wait(5)
        began = time.monotonic()
        said = player.now_playing()
        done.set()
        t.join()
        self.assertEqual(len(said["devices"]), 1)
        self.assertLess(time.monotonic() - began, 1)

    def test_players_of_browsers_have_a_limit(self):
        def ask(n):
            c = f"some-browser-{n:02d}"
            return player.zone_for(c, browser.udn_of(c))

        with mock.patch.object(player, "MAX_BROWSERS", 4):
            mac, phone = player.browser_zone(self.mac.udn), player.browser_zone(self.phone.udn)
            first, _ = ask(1), ask(2)
            self.assertEqual(ask(3).zone_udn(), browser.udn_of("some-browser-03"), "a silent one makes room")
            self.assertNotIn(first.udn, player._zones, "the longest silent")
            self.assertTrue(first._ended_for_good)
            self.assertIs(player.browser_zone(self.mac.udn), mac, "those whose page is open stay")
            self.assertIs(player.browser_zone(self.phone.udn), phone)
            for n in (4, 5):
                self._browser(f"some-browser-{n:02d}", "x")
                self.assertIsNotNone(player.browser_zone(browser.udn_of(f"some-browser-{n:02d}")))
            self.assertIsNone(player.browser_zone(browser.udn_of("some-browser-06")), "every page is open: no more")
            self.assertEqual(ask(6).zone_udn(), "", "a request goes to the player without a device")
            self.assertEqual(sum(u.startswith("browser:") for u in player._zones), 4)
        for n in (4, 5):
            renderers._devices.pop(browser.udn_of(f"some-browser-{n:02d}"), None)

    def test_browsers_from_outside_take_half_of_the_places(self):
        with mock.patch.object(player, "MAX_BROWSERS", 4):
            for n in (1, 2):
                self._browser(f"away-browser-{n:02d}", "x")
                self.addCleanup(renderers._devices.pop, browser.udn_of(f"away-browser-{n:02d}"), None)
                self.assertIsNotNone(player.browser_zone(browser.udn_of(f"away-browser-{n:02d}"), outside=True))
            self.assertIsNone(player.browser_zone(browser.udn_of("away-browser-03"), outside=True))
            renderers.save_settings(renderer_udn=self.evo.udn)
            late = "away-browser-03"
            with self.assertRaises(player.NoPlace):  # nor does it get the device at home
                player.zone_for(late, browser.udn_of(late), True)
            self.assertIsNotNone(player.browser_zone(self.mac.udn))
            self.assertIsNotNone(player.browser_zone(self.phone.udn))

    def test_the_player_of_a_browser_that_left_ends_and_its_queue_waits(self):
        renderers.save_settings(renderer_udn=self.evo.udn)
        udn = browser.udn_of(MAC)
        with mock.patch.object(player, "POLL_ZONES", True), mock.patch.object(player, "POLL_SECONDS", 0.02):
            pl = player.zone_for(MAC, udn)
            player.choose(MAC, pl, udn)
            pl.add([1, 2])
            time.sleep(0.2)
            self.assertIs(player.existing_zone(udn), pl, "its page syncs")
            with mock.patch.object(browser, "FORGET", 0.1):
                self.mac.bye("tab")
                for _ in range(100):
                    if player.existing_zone(udn) is None:
                        break
                    time.sleep(0.05)
        self.assertIsNone(player.existing_zone(udn))
        self.assertIsNone(renderers.get(udn))
        self.assertFalse([t for t in threading.enumerate() if getattr(getattr(t, "_target", None), "__self__", None) is pl and t.is_alive()], "no thread left")
        self.mac = self._browser(MAC, "Chrome on Mac")
        self.assertEqual(player.browser_zone(udn).state()["queue_length"], 2, "the page is back: so is its queue")

    def test_a_browser_that_is_gone_is_not_followed(self):
        pl = player.zone(self.mac.udn)
        pl._made = 0
        self.assertTrue(pl._page_left())
        network = player.zone(self.evo.udn)
        network._made = 0
        self.assertFalse(network._page_left(), "a device of the network is followed for ever")

    def test_no_file_for_a_queue_never_used(self):
        pl = player.zone(browser.udn_of(MAC))
        pl._save_queue()
        self.assertFalse(pl.queue_file.exists())
        pl.add([1])
        pl._save_queue()
        self.assertTrue(pl.queue_file.exists())

    def test_incognito_is_one_setting(self):
        a, b = player.zone(self.evo.udn), player.zone(browser.udn_of(MAC))
        a.set_incognito(True)
        self.assertTrue(b.state()["incognito"])
        b.set_incognito(False)
        self.assertFalse(a.state()["incognito"])

    def test_queues_are_kept_per_device_and_the_old_queue_file_is_taken(self):
        renderers.save_settings(renderer_udn=self.evo.udn)
        (config.DATA_DIR / "queue.json").write_text(json.dumps({"index": 0, "paths": ["A/01.flac", "A/02.flac"], "entries": [5, 6]}))
        pl = player.start()
        self.assertEqual((pl.zone_udn(), pl.state()["queue_length"]), (self.evo.udn, 2), "before zones: the saved device's")
        self.assertFalse((config.DATA_DIR / "queue.json").exists())
        mac = player.zone(browser.udn_of(MAC))
        mac.add([3])
        mac._save_queue()
        pl._save_queue()
        player._zones.clear()
        player.start()
        self.assertEqual(player.zone(self.evo.udn).state()["queue_length"], 2, "after a restart")
        self.assertNotIn(browser.udn_of(MAC), player._zones, "a browser's comes back with its page")
        self.assertEqual(player.zone(browser.udn_of(MAC)).state()["queue_length"], 1)

    def test_requests_name_their_device(self):
        httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=httpd.serve_forever, daemon=True).start()
        base = f"http://127.0.0.1:{httpd.server_address[1]}"

        def call(path, client, zone, body=None):
            req = urllib.request.Request(base + path, data=json.dumps(body).encode() if body is not None else None,
                                         headers={"X-Wax-Client": client, "X-Wax-Zone": zone, "Content-Type": "application/json"})  # fmt: skip
            with urllib.request.urlopen(req, timeout=5) as r:
                return json.loads(r.read())

        try:
            mac = browser.udn_of(MAC)
            self.assertEqual(call("/api/renderers/select", MAC, "", {"udn": mac})["zone"], mac)
            self.assertEqual(call("/api/player/play", MAC, mac, {"track_ids": [1]})["track"]["title"], "Song 1")
            self.assertEqual(call("/api/player", PHONE, mac)["zone"], "", "not the phone's to see")
            self.assertEqual(call("/api/player/queue", MAC, mac)["items"][0]["title"], "Song 1")
            listed = [r["udn"] for r in call("/api/renderers", PHONE, "")["renderers"]]
            self.assertNotIn(mac, listed)
            self.assertEqual(call("/api/settings/queue_mode", MAC, mac, {"mode": "auto"}), {"queue_mode": "device", "queue_auto": True})
            self.assertEqual([call("/api/playing", PHONE, "")[k] for k in ("queue_auto", "devices")], [True, []])
            self.assertEqual(call("/api/settings/queue_mode", MAC, mac, {"mode": "shared"})["queue_mode"], "shared")
            self.assertFalse(call("/api/renderers", PHONE, "")["queue_auto"])
            self.assertEqual(call("/api/renderers", PHONE, "")["queue_mode"], "shared")
            self.assertEqual([call("/api/player", c, mac)["zone"] for c in (MAC, PHONE)], [mac, ""], "the page that switched plays on, for itself only")
        finally:
            httpd.shutdown()
            httpd.server_close()


if __name__ == "__main__":
    unittest.main()
