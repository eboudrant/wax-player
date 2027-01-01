"""What is decided between the devices of the house (server/player.py): which one a page is on, whose queue goes where, what a page that plays by itself
says, and a group of speakers that parts. Each decision from both sides; those of one device alone are in test_player_decisions.py."""

import json
import os
import threading
import time
import unittest
from unittest import mock

import test_goes_on
import test_late_data
import test_podcast_play
import test_sonos
import test_zones
from test_podcast_play import LENGTH
from test_zones import MAC, PHONE

from server import browser, config, database, player, podcasts, profiles, renderers, streammagic
from server.upnp.device import UpnpError

STREAM = "http://10.0.0.99/stream"


def without_tests(cls) -> dict:
    """Its devices and its helpers are used here, not its tests."""
    return {name: None for name in dir(cls) if name.startswith("test_")}


class PagesTest(test_late_data.SilentClientTest):
    """A page that plays by itself, on a fake clock."""

    vars().update(without_tests(test_late_data.SilentClientTest))

    def test_a_song_that_a_page_cannot_play_is_passed_over_by_the_page(self):
        told = self.dev.cmd
        for _ in range(3):
            self.second(0, "STOPPED", passed=player.NOT_PLAYED_SECONDS)
        self.assertEqual((self.pl.index, self.dev.cmd, self.pl.state()["error"]), (0, told, ""))

    def test_how_loud_a_page_is(self):
        for volume, db in ((0, -120.0), (50, -6.02), (100, 0.0)):
            self.pl.set_volume(volume)
            self.second(1)
            self.assertEqual((self.pl.volume, round(self.pl.volume_db, 2)), (volume, db))

    def test_back_near_the_start_after_a_silence(self):
        for repeat, heard in (("off", 180), ("one", 211)):
            with self.subTest(repeat=repeat):
                database.conn().execute("DELETE FROM u.listens /* every profile */")
                self.pl.play_tracks([1, 2])
                self.pl.set_repeat(repeat)
                for s in range(181):
                    self.second(s)
                for _ in range(30):
                    self.second()
                self.second(11)
                self.assertAlmostEqual(self.heard()["listened"], heard, delta=2, msg="somebody moved it back, or it is the same song again")


class PagesWithEpisodesTest(test_podcast_play.EpisodeTest):
    """How far somebody got in an episode, by the word of a page."""

    vars().update(without_tests(test_podcast_play.EpisodeTest))

    def a_page(self, *tracks) -> tuple[browser.BrowserDevice, player.Player]:
        dev = browser.BrowserDevice("abcdefgh12345678", "Browser")
        pl = player.Player(poll=False, udn=dev.udn)
        pl.device, pl.queue = dev, player._entries(list(tracks))
        return dev, pl

    def test_a_page_that_goes_on_says_so_now(self):
        dev, pl = self.a_page(self.number)
        pl.index = 0
        self.put(900)
        report = {"uri": pl._item(0)[0], "state": "PLAYING", "position": 1300, "duration": LENGTH, "cmd": 4, "load": 2, "seek": 0}
        self.assertTrue(pl.goes_on(dev, "tab", report))
        pl._poll()  # before it said anything else
        self.assertEqual(self.place(), (1300, 0))

    def test_an_episode_that_was_over_while_the_server_was_away(self):
        """It is played then, for whoever it was: when that is known, and may be kept."""
        for what, length, ear, private, place in (
            ("heard to its end", LENGTH, "", False, (0, 1)),
            ("nobody knows how long it is", 0, "", False, (900, 0)),
            ("by somebody who does not follow it", LENGTH, "bo", False, (900, 0)),
            ("in private", LENGTH, "", True, (900, 0)),
        ):
            with self.subTest(what):
                with database.lock():
                    database.conn().execute("UPDATE u.podcast_episodes SET duration = ?", (length,))
                    database.conn().commit()
                profiles.keep("incognito", private, "main")
                self.addCleanup(profiles.keep, "incognito", False, "main")
                self.put(900)
                dev, pl = self.a_page(self.number, 1)
                pl.index, pl._kept_at, pl.queue[0].ear = 0, time.time() - 20, ear
                uri = pl._item(0)[0]
                report = {"uri": uri, "state": "ENDED", "position": LENGTH, "duration": LENGTH, "cmd": 4, "load": 2, "seek": 0}
                with mock.patch.object(podcasts, "heard_at", lambda *a: time.time() - 20):
                    self.assertTrue(pl.goes_on(dev, "tab", report))
                self.assertEqual((pl.index, "/media/1." in dev.uri, self.place()), (1, True, place))

    def test_whether_an_episode_is_heard_openly(self):
        pl = self.pl
        self.addCleanup(profiles.keep, "incognito", False, "main")
        with mock.patch.object(player, "_zones", {self.dev.udn: pl}):
            pl.play_tracks([self.number, 1])
            self.poll("PLAYING", 10)
            self.assertTrue(player.heard_openly(self.number))
            self.assertFalse(player.heard_openly(self.number + 1), "another one")
            with mock.patch.object(player, "_zones", {}), mock.patch.object(player, "player", pl):
                self.assertTrue(player.heard_openly(self.number), "on the player of requests that name no device")
            entry = pl.queue[0]
            for what, on, off in (
                ("somebody who does not follow it", lambda: setattr(entry, "ear", "bo"), lambda: setattr(entry, "ear", "")),
                ("it began in private", lambda: setattr(pl, "_quiet_entry", entry.entry), lambda: setattr(pl, "_quiet_entry", None)),
                ("in private", lambda: profiles.keep("incognito", True, "main"), lambda: profiles.keep("incognito", False, "main")),
                ("away from home", lambda: setattr(pl, "outside", True), lambda: setattr(pl, "outside", False)),
                ("paused", lambda: setattr(pl, "transport", "PAUSED_PLAYBACK"), lambda: setattr(pl, "transport", "PLAYING")),
            ):
                on()
                self.assertFalse(player.heard_openly(self.number), what)
                off()
                self.assertTrue(player.heard_openly(self.number))


class AfterAStartTest(test_goes_on.GoesOnTest):
    """What a page says that plays as the server starts."""

    vars().update(without_tests(test_goes_on.GoesOnTest))

    def test_a_page_that_has_stopped_is_told_that_nothing_plays(self):
        c = test_goes_on.Client()
        self.plays(c)
        self.restart()
        c.state = "STOPPED"
        d = self.sync(c)
        self.assertEqual((d["uri"], self.pl(c).index, len(self.pl(c).queue)), ("", 0, 3))

    def test_a_place_that_was_not_kept_is_where_the_page_is(self):
        c = test_goes_on.Client()
        pl = self.plays(c, index=1)
        self.restart()
        kept = json.loads(pl.queue_file.read_text())
        pl.queue_file.write_text(json.dumps({**kept, "index": "x"}))
        os.utime(pl.queue_file, (time.time() - 9 * 3600,) * 2)  # the song began then; it was heard until a moment ago
        self.assertEqual(self.pl(c).index, -1)
        c.state = "TRANSITIONING"
        self.sync(c)
        self.assertEqual((self.pl(c).index, c.state, c.uri.split("?")[0]), (1, "PLAYING", "/media/2.flac"))

    def test_a_song_that_was_over_and_has_left_the_library(self):
        c = test_goes_on.Client()
        self.plays(c)
        self.restart()
        pl = self.pl(c)
        database.conn().execute("DELETE FROM tracks WHERE id = 1")
        c.state = "ENDED"
        self.assertEqual((self.sync(c)["uri"], pl.index), ("", 0), "Play goes on with the next one")


class HouseTest(test_zones.ZonesTest):
    """Two or three rooms, a Mac and a phone."""

    vars().update(without_tests(test_zones.ZonesTest))

    def plays(self, udn, *tracks) -> player.Player:
        pl = player.zone(udn)
        pl.device = renderers.get(udn)
        pl.play_tracks(list(tracks), 0)
        pl.poll_once()
        return pl

    def own(self, client, *tracks) -> player.Player:
        """This browser plays for itself."""
        pl = player.zone(browser.udn_of(client))
        player.choose(client, pl, pl.udn)
        if tracks:
            pl.play_tracks(list(tracks), 0)
        return pl

    def queues(self, *players):
        return [[e.track for e in pl.queue] for pl in players]

    # ── which device a page is on ──

    def test_one_queue_for_all_is_on_the_room_of_who_said_so(self):
        kitchen = self._room("uuid:kitchen", "Kitchen")
        renderers.save_settings(renderer_udn=self.evo.udn)
        player.set_queue_mode("shared", browser.udn_of(MAC))
        self.assertEqual((player.queue_mode(), player.default_udn(PHONE)), ("shared", self.evo.udn), "a browser is nobody else's device")
        player.set_queue_mode("device", kitchen.udn)
        self.assertEqual((player.queue_mode(), player.default_udn(PHONE)), ("device", self.evo.udn))
        player.set_queue_mode("shared", kitchen.udn)
        self.assertEqual((player.queue_mode(), player.default_udn(PHONE)), ("shared", kitchen.udn))

    def test_a_device_that_is_off_is_known_by_its_queue(self):
        renderers.save_settings(renderer_udn=self.evo.udn)
        self.assertEqual(player.zone_for(PHONE, "uuid:never-seen").zone_udn(), self.evo.udn)
        pl = player.Player(queue_file=player._queue_file("uuid:shed"), poll=False, udn="uuid:shed")
        pl.add([1, 2])
        pl._save_queue()
        pl = player.zone_for(PHONE, "uuid:shed")
        self.assertEqual((pl.zone_udn(), self.queues(pl)), ("uuid:shed", [[1, 2]]))

    def test_a_browser_from_outside_gets_its_own_player(self):
        pl = player.zone_for(MAC, browser.udn_of(MAC), outside=True)
        self.assertEqual((pl.zone_udn(), pl.outside), (browser.udn_of(MAC), True))

    def test_the_player_of_requests_that_name_no_device(self):
        alone = player.Player(poll=False, udn=self.evo.udn)
        alone.device = self.evo
        alone.play_tracks([3], 0)
        self.assertEqual((player.anything_plays(), player.in_use(), player.queued_ids()), (False, False, set()))
        other = self.own(MAC)
        with mock.patch.object(player, "player", alone), mock.patch.object(player.podcasts, "turn_on"), mock.patch.object(alone, "no_episodes") as off:
            self.assertEqual((player.anything_plays(), player.in_use(), player.queued_ids()), (True, True, {3}))
            self.assertIs(player.get(MAC), alone)
            self.assertIs(player.zone_for(MAC, ""), alone)
            self.assertIs(player.zone_for(MAC, other.udn), other, "this one is named")
            alone.begin_turns()
            self.assertEqual(player.in_turns(), [alone])
            versions = alone.version, other.version
            player.names_changed()
            self.assertEqual((alone.version, other.version), (versions[0] + 1, versions[1] + 1))
            player.switch_podcasts(False)
            off.assert_called_once_with()
        version = other.version
        player.names_changed()
        self.assertEqual(other.version, version + 1)

    def test_what_keeps_the_server_from_a_new_version(self):
        evo = player.zone(self.evo.udn)
        for name, plays, used in (("testing", False, True), ("calibrating", True, True), ("outside", False, False)):
            with mock.patch.object(evo, name, True):
                self.assertEqual((player.anything_plays(), player.in_use()), (plays, used), name)

    def test_a_player_that_is_busy_as_the_server_stops_is_not_waited_for(self):
        busy, free = self.plays(self.evo.udn, 1), player.zone(self._room("uuid:kitchen", "Kitchen").udn)
        free.add([2])
        held, done = threading.Event(), threading.Event()

        def hold():
            with busy.lock:
                held.set()
                done.wait(5)

        t = threading.Thread(target=hold)
        t.start()
        held.wait(5)
        with mock.patch.object(player, "GLANCE_SECONDS", 0.01):
            player.keep_places()
        done.set()
        t.join()
        self.assertEqual((busy.queue_file.exists(), free.queue_file.exists()), (False, True))

    def test_the_queue_from_before_there_were_rooms(self):
        old = config.DATA_DIR / "queue.json"
        old.write_text("old")
        player._migrate_queue_file()
        self.assertTrue(old.exists(), "no device was ever chosen: it is nobody's")
        renderers.save_settings(renderer_udn=self.evo.udn)
        there = player._queue_file(self.evo.udn)
        there.parent.mkdir()
        there.write_text("newer")
        player._migrate_queue_file()
        self.assertEqual((old.exists(), there.read_text()), (True, "newer"), "it has one of its own since")
        there.unlink()
        player._migrate_queue_file()
        self.assertEqual((old.exists(), there.read_text()), (False, "old"))

    # ── on, and asleep ──

    def test_a_device_is_woken_by_its_player_if_it_has_one(self):
        streammagic._known[self.evo.udn] = True
        off = {"standby": False, "volume_db": None, "volume_percent": None}
        with mock.patch.object(streammagic, "set_power") as power, mock.patch.object(streammagic, "zone", return_value=off), \
                mock.patch.object(streammagic, "now_playing", return_value=None):  # fmt: skip
            player.set_power(self.evo.udn, False)
            pl = player.zone(self.evo.udn)
            player.set_power(self.evo.udn, False)
            self.assertEqual(power.call_args_list, [mock.call(self.evo, False)] * 2, "nothing plays there")
            pl.device = self.evo
            pl.play_tracks([1], 0)
            pl.poll_once()
            pl.testing = True
            with self.assertRaisesRegex(UpnpError, "a device test is running"):
                player.set_power(self.evo.udn, False)
            self.assertEqual((power.call_count, self.evo.transport), (2, "PLAYING"))
            pl.testing = False
            player.set_power(self.evo.udn, False)
            self.assertEqual((power.call_count, self.evo.calls.count("Pause")), (3, 1), "its music pauses first")

    def test_which_devices_are_on(self):
        rooms = {name: self._room(f"uuid:{name}", name) for name in ("followed", "asleep", "silent", "no standby", "alone", "alone asleep", "says nothing")}
        for name in ("followed", "asleep", "silent", "no standby"):
            pl = player.zone(f"uuid:{name}")
            pl.device, pl.connected, pl.standby = rooms[name], name != "silent", name == "asleep"
        player.zone("uuid:alone")  # a page looked at it, and it was never found
        for name in ("followed", "asleep"):
            streammagic._known[f"uuid:{name}"] = True
        asked = []

        def is_on(dev):
            asked.append(dev.name)
            return {"silent": True, "alone": True, "alone asleep": False}.get(dev.name)

        with mock.patch.object(streammagic, "is_on", is_on):
            said = player.powers([*rooms.values(), self.mac])
        self.assertEqual(sorted(asked), ["alone", "alone asleep", "says nothing", "silent"], "those that no player follows, or not now")
        self.assertEqual(
            said,
            {"uuid:followed": "on", "uuid:asleep": "standby", "uuid:silent": "on", "uuid:no standby": "", "uuid:alone": "on",
             "uuid:alone asleep": "standby", "uuid:says nothing": "", self.mac.udn: ""},
        )  # fmt: skip

    # ── a device is chosen ──

    def test_nobody_goes_to_or_from_a_device_that_is_tested(self):
        kitchen = self._room("uuid:kitchen", "Kitchen")
        player.set_queue_mode("shared", self.evo.udn)
        house, mac = self.plays(self.evo.udn, 1, 2), self.own(MAC, 3)
        for tested, chosen in ((house, kitchen.udn), (mac, kitchen.udn), (player.zone(kitchen.udn), kitchen.udn)):
            with mock.patch.object(tested, "testing", True), self.assertRaisesRegex(UpnpError, "a device test is running"):
                player.choose(MAC, mac, chosen)
        self.assertEqual(self.queues(house, mac, player.zone(kitchen.udn)), [[1, 2], [3], []])
        with mock.patch.object(house, "testing", True):
            player.choose(MAC, mac, mac.udn)  # their own browser is nothing to that test

    def test_a_silent_browser_brings_nothing_to_the_room_of_all(self):
        kitchen = self._room("uuid:kitchen", "Kitchen")
        player.set_queue_mode("shared", self.evo.udn)
        house = player.zone(self.evo.udn)
        house.device = self.evo
        house.poll_once()
        house.add([1, 2])
        mac = self.own(MAC)
        mac.add([3])
        player.choose(MAC, mac, kitchen.udn)
        self.assertEqual(self.queues(house, player.zone(kitchen.udn), mac), [[], [1, 2], [3]], "the queue of all goes there, and theirs stays")

    def test_the_music_goes_to_a_browser_whose_page_is_silent(self):
        evo, mac = self.plays(self.evo.udn, 1, 2), player.zone(browser.udn_of(MAC))
        self.mac.seen = 0.0
        s = player.choose(MAC, evo, mac.udn)
        self.assertEqual((self.queues(evo, mac), self.evo.transport), ([[], [1, 2]], "STOPPED"))
        self.assertIn("is not answering", s["error"])
        shed = self._room("uuid:shed", "Shed")
        self.mac.sync("tab", {}, claim=True)
        mac.resume()
        with mock.patch.object(shed, "call", side_effect=UpnpError("no answer")), self.assertRaisesRegex(UpnpError, "the music stays where it is"):
            player.choose(MAC, mac, shed.udn)
        self.assertEqual(self.queues(mac), [[1, 2]], "a room that does not answer gets nothing")

    def test_a_quiet_queue_that_comes_to_a_room_with_something_paused(self):
        for radio, loads in ((True, False), (False, True)):
            with self.subTest(radio=radio):
                room = self._room(f"uuid:room{radio}", "Room")
                dst = self.plays(room.udn, 3)
                if radio:
                    room.uri = STREAM
                room.transport = "PAUSED_PLAYBACK"
                dst.poll_once()
                self.assertEqual(dst.external, radio)
                evo = self.plays(self.evo.udn, 1, 2)
                self.evo.transport = "STOPPED"
                evo.poll_once()
                room.calls.clear()
                player.transfer(evo, dst, everything=True)
                self.assertEqual((self.queues(dst), "SetAVTransportURI" in room.calls), ([[1, 2]], loads), "a radio stays as it is")

    def test_the_turns_that_come_along_count(self):
        """Two parties at once cannot be; a queue that arrives with its own is taken as it is."""
        evo, kitchen = player.zone(self.evo.udn), player.zone(self._room("uuid:kitchen", "Kitchen").udn)
        for pl, guest, song in ((evo, 1, 1), (kitchen, 2, 2)):
            pl.begin_turns(of=pl)
            pl.joins(guest)
            pl.guest_adds(song, guest, profiles.MAIN, 5)
        with evo.lock:
            moved = evo._hand_over()
        kitchen._take_over(moved)
        self.assertEqual((self.queues(kitchen), kitchen.turns, kitchen.turns_of), ([[1]], [0, 1], evo))
        evo.begin_turns(of=evo)
        evo.joins(1)
        evo.guest_adds(1, 1, profiles.MAIN, 5)
        with kitchen.lock:
            kitchen.end_turns()
            moved = kitchen._hand_over()
        evo._take_over(moved)
        self.assertEqual((self.queues(evo), evo.turns, evo.turns_of), ([[1, 1]], [0, 1], evo), "the songs of those who are here stay")

    # ── played on the device itself, in a house with one queue ──

    def by_hand(self, evo, had=0):
        with mock.patch.object(player, "BY_HAND", 0):
            self._remote(evo, self.had[had], 43)

    def test_who_cannot_take_the_queue_of_all_by_its_own_remote(self):
        for what in (
            "the room is tested",
            "the room is measured",
            "the chosen one is tested",
            "the chosen one is measured",
            "the chosen one is somebody's own",
        ):
            with self.subTest(what):
                evo, kitchen = self._given_away()
                pl, name, value = {
                    "the room is tested": (evo, "testing", True),
                    "the room is measured": (evo, "calibrating", True),
                    "the chosen one is tested": (kitchen, "testing", True),
                    "the chosen one is measured": (kitchen, "calibrating", True),
                    "the chosen one is somebody's own": (kitchen, "whose", "sam"),
                }[what]
                before = getattr(pl, name)
                setattr(pl, name, value)
                self.by_hand(evo)
                self.assertEqual(self.queues(evo, kitchen), [[], [1, 2, 3]])
                setattr(pl, name, before)
                self.by_hand(evo)
                self.assertEqual(self.queues(evo, kitchen), [[1, 2, 3], []])

    def test_nor_a_browser_nor_the_chosen_one_itself_nor_from_nobody(self):
        evo, kitchen = self._given_away()
        mac = self.own(MAC)
        uri = self.had[0]
        with mock.patch.object(player, "BY_HAND", 0):
            for pl in (mac, kitchen):
                pl._went_quiet, version = True, kitchen.version
                self.assertFalse(player._played_by_hand(pl, uri, 5))
                self.assertEqual((self.queues(mac, kitchen), kitchen.version), ([[], [1, 2, 3]], version))
            renderers.save_settings(renderer_udn="uuid:never-used")
            self.assertFalse(player._played_by_hand(evo, uri, 5))
        self.assertEqual(self.queues(evo, kitchen), [[], [1, 2, 3]])
        self.assertNotIn("uuid:never-used", player._zones)

    def test_a_chosen_one_that_was_not_looked_at_yet(self):
        """Just after a start it may play. A browser is asked nothing, and later nobody is waited for."""
        for began, moves in ((1.0, False), (player.START_TAKES + 1, True)):
            with self.subTest(began=began):
                evo, kitchen = self._given_away()
                kitchen.looked = False
                with mock.patch.object(player, "_began", time.monotonic() - began):
                    self.by_hand(evo)
                self.assertEqual(self.queues(evo, kitchen), [[1, 2, 3], []] if moves else [[], [1, 2, 3]])
        evo, _ = self._given_away()
        mac = player.zone(self.mac.udn)
        mac.queue, mac.index, mac.looked = player.zone(self.kitchen.udn).queue, 0, False
        with mock.patch.object(player, "default_udn", lambda *a: mac.udn), mock.patch.object(player, "_began", time.monotonic()):
            self.by_hand(evo)
        self.assertEqual(self.queues(evo, mac), [[1, 2, 3], []])

    def test_a_chosen_one_that_is_being_told_something(self):
        evo, kitchen = self._given_away()
        held, done = threading.Event(), threading.Event()

        def hold():
            with kitchen.lock:
                held.set()
                done.wait(5)

        t = threading.Thread(target=hold)
        t.start()
        held.wait(5)
        with mock.patch.object(player, "GLANCE_SECONDS", 0.01):
            self.by_hand(evo)
        self.assertEqual(self.queues(evo, kitchen), [[], [1, 2, 3]], "perhaps to play")
        done.set()
        t.join()
        self.by_hand(evo)
        self.assertEqual(self.queues(evo, kitchen), [[1, 2, 3], []])

    def test_whether_the_one_it_leaves_is_told_to_stop(self):
        for what, connected, standby, pressed, stops in (
            ("paused there", True, False, False, True),
            ("it does not answer", False, False, False, False),
            ("it sleeps", True, True, False, False),
            ("something was pressed for it meanwhile", True, False, True, False),
        ):
            with self.subTest(what):
                evo, kitchen = self._given_away()
                kitchen.transport, kitchen.connected, kitchen.standby = "PAUSED_PLAYBACK", connected, standby
                self.kitchen.calls.clear()
                here = evo._plays_already

                def arrives(*a, here=here, kitchen=kitchen, pressed=pressed):
                    here(*a)
                    if pressed:
                        kitchen._new_command()

                with mock.patch.object(evo, "_plays_already", arrives):
                    self.by_hand(evo)
                self.assertEqual((self.queues(evo, kitchen), "Stop" in self.kitchen.calls), ([[1, 2, 3], []], stops))

    def test_it_comes_with_a_song_that_has_left_the_library_and_a_disk_that_gives_no_reason(self):
        evo, kitchen = self._given_away()
        real = player._track
        with (
            mock.patch.object(player, "_track", lambda n, *a: None if n == 1 else real(n, *a)),
            mock.patch.object(renderers, "save_settings", side_effect=OSError("odd")),
            mock.patch("builtins.print") as said,
            mock.patch.object(player, "BY_HAND", 0),
        ):
            self._remote(evo, self.had[0], 43, polls=2)
            self.assertEqual((self.queues(evo, kitchen), evo.duration, evo.position), ([[1, 2, 3], []], 0, 43))
        self.assertIn("could not be saved: odd", str(said.call_args_list))


class SpeakersTest(test_sonos.SonosTest):
    """A group of speakers that parts while its music plays. The queue goes only where that very music is."""

    vars().update(without_tests(test_sonos.SonosTest))

    def parted(self):
        """One, Kitchen and Office played together, and One left: the music goes on in the kitchen."""
        pl = self.play_on("A")
        self.home.hand_over("RINCON_A1400", "RINCON_B1400")
        return pl

    def test_who_it_does_not_go_to(self):
        kitchen, get = "uuid:RINCON_B1400", renderers.get

        def never_found(pl):
            p = mock.patch.object(renderers, "get", lambda udn: None if udn == kitchen else get(udn))
            p.start()
            self.addCleanup(p.stop)

        for what, change in (
            ("the kitchen is paused", lambda pl: setattr(self.speaker("B"), "transport", "PAUSED_PLAYBACK")),
            ("the kitchen has a radio on", lambda pl: setattr(self.speaker("B"), "uri", STREAM)),
            ("another server plays there, by the same numbers", lambda pl: setattr(self.speaker("B"), "uri", pl._item(0)[0].replace("127.0.0.1", "10.0.0.9"))),
            ("a song of ours that is not in this queue", lambda pl: setattr(self.speaker("B"), "uri", pl._item(0)[0].replace("/media/1.", "/media/9.") + "9")),
            ("it is some time ago", lambda pl: setattr(pl, "_group", (pl._group[0], time.time() - player.HANDOVER_SECONDS - 1))),
            ("the kitchen was never found", never_found),
            ("nothing of all that", None),
        ):
            with self.subTest(what):
                self.doCleanups()
                self.setUp()
                self.house()
                pl = self.parted()
                if change:
                    change(pl)
                pl.poll_once()
                there = player.existing_zone(kitchen)
                self.assertEqual((len(pl.queue), len(there.queue) if there else 0, pl.error), (3, 0, "") if change else (0, 3, ""))

    def test_a_speaker_that_left_its_group_for_another_one_which_plays_something_else(self):
        self.house()
        pl = self.play_on("A")
        for letter in "BC":
            self.speaker(letter).leader = f"RINCON_{letter}1400"
        self.speaker("A").leader = "RINCON_D1400"
        self.speaker("D").transport, self.speaker("D").uri = "PLAYING", STREAM
        pl.poll_once()
        self.assertEqual((len(pl.queue), pl.transport, pl.external), (3, "STOPPED", False), "its queue waits until it plays for itself")

    def test_the_device_chosen_last_stays_when_it_is_another_one(self):
        for chosen, then in (("D", "D"), ("A", "B")):
            with self.subTest(chosen=chosen):
                self.doCleanups()
                self.setUp()
                self.house()
                pl = self.parted()
                renderers.save_settings(renderer_udn=f"uuid:RINCON_{chosen}1400")
                pl.poll_once()
                self.assertEqual(len(player.zone("uuid:RINCON_B1400").queue), 3)
                self.assertEqual(renderers.load_settings()["renderer_udn"], f"uuid:RINCON_{then}1400")


if __name__ == "__main__":
    unittest.main()
