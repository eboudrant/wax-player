"""What the player decides (server/player.py), each time from its other side too: one fake device that says what it was told, on a fake clock.
The devices of the house among each other are in test_player_decisions_house.py."""

import json
import random
import re
import tempfile
import threading
import time
import unittest
from pathlib import Path
from unittest import mock

import test_mixed_queue
import test_player_logic as logic
from test_mixed_queue import AT, BEGINS
from test_podcast_play import LENGTH

from server import (
    capabilities,
    config,
    covercolors,
    database,
    history,
    loudness,
    otherserver,
    player,
    podcastrelay,
    podcasts,
    profiles,
    renderers,
    seektime,
    sleeptimer,
    streammagic,
)
from server.upnp import ssdp
from server.upnp.device import RC, UpnpError

PATHS = ["A/01.flac", "A/02.flac", "A/03.flac"]
RADIO = {"state": "play", "title": "News", "artist": "", "album": "", "art_url": "", "source": "Radio", "position": 0.0, "duration": 0.0, "encoding": ""}


def refused(words="Transition not available", code="701", status=0) -> UpnpError:
    """The device answered, and said no."""
    e = UpnpError(words, code)
    e.status = status
    return e


class Amp(logic.ScriptedRenderer):
    """Keeps what it was told to do, in order. `refuses`: an action and its error; `first`: what happens as that action comes, once."""

    def __init__(self, udn="uuid:amp", host="10.0.0.20"):
        super().__init__(udn, host)
        self.name = "Amp"
        self.told: list[str] = []
        self.refuses: dict[str, Exception] = {}
        self.first: dict = {}

    def call(self, service_type, action, **args):
        if action in self.first:
            self.first.pop(action)()
        track = re.search(r"/media/(\d+)", args.get("CurrentURI", "") + args.get("NextURI", ""))
        words = {
            "SetAVTransportURI": f"load {track and track[1]}",
            "SetNextAVTransportURI": f"next {track and track[1]}",
            "Seek": f"seek {args.get('Target')}",
            "SetVolume": f"volume {args.get('DesiredVolume')}",
        }
        if not action.startswith("Get"):
            self.told.append(words.get(action, action.lower()))
        if action in self.refuses:
            raise self.refuses[action]
        if action == "Pause":
            self.transport = "PAUSED_PLAYBACK"
        return super().call(service_type, action, **args)


class Listening(logic.PlayerLogicTest):
    """Songs 1, 2 and 3 are one album, 4 and 5 another one, and nobody knows how long song 6 is. The first one plays. What the player does on a
    thread of its own waits in `later`."""

    vars().update({name: None for name in dir(logic.PlayerLogicTest) if name.startswith("test_")})
    ACTIONS = ("SetAVTransportURI", "Play")  # no SetNext: the server goes on to the next track by itself

    @classmethod
    def setUpClass(cls):
        super().setUpClass()
        c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (2, 'A\x1fb', 'Second', 'Artist', 'B')")
        for n in (4, 5):
            c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)"
                      " VALUES (?, ?, 'B', 0, 0, ?, 'Artist', 'Second', ?, 200, 2)", (n, f"B/0{n}.flac", f"Song {n}", n))  # fmt: skip
        c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (3, 'A\x1fc', 'Third', 'Artist', 'C')")
        c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)"
                  " VALUES (6, 'C/06.flac', 'C', 0, 0, 'Song 6', 'Artist', 'Third', 1, 0, 3)")  # fmt: skip
        c.commit()
        cls.bo = profiles.add("Bo", None)

    def setUp(self):
        self.now, self.later = time.time(), []
        self.own, self.asleep, self.wakes = None, False, None  # what its own API says plays, its standby, and what is pressed while it wakes up
        for name, stand_in in (("time", lambda: self.now), ("monotonic", lambda: self.now), ("sleep", self.waits_for)):
            self.patch(time, name, stand_in)
        self.patch(threading, "Thread", lambda target, args=(), **_: mock.Mock(start=lambda: self.later.append(lambda: target(*args))))
        self.patch(streammagic, "now_playing", lambda dev: self.own)
        self.patch(streammagic, "zone", lambda dev: {"standby": self.asleep, "volume_db": None, "volume_percent": None})
        self.patch(streammagic, "set_power", self.power)
        self.patch(player, "_action_cache", {})
        self.forget()
        self.dev = self.device(Amp())
        self.pl = self.a_player()
        self.pl.play_tracks([1, 2, 3], 0)
        self.passes(60)
        self.poll("PLAYING", 50)
        self.dev.told.clear()

    def forget(self):
        """Nobody heard anything yet."""
        for table in ("listens", "plays"):
            database.conn().execute(f"DELETE FROM u.{table} /* every profile */")
        database.conn().commit()

    def patch(self, target, name, stand_in):
        p = mock.patch.object(target, name, stand_in)
        p.start()
        self.addCleanup(p.stop)

    def device(self, dev):
        streammagic._known[dev.udn] = False  # no API of its own
        renderers._devices[dev.udn] = dev
        self.addCleanup(renderers._devices.pop, dev.udn, None)
        player._action_cache[dev.udn] = set(self.ACTIONS)
        return dev

    def a_player(self, *tracks, **kw):
        """Another player on the same device, where nothing was played yet."""
        pl = player.Player(poll=False, **kw)
        pl.device = self.dev
        if tracks:
            pl.add(list(tracks))
        return pl

    def passes(self, seconds):
        self.now += seconds

    def waits_for(self, seconds, really=time.sleep):
        """Only this test's own sleep moves its clock: a thread that an earlier test left behind waits for real."""
        if threading.current_thread() is threading.main_thread():
            self.passes(seconds)
        else:
            really(seconds)

    def power(self, dev, on):
        if on and self.wakes:
            pressed, self.wakes = self.wakes, None
            pressed()
        self.asleep = not on

    def goes_on(self):
        """What waited on a thread of its own."""
        waiting, self.later[:] = self.later[:], []
        for run in waiting:
            run()

    def tracks(self, pl=None):
        return [e.track for e in (pl or self.pl).queue]

    def what_is_on(self):
        return self.tracks(), self.pl.index

    def folder(self) -> Path:
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        return Path(tmp.name)

    def gone(self, *numbers):
        """These songs are in the library no more."""
        real = player._track
        self.patch(player, "_track", lambda n, *a: None if n in numbers else real(n, *a))

    def listen(self, track, position=90.0, outcome="stopped") -> int:
        """Heard before, until there."""
        n = history.open_listen(track, 0.0, "Amp")
        history.update_listen(n, position, position, False, outcome)
        return n


class KeptTest(Listening):
    """What is kept across a restart, and what of a kept queue is believed."""

    def started(self, **kept) -> player.Player:
        f = self.folder() / "queue.json"
        f.write_text(json.dumps({"paths": PATHS, "index": 0, **kept}))
        return self.a_player(queue_file=f)

    def test_numbers_and_names_of_another_kind_are_not_believed(self):
        again = self.started(entries=["41", "42", "43"], by=[["Bo"], 2, None])
        self.assertEqual(self.tracks(again), [1, 2, 3])
        self.assertEqual({(type(e.entry), e.by) for e in again.queue}, {(int, profiles.MAIN)})

    def test_an_order_of_another_kind_is_no_order_to_go_back_to(self):
        again = self.started(entries=[41, 42, 43], shuffle=True, original=5)
        self.assertEqual((again.shuffle, self.tracks(again)), (True, [1, 2, 3]))
        again.set_shuffle(False)
        self.assertEqual((again.shuffle, self.tracks(again)), (False, [1, 2, 3]), "as it stands")

    def test_a_queue_that_never_played_comes_back_so_and_begins_with_its_first(self):
        f = self.folder() / "queue.json"
        self.a_player(2, 3, queue_file=f)._save_queue()
        again = self.a_player(queue_file=f)
        self.assertEqual((self.tracks(again), again.index), ([2, 3], -1))
        self.dev.transport = "STOPPED"
        again._poll()
        again.resume()
        self.assertEqual((self.dev.told, again.index), (["load 2", "play"], 0))

    def test_outside_a_fault_of_ours_is_told_as_it_is(self):
        self.pl.whose = "sam"
        for fault, words in ((ValueError("odd"), "player error: odd"), (OSError(28, "No space left", "/kept/here"), "player error: No space left")):
            self.dev.refuses["GetTransportInfo"] = fault
            self.pl.poll_once()
            self.assertEqual(self.pl.error, words)

    def test_a_device_that_plays_ours_shows_the_place_that_was_not_kept(self):
        again = self.started(entries=[41, 42, 43], index="x")
        self.assertEqual(again.index, -1)
        self.dev.uri = again._item(1)[0]
        self.dev.transport, self.dev.rel = "STOPPED", 0
        again._poll()
        self.assertEqual(again.index, -1, "a device that is quiet tells nothing of the place")
        self.dev.transport, self.dev.rel = "PLAYING", 7
        again._poll()
        self.assertEqual((again.index, again.state()["track"]["id"], again.state()["position"]), (1, 2, 7))

    def test_a_profile_that_has_this_queue_already_takes_nothing_over(self):
        for e in self.pl.queue:
            e.by = self.bo
        version, listen = self.pl.version, self.pl.listen_id
        self.pl.listens_as(self.bo)
        self.assertEqual((self.pl.version, self.pl.listen_id), (version, listen), "the same listen goes on")


class DeviceTest(Listening):
    """Which device it is, by which address it gets our files, and what on it is ours."""

    def test_a_device_that_is_not_there_is_not_taken(self):
        with self.assertRaisesRegex(UpnpError, "renderer not found"):
            self.pl.select("uuid:nowhere")
        self.assertIs(self.pl.device, self.dev)
        self.assertEqual((self.what_is_on(), self.dev.told), (([1, 2, 3], 0), []))

    def test_only_a_player_without_a_device_takes_the_one_it_had(self):
        pl = player.Player(poll=False, udn="")
        pl.restore()
        self.assertIsNone(pl.device, "no device was chosen")
        pl = player.Player(poll=False, udn=self.dev.udn)
        pl.restore()
        self.assertIs(pl.device, self.dev)
        renderers._devices[self.dev.udn] = Amp()
        pl.restore()
        self.assertIs(pl.device, self.dev, "it has one")

    def test_a_device_that_left_the_list_is_still_followed(self):
        renderers._devices.pop(self.dev.udn)
        self.assertTrue(self.pl.follow())
        self.assertIs(self.pl.device, self.dev)

    def test_without_a_device_nothing_starts_and_the_queue_stays_empty(self):
        pl = player.Player(poll=False)
        for press in (lambda: pl.play_tracks([1]), pl.resume, pl.stop):
            with self.assertRaisesRegex(UpnpError, "no renderer selected"):
                press()
            self.assertEqual((pl.queue, pl.state()["playing"]), ([], False))

    def test_the_address_of_our_files_is_the_one_towards_the_device(self):
        self.patch(config, "PUBLIC_HOST", "")
        self.patch(ssdp, "local_ip_towards", lambda host: {self.dev.host: "10.0.0.5"}[host])
        self.pl.play_tracks([2])
        self.assertTrue(self.dev.uri.startswith(f"http://10.0.0.5:{config.HTTP_PORT}/media/2.flac?e="), self.dev.uri)
        self.assertEqual(self.poll("PLAYING", 3)["track"]["id"], 2, "and known again as ours")

    def test_a_place_in_the_queue_is_told_by_its_number_and_its_track(self):
        first = self.pl.queue[0].entry
        self.dev.uri = f"http://127.0.0.1:{config.HTTP_PORT}/media/9.flac?e={first}"
        s = self.poll("PLAYING", 5)
        self.assertEqual((s["external"], s["track"], self.pl.index), (True, None, 0), "the number of ours, and another track")
        self.dev.uri = f"http://127.0.0.1:{config.HTTP_PORT}/media/1.flac?e=999999"
        self.assertEqual(self.poll("PLAYING", 5)["track"]["id"], 1, "the track that is on, by a number from before")
        pl = self.a_player(1)
        self.assertIsNone(pl._queue_pos(self.dev.uri), "nothing is on")

    def test_a_song_that_left_the_library_is_not_loaded(self):
        self.gone(2)
        with self.assertRaisesRegex(UpnpError, "no longer in the library"):
            self.pl.jump(1)
        self.assertEqual((self.dev.told, self.what_is_on()), ([], ([1, 2, 3], 0)))

    def test_the_name_a_device_gives_is_our_tracks_only_when_all_it_says_agrees(self):
        track = {"title": "Song 1", "artist": "Artist"}
        for title, artist, ours in (
            ("song 1", "ARTIST", True),
            ("Song 1", "", True),
            ("Song 2", "Artist", False),
            ("Song 1", "Another", False),
            ("", "", False),
        ):
            self.assertEqual(player._is_called({"title": title, "artist": artist}, track), ours, (title, artist))
        self.assertTrue(player._is_called({"title": "Song 1", "artist": "Another"}, {"title": "Song 1", "artist": ""}), "we do not know the artist")
        self.assertFalse(player._is_called({"title": "None", "artist": ""}, {"title": None}), "a song of that name, and one without a name")
        self.assertFalse(player._is_called({"title": "Song 1", "artist": ""}, None))

    def test_paused_under_a_radio_whose_song_has_left_the_library(self):
        self.poll("PAUSED_PLAYBACK", 50)
        self.own = {**RADIO, "title": "Song 1", "artist": "Artist"}
        self.passes(player.SETTLES + 1)
        self.assertFalse(self.poll("PAUSED_PLAYBACK", 50)["external"], "late: it is our song that its own API names")
        self.gone(1)
        self.assertTrue(self.poll("PAUSED_PLAYBACK", 50)["external"], "nobody knows it here")


class QueueTest(Listening):
    """What plays next, and where a song goes in the queue, also when nothing plays yet."""

    def reversed(self):
        return mock.patch.object(random, "shuffle", lambda x: x.reverse())

    def test_shuffle_on_a_queue_that_never_played(self):
        pl = self.a_player(1, 2, 3)
        with self.reversed():
            pl.set_shuffle(True)
        self.assertEqual((self.tracks(pl), pl.index), ([3, 2, 1], -1), "no song is on that would stay the first")
        pl.add([4], "next")
        self.assertEqual(self.tracks(pl), [3, 2, 1, 4], "after nothing: at the end")
        pl.set_shuffle(False)
        self.assertEqual((self.tracks(pl), pl.index), ([1, 2, 3, 4], -1))

    def test_added_next_while_shuffled_it_stays_behind_the_song_that_was_on(self):
        with self.reversed():
            self.pl.set_shuffle(True)
        self.pl.add([4], "next")
        self.assertEqual(self.tracks(), [1, 4, 3, 2])
        self.pl.set_shuffle(False)
        self.assertEqual(self.tracks(), [1, 4, 2, 3])

    def test_a_song_of_the_history_in_a_shuffled_queue(self):
        heard = self.listen(5)
        pl = self.a_player(1, 2)
        with self.reversed():
            pl.set_shuffle(True)
        pl.play_history(heard)
        pl.set_shuffle(False)
        self.assertEqual((self.tracks(pl), pl.index), ([5, 1, 2], 0), "nothing was on: it is the first, also in the old order")
        with self.reversed():
            self.pl.set_shuffle(True)
        self.pl._original.remove(self.pl.queue[0].entry)  # kept so by an older server
        self.pl.play_history(heard)
        self.assertEqual(self.what_is_on(), ([1, 5, 3, 2], 1))
        self.pl.set_shuffle(False)
        self.assertEqual(self.what_is_on(), ([5, 2, 3, 1], 0))

    def test_a_place_outside_the_queue_moves_nothing(self):
        for pos, to in ((5, 0), (0, -1)):
            with self.assertRaisesRegex(UpnpError, "no such queue entry"):
                self.pl.move(pos, to)
        self.assertEqual(self.what_is_on(), ([1, 2, 3], 0))
        pl = self.a_player(1, 2, 3)
        pl.move(0, 2)
        self.assertEqual((self.tracks(pl), pl.index), ([2, 3, 1], -1), "nothing is on there, and it stays so")

    def test_what_is_chosen_for_a_place_it_has_already(self):
        self.pl.begin_turns()
        self.pl.move(2, 2)
        self.assertEqual(self.what_is_on(), ([1, 2, 3], 0))
        self.pl.move(1, 2)
        self.assertEqual(self.what_is_on(), ([1, 3, 2], 0))

    def test_while_people_take_turns_a_song_that_was_heard_moves_by_its_place(self):
        self.pl.jump(1)
        self.pl.begin_turns()
        self.pl.move(0, 2)
        self.assertEqual(self.what_is_on(), ([2, 3, 1], 0))
        with self.assertRaisesRegex(UpnpError, "no such queue entry"):
            self.pl.move(7, 1)

    def test_turns_in_a_queue_that_never_played_begin_with_the_house(self):
        pl = self.a_player(1, 2)
        pl.begin_turns()
        pl.joins(7)
        pl.guest_adds(3, 7, profiles.MAIN, 5)
        pl.guest_adds(4, 7, profiles.MAIN, 5)
        self.assertEqual((self.tracks(pl), pl.index, self.dev.told), ([1, 3, 2, 4], -1, []))

    def test_an_album_shuffled_while_people_take_turns_begins_anywhere(self):
        self.pl.begin_turns()
        with self.reversed(), mock.patch.object(random, "randrange", lambda n: n - 1):
            self.pl.play_tracks([1, 2, 3], None, shuffle=True)
        self.assertEqual((self.what_is_on(), self.pl.shuffle), (([3, 2, 1], 0), False))
        with self.reversed():
            self.pl.play_tracks([1, 2, 3], 1, shuffle=True)
        self.assertEqual(self.tracks(), [2, 3, 1], "the one that was asked for first")

    def test_a_guest_cannot_skip_what_is_none_of_ours(self):
        pl = self.a_player()
        pl.begin_turns()
        self.dev.uri = ""
        pl._poll()
        self.assertEqual((pl.transport, pl.external), ("PLAYING", False), "a device that plays, and does not say what")
        self.assertFalse(pl.guest_skips(0))
        self.assertEqual(self.dev.told, [])

    def test_a_guests_song_after_the_end_waits_when_the_sleep_timer_was_set_since(self):
        for timer, starts in ((False, True), (True, False)):
            with self.subTest(timer=timer):
                self.pl.play_tracks([1])
                self.pl.begin_turns()
                self.pl.joins(7)
                self.poll("PLAYING", 198)
                self.poll("STOPPED", 0)
                self.assertTrue(self.pl.ended)
                if timer:
                    self.pl.set_sleep(after="track")
                self.dev.told.clear()
                self.assertIsNotNone(self.pl.guest_adds(2, 7, profiles.MAIN, 5))
                self.assertEqual(self.dev.told, ["load 2", "play"] if starts else [])
                self.pl.end_turns()
                self.pl.sleep.cancel()

    def test_back_where_nothing_was_ever_on(self):
        self.forget()
        pl = self.a_player()
        self.dev.uri, self.dev.rel = "", 10
        pl._poll()
        self.assertEqual(pl.previous()["index"], -1)
        self.assertEqual(self.dev.told, [], "nothing of ours to go to the start of")
        self.listen(2)
        self.listen(3)
        s = pl.previous()
        self.assertEqual((self.tracks(pl), s["index"], self.dev.told), ([3], 0, ["load 3", "play"]), "the last one that was heard")

    def test_a_song_of_the_history_goes_on_only_where_it_was_left_part_way(self):
        for position, outcome, duration, resume, at in (
            (90, "stopped", 200, True, ["0:01:30"]),
            (90, "stopped", 200, False, []),
            (90, "finished", 200, True, []),
            (5, "stopped", 200, True, []),
            (195, "stopped", 200, True, []),
            (90, "stopped", None, True, []),
        ):
            row = {"track_id": 4, "outcome": outcome, "position": position, "duration": duration}
            with self.subTest(row, resume=resume), mock.patch.object(history, "get", return_value=row):
                pl = self.a_player()
                self.dev.told.clear()
                pl.play_history(1, resume=resume)
                self.dev.transport = "PLAYING"
                pl._poll()
                self.goes_on()
                self.assertEqual((self.tracks(pl), self.dev.told), ([4], ["load 4", "play", *(f"seek {s}" for s in at)]))

    def test_one_that_is_passed_over_by_the_page_stays_with_who_queued_it(self):
        with profiles.use(self.bo):
            self.pl.next(skipped=True)
        self.assertEqual((self.pl.index, {e.by for e in self.pl.queue}), (1, {profiles.MAIN}), "nobody picked it")
        with profiles.use(self.bo):
            self.pl.next()
        self.assertEqual((self.pl.index, self.pl.queue[2].by, self.pl.queue[0].by), (2, self.bo, profiles.MAIN), "picked: theirs from here on")
        pl = self.a_player(4)
        pl.next(skipped=True)
        self.assertEqual(pl.index, 0, "nothing was on")

    def test_picking_in_a_queue_of_several_people(self):
        main, bo = profiles.MAIN, self.bo
        for what, by, on, picks, then in (
            ("one back, while their own plays: that song", (main, main, bo, bo), 2, 1, (main, bo, bo, bo)),
            ("further on, into what somebody else queued", (main, bo, main, main), 1, 2, (main, bo, main, main)),
            ("one back, while somebody else's plays", (main, main, bo, bo), 1, 0, (main, main, bo, bo)),
            ("all of it is one person's", (bo, main, main, main), 1, 2, (bo, main, bo, bo)),
        ):
            with self.subTest(what):
                self.pl.play_tracks([1, 2, 3, 4], on)
                for e, whose in zip(self.pl.queue, by, strict=True):
                    e.by = whose
                self.poll("PLAYING", 20)
                with profiles.use(bo):
                    self.pl.jump(picks)
                self.assertEqual((self.pl.index, tuple(e.by for e in self.pl.queue)), (picks, then))
        pl = self.a_player(1, 2)
        pl.queue[1].by = bo
        self.dev.uri = ""
        pl._poll()  # the device plays, and does not say what: nothing of ours is on
        with profiles.use(bo):
            pl.jump(0)
        self.assertEqual([e.by for e in pl.queue], [main, bo])


class TellingTest(Listening):
    """A pause or a play that the device refuses, or that another command overtakes."""

    def radio(self, *answers):
        """The radio is on, on a device with an API of its own, which answers each command with one of these: an error, or the state it then has."""
        streammagic._known[self.dev.udn] = True
        self.own, said = dict(RADIO), list(answers)

        def control(dev, action):
            self.dev.told.append(action)
            answer = said.pop(0) if said else action
            if isinstance(answer, Exception):
                raise answer
            self.own = {**RADIO, "state": answer}

        self.patch(streammagic, "control", control)
        self.dev.uri = ""
        self.assertTrue(self.poll("STOPPED", 0)["external"])
        self.passes(60)

    NO = staticmethod(lambda: refused("Amp refused pause", "", 400))

    def test_a_radio_that_refuses_a_pause_and_is_quiet_already_is_no_error(self):
        self.radio(self.NO())
        self.own["state"] = "pause"
        self.assertFalse(self.pl.pause()["playing"])
        self.assertEqual((self.dev.told, self.pl.error), (["pause"], ""))

    def test_a_radio_that_plays_on_has_refused(self):
        self.radio(self.NO())
        with self.assertRaisesRegex(UpnpError, "refused pause"):
            self.pl.pause()
        self.assertEqual(self.dev.told, ["pause"], "the command before was long ago: once is enough")

    def test_right_after_a_play_a_refused_pause_is_said_again(self):
        self.radio("play", self.NO(), self.NO())
        self.pl.resume()
        self.passes(1)
        with mock.patch("builtins.print") as log, self.pl.times.client("pause"):
            self.assertFalse(self.pl.pause()["playing"])
        self.assertEqual(self.dev.told, ["play", "pause", "pause", "pause"])
        self.assertIn("refused 2 times", str(log.call_args_list), "the server's own log tells why it took so long")

    def test_refused_right_after_the_same_command_it_is_not_said_again(self):
        self.radio("pause", self.NO())
        self.pl.pause()
        self.own["state"] = "play"
        self.passes(1)
        with self.assertRaisesRegex(UpnpError, "refused pause"):
            self.pl.pause()
        self.assertEqual(self.dev.told, ["pause", "pause"])

    def test_a_radio_that_does_not_say_how_it_is_has_refused(self):
        self.radio(self.NO())
        self.own, began = None, self.now
        with self.assertRaisesRegex(UpnpError, "refused pause"):
            self.pl.pause()
        self.assertEqual(self.now - began, sum(player.LOOK_AGAIN), "it was looked at three times")

    def test_a_pause_pressed_just_after_play_or_next(self):
        """The device is awake, so that Pause is told to it at once. Play gives way; a step in the queue is made all the same."""
        for name, press, told, on in (
            ("Play", lambda: self.pl.resume(), ["pause"], 0),
            ("Next", lambda: self.pl.next(), ["pause", "load 2"], 1),
            ("Back", lambda: self.pl.previous(), ["pause", "seek 0:00:00"], 0),
        ):
            with self.subTest(name):
                self.pl.play_tracks([1, 2, 3], 0)
                self.passes(60)
                self.poll("PLAYING", 50)
                wakes = self.pl._wake_for

                def then_pause(number, wakes=wakes, **k):
                    waited = wakes(number, **k)
                    with mock.patch.object(self.pl, "_wake_for", wakes):
                        self.pl.pause()
                    return waited

                self.dev.told.clear()
                with mock.patch.object(self.pl, "_wake_for", then_pause):
                    press()
                self.assertEqual((self.dev.told[:2], self.pl.index), (told, on))

    def test_two_pauses_and_the_music_taken_away_between_them(self):
        """The first one gives way to the second, which is still being tried: the music goes to the next device paused."""
        self.pl._said = "play", self.now
        self.dev.refuses["Pause"] = refused()
        tries = []

        def while_it_waits(seconds):
            self.passes(seconds)
            tries.append(self.pl._pausing)
            if len(tries) == 1:
                second = self.pl._new_command()
                self.pl._pausing = second  # another thread has just begun its own
            self.dev.refuses.clear()

        with mock.patch.object(player, "LOOK_AGAIN", ()), mock.patch.object(time, "sleep", while_it_waits):
            self.pl._pause(self.pl._hold())
        self.assertEqual((len(tries), self.pl._pausing), (1, self.pl._commands), "the second one's, not the first one's, to end")
        self.assertEqual(self.pl._hand_over()["mode"], "pause")

    def test_a_pause_that_fails_ends_only_its_own_word(self):
        for overtaken in (False, True):
            self.pl.play_tracks([1, 2, 3])
            self.passes(60)
            self.poll("PLAYING", 50)
            self.dev.refuses["Pause"] = UpnpError("no answer")
            if overtaken:
                self.dev.first["Pause"] = lambda: setattr(self.pl, "_pausing", 999)
            with self.assertRaisesRegex(UpnpError, "no answer"):
                self.pl.pause()
            self.assertEqual(self.pl._pausing, 999 if overtaken else -1)
            self.dev.refuses.clear()

    def test_paused_before_the_device_was_heard_after_a_seek(self):
        self.pl.seek(120)
        self.pl.transport = "PLAYING"
        self.passes(0.2)
        s = self.pl.pause()
        self.assertEqual((s["position"], s["playing"], self.dev.told), (120, False, ["seek 0:02:00", "pause"]))

    def test_a_slow_device_while_it_is_told_to_pause(self):
        """Ten seconds after the press it still plays, and is looked at: the press is still the last word, and no guest's song comes after it."""

        def slow():
            self.passes(10)
            self.poll("PLAYING", 60)

        self.dev.first["Pause"] = slow
        self.pl.pause()
        self.assertGreater(self.pl._silenced, 0)
        self.poll("PLAYING", 70)  # somebody presses Play on its remote, later
        self.assertEqual(self.pl._silenced, 0)

    def test_an_older_press_does_not_choose_over_a_newer_one(self):
        older, newer = self.pl._new_command(), self.pl._new_command()
        self.pl._chooses(newer)
        self.pl._waiting.add(newer)
        self.pl._chooses(older)
        self.assertEqual((self.pl._chosen, self.pl._waiting), (newer, {newer}), "the newer one still waits for its device")
        self.pl.play_tracks([4], number=older)
        self.assertEqual((self.what_is_on(), self.dev.told), (([1, 2, 3], 0), []))

    def test_an_album_chosen_while_next_or_back_wakes_the_device(self):
        for press in (self.pl.next, self.pl.previous):
            with self.subTest(press.__name__):
                self.pl.play_tracks([1, 2, 3], 1)
                self.poll("PAUSED_PLAYBACK", 2)
                self.asleep = True
                self.poll("PAUSED_PLAYBACK", 2)
                control = self.pl._device_control

                def meanwhile(action, number=0, control=control):
                    with mock.patch.object(self.pl, "_device_control", control):
                        self.pl.play_tracks([4, 5], 0)
                    return control(action, number)

                self.dev.told.clear()
                with mock.patch.object(self.pl, "_device_control", meanwhile):
                    press()
                self.assertEqual((self.what_is_on(), self.dev.told), (([4, 5], 0), ["load 4", "play"]))

    def test_the_other_servers_music_is_played_and_paused_there(self):
        theirs = otherserver.Music("http://10.0.0.9:8780", self.dev.udn, {"id": otherserver.FOREIGN + 7, "duration": 200}, False, False)
        self.pl.other, self.pl.external, self.dev.uri = theirs, True, "http://10.0.0.9:8780/media/7.flac?e=1"
        with mock.patch.object(otherserver, "tell") as tell, mock.patch.object(otherserver, "follow", return_value=theirs):
            for command, said in (("pause", "pause"), ("resume", "play")):
                self.passes(10)
                self.pl.tell_other(command, {})
                self.assertEqual((tell.call_args.args, self.pl._said), ((theirs, command, {}), (said, self.now)))
        self.assertEqual(self.dev.told, [])


class PlayAgainTest(Listening):
    """Play: where the music goes on, and whose place that is."""

    def sleeps(self, rel=50):
        """Put to sleep by its own remote, paused there."""
        self.passes(60)
        self.poll("PAUSED_PLAYBACK", rel)
        self.asleep = True
        self.poll("PAUSED_PLAYBACK", 0)
        self.dev.told.clear()

    def plays(self):
        """It was told to, and does: what it was told, with the jump to the place."""
        self.dev.transport = "PLAYING"
        self.pl._poll()
        self.goes_on()
        return self.dev.told

    def test_the_first_seconds_before_a_sleep_are_heard_again(self):
        for rel, told in ((50, ["load 1", "play", "seek 0:00:50"]), (3, ["load 1", "play"])):
            self.sleeps(rel)
            self.pl.resume()
            self.assertEqual(self.plays(), told)

    def test_after_its_end_a_queue_that_slept_goes_on_with_what_was_added(self):
        for added, plays in (([4], "load 4"), ([], "load 1")):
            self.pl.play_tracks([1, 2, 3], 2)
            self.poll("PLAYING", 198)
            self.poll("STOPPED", 0)
            self.assertTrue(self.pl.ended)
            self.sleeps()
            self.pl.ended = True
            if added:
                self.pl.add(added)
            self.pl.resume()
            self.assertEqual(self.dev.told, [plays, "play"])

    def test_a_guests_song_has_no_place_of_anybodys(self):
        for guests, told in ((False, ["load 1", "play", "seek 0:01:30"]), (True, ["load 1", "play"])):
            for slept in (True, False):
                with self.subTest(guests=guests, slept=slept):
                    self.forget()
                    self.listen(1, 90)
                    self.pl = self.a_player(1, 2)
                    self.pl.index, self.pl.queue[0].uncounted = 0, guests
                    self.dev.transport, self.dev.rel, self.dev.uri = "STOPPED", 0, ""
                    self.pl._poll()
                    if slept:
                        self.pl.go_to_sleep()
                        self.asleep = self.pl.standby = True
                        self.pl._slept = (self.pl.queue[0].entry, 0.0)  # it had stopped: the history says where
                    self.dev.told.clear()
                    self.pl.resume()
                    self.assertEqual(self.plays(), told)
                    self.asleep = False

    def test_a_device_that_went_on_by_itself_after_its_sleep_keeps_what_it_has(self):
        self.sleeps(50)
        self.asleep = False
        self.dev.uri = self.pl._item(1)[0]
        self.poll("TRANSITIONING", 0)
        self.assertEqual(self.pl.index, 1, "its remote: the next song")
        self.poll("PAUSED_PLAYBACK", 0)
        with mock.patch.object(self.pl, "_is_ready", return_value=True):
            self.pl.resume()
        self.assertEqual(self.dev.told, ["play"], "not the song it slept in")

    def test_play_with_no_queue_is_for_what_the_device_has(self):
        self.pl = self.a_player()
        self.dev.uri = ""
        self.poll("PAUSED_PLAYBACK", 0)
        self.pl.resume()
        self.passes(player.PAUSE_ENDS_LISTEN + 60)
        self.poll("PAUSED_PLAYBACK", 0)
        self.passes(player.PAUSE_ENDS_LISTEN + 60)
        self.poll("PAUSED_PLAYBACK", 0)
        self.assertTrue(self.pl._long_paused())
        self.pl.resume()
        self.assertEqual(self.dev.told, ["play", "play"])

    def test_play_for_a_radio_that_was_paused_for_long(self):
        self.dev.uri = "http://10.0.0.99/stream"
        self.poll("PAUSED_PLAYBACK", 0)
        self.passes(player.PAUSE_ENDS_LISTEN + 60)
        self.assertTrue(self.poll("PAUSED_PLAYBACK", 0)["external"])
        self.pl.queue[0].ear = self.bo  # of an episode: whoever follows it would begin at their own place
        with mock.patch.object(podcasts, "follows", return_value=True), mock.patch.object(podcasts, "begins_at", return_value=600.0):
            self.pl.resume()
        self.assertEqual(self.dev.told, ["play"], "the radio, and nothing of ours")

    def test_held_by_a_pause_and_then_started_on_the_device_itself(self):
        self.sleeps()
        self.wakes = self.pl.pause
        self.pl.play_tracks([4, 5], 0)
        self.assertEqual((self.what_is_on(), self.dev.told), (([4, 5], 0), []), "chosen, and held")
        self.dev.uri = self.pl._item(0)[0]
        self.assertEqual(self.poll("PLAYING", 50)["position"], 50)
        self.pl.previous()
        self.assertEqual(self.dev.told, ["seek 0:00:00"], "the device has it: no need to load it")

    def test_back_in_a_song_that_was_held_part_way(self):
        heard = self.listen(4, 90)
        self.sleeps()
        self.wakes = self.pl.pause
        self.assertEqual(self.pl.play_history(heard, resume=True)["position"], 90)
        self.assertEqual(self.dev.told, [])
        self.pl.previous()
        self.assertEqual((self.plays(), self.pl.index), (["load 4", "play"], 1), "from its start, and the device does not have it yet")

    def test_the_radio_it_woke_up_on_is_hushed_for_a_moment_only(self):
        for seconds, ours in ((1, True), (player.SETTLES + 1, False)):
            with self.subTest(seconds=seconds):
                self.asleep = self.pl.standby = True
                self.own = None
                self.wakes = self.pl.pause
                self.pl.play_tracks([4, 5], 0)
                self.assertTrue(self.pl._is_ready())
                self.own, self.dev.uri, self.pl.connected = dict(RADIO), "", True
                self.passes(seconds)
                self.pl._over = True
                self.poll("STOPPED", 0)
                self.assertEqual(self.pl._is_ready(), ours, "after that somebody put it on")

    def test_private_listening_of_whoever_queued_what_plays(self):
        self.assertFalse(self.pl.private_for(profiles.MAIN))
        profiles.keep("incognito", True, self.bo)
        self.addCleanup(profiles.keep, "incognito", False, self.bo)
        self.assertTrue(self.pl.private_for(self.bo))
        self.assertFalse(self.pl.private_for(profiles.MAIN))
        self.pl.queue[1].by = self.bo
        self.assertTrue(self.pl.private_for(profiles.MAIN), "theirs comes next")
        self.pl.queue[1].guest = 7
        self.assertFalse(self.pl.private_for(profiles.MAIN), "a guest's song is nobody's listening")
        self.pl.queue[1].guest, self.pl.index = 0, 2
        self.assertFalse(self.pl.private_for(profiles.MAIN), "it is over")


class JumpTest(Listening):
    """A jump or a seek: from where it counts, for which song it is, and the silence of the device after it."""

    def test_in_a_song_of_unknown_length_a_jump_counts_from_where_it_is(self):
        self.pl.play_tracks([6])
        self.poll("PLAYING", 50, 0)
        for by, told in ((30, "seek 0:01:20"), (-60, "seek 0:00:20")):
            self.dev.told.clear()
            self.pl.jump_by(by)
            self.assertEqual(self.dev.told, [told])

    def test_in_a_song_that_left_the_library_too(self):
        self.gone(1)
        self.pl.duration = 0
        self.dev.told.clear()
        self.pl.jump_by(500)
        self.assertEqual(self.dev.told, ["seek 0:09:10"], "no end is known that it could not pass")

    def test_where_it_was_when_the_music_had_just_come_here(self):
        pl = self.a_player()
        moved = {"queue": self.pl.queue, "index": 1, "cursor": None, "at": 0.0, "mode": "play"}
        pl._plays_already(moved, 200, 70)
        self.passes(2)
        self.assertEqual(pl.clock.position(self.now), None, "the device was not looked at yet")
        pl.jump_by(10)
        self.assertEqual(self.dev.told, ["seek 0:01:20"])

    def test_nothing_of_ours_is_nothing_to_jump_in(self):
        pl = self.a_player()
        self.dev.uri = ""
        pl._poll()
        self.assertEqual((pl.transport, pl.external), ("PLAYING", False))
        with self.assertRaisesRegex(UpnpError, "nothing is playing that can be moved"):
            pl.jump_by(10)
        self.assertEqual(self.dev.told, [])

    def test_a_jump_for_a_song_whose_queue_has_gone_elsewhere(self):
        song = self.pl.queue[0]
        self.pl._seek_to(70, song)
        self.assertEqual(self.dev.told, ["seek 0:01:10"])
        self.pl._hand_over(stop=False)
        self.pl._seek_to(90, song)
        self.assertEqual(self.dev.told, ["seek 0:01:10"])

    def test_only_our_own_song_is_told_to_the_media_server(self):
        with mock.patch.object(seektime, "hint") as hint:
            self.pl.seek(30)
            hint.assert_called_once_with(1, 30.0)
            hint.reset_mock()
            self.a_player().seek(40)  # what the device has of somebody else
            hint.assert_not_called()
        self.assertEqual(self.dev.told, ["seek 0:00:30", "seek 0:00:40"])

    def test_a_refused_seek_does_not_take_the_place_of_a_song_begun_meanwhile(self):
        first, second = self.listen(4, 90), self.listen(5, 120)
        self.pl.play_history(first, resume=True)
        self.dev.refuses["Seek"] = refused("no seek")
        self.dev.first["Seek"] = lambda: self.pl.play_history(second, resume=True)
        with self.assertRaisesRegex(UpnpError, "no seek"):
            self.pl.seek(30)
        del self.dev.refuses["Seek"]
        self.dev.told.clear()
        self.dev.transport = "PLAYING"
        self.pl._poll()
        self.goes_on()
        self.assertEqual(self.dev.told, ["seek 0:02:00"])

    def after_a_seek(self, to=100):
        self.pl.seek(to)
        self.dev.told.clear()
        self.passes(1)

    def silent(self):
        """The device says that it stopped. Whether that is taken as the silence after a seek, and nothing follows from it."""
        on, s = self.pl.index, self.poll("STOPPED", 0)
        return (s["index"], s["transport"]) == (on, "TRANSITIONING")

    def test_a_short_silence_after_a_seek_is_no_stop(self):
        self.after_a_seek()
        self.assertTrue(self.silent())
        self.assertEqual(self.pl.state()["position"], 100)

    def test_it_is_a_stop_when_the_clock_was_set_back(self):
        self.after_a_seek()
        self.passes(-60)
        self.assertFalse(self.silent())

    def test_it_is_a_stop_when_another_source_came(self):
        streammagic._known[self.dev.udn] = True
        self.after_a_seek()
        self.own, self.dev.uri = dict(RADIO), ""
        self.assertFalse(self.silent())
        self.assertTrue(self.pl.state()["external"])
        self.own = None  # one question without an answer
        self.assertFalse(self.silent())
        self.assertTrue(self.pl.state()["external"], "and it still is that one")
        streammagic._known[self.dev.udn] = False
        self.pl.play_tracks([1])
        self.poll("PLAYING", 50)
        self.after_a_seek()
        self.dev.uri = "http://10.0.0.99/x.mp3"
        self.assertTrue(self.poll("PLAYING", 5)["external"])
        self.dev.uri = ""
        self.assertFalse(self.silent(), "another app's music is over")

    def test_it_is_a_silence_when_its_own_api_says_that_nothing_plays(self):
        self.own = {**RADIO, "state": "stop"}
        self.after_a_seek()
        self.assertTrue(self.silent())

    def test_a_silence_before_the_device_said_how_long_the_song_is(self):
        for to, silence in ((100, True), (197, False)):
            with self.subTest(to=to):
                self.pl.play_tracks([1, 2])
                self.pl.seek(to)
                self.pl.transport, self.pl.duration = "PLAYING", 0
                self.assertEqual(self.silent(), silence, "the library knows its end")
        self.pl.play_tracks([6])
        self.poll("PLAYING", 5, 0)
        self.after_a_seek(900)
        self.assertTrue(self.silent(), "nobody knows its end")
        self.pl.play_tracks([1])
        self.poll("PLAYING", 5, 0)
        self.pl.duration = 0
        self.gone(1)
        self.after_a_seek(900)
        self.assertTrue(self.silent())

    def test_a_silence_after_the_device_was_there_already(self):
        self.after_a_seek()
        self.dev.rel = 100
        self.poll("TRANSITIONING", 100)
        self.assertIsNone(self.pl._seek_hold, "it says so itself")
        self.assertTrue(self.silent())
        self.pl.jump_by(10)
        self.assertEqual(self.dev.told, ["seek 0:01:50"], "from where it was")


class VolumeTest(Listening):
    def test_a_device_without_a_volume(self):
        del self.dev.services[RC]
        with self.assertRaisesRegex(UpnpError, "Amp has no volume to change"):
            self.pl.set_volume(40)
        self.assertEqual((self.dev.told, self.pl.state()["can_volume"]), ([], False))

    def test_whether_the_device_follows_is_judged_by_the_first_of_two_changes(self):
        with mock.patch.object(capabilities, "volume_moved") as moved:
            self.pl.set_volume(40)
            self.dev.refuses["GetVolume"] = refused()
            self.poll("PLAYING", 51)
            self.assertIsNone(self.pl.volume)
            self.passes(1)
            self.pl.set_volume(50)
            self.passes(player.VOLUME_FOLLOWS + 1)
            self.poll("PLAYING", 57)
            moved.assert_not_called()  # it does not say
            del self.dev.refuses["GetVolume"]
            self.poll("PLAYING", 58)
            moved.assert_called_once_with(self.dev.udn, False)
        self.assertEqual(self.dev.told, ["volume 40", "volume 50"])

    def test_nothing_is_judged_of_a_device_that_went_to_sleep(self):
        with mock.patch.object(capabilities, "volume_moved") as moved:
            self.pl.set_volume(40)
            self.passes(player.VOLUME_FOLLOWS + 1)
            self.asleep = True
            self.poll("PAUSED_PLAYBACK", 50)
            moved.assert_not_called()
            self.asleep, self.dev.level = False, 40
            self.poll("PAUSED_PLAYBACK", 50)
            moved.assert_called_once_with(self.dev.udn, True)


class SleepingTest(Listening):
    """What is set while a device sleeps, what sleeps by itself, and what it keeps."""

    def own_api(self):
        streammagic._known[self.dev.udn] = True
        self.own = {**RADIO, "state": "stop"}

    def test_a_timer_for_a_device_that_sleeps(self):
        self.asleep = True
        self.poll("PAUSED_PLAYBACK", 50)
        for minutes, after in ((10, ""), (None, "album")):
            with self.assertRaisesRegex(UpnpError, "Amp is asleep already"):
                self.pl.set_sleep(minutes, after)
        self.assertIsNone(self.pl.set_sleep()["sleep"], "none: that is so already")

    def test_a_device_that_sleeps_with_nothing_of_ours(self):
        self.own_api()
        for pl in (self.a_player(), self.a_player(1)):
            self.dev.uri, self.asleep = "", False
            pl._poll()
            pl.go_to_sleep()
            self.assertEqual((self.asleep, pl.standby, pl._slept), (True, True, None))

    def test_the_same_by_its_remote(self):
        pl = self.a_player(1)
        self.dev.uri, self.asleep = "", True
        pl._poll()
        self.assertEqual((pl.standby, pl._slept), (True, None))

    def test_a_device_that_does_not_sleep_at_the_end_of_the_song_is_not_asked_again(self):
        self.own_api()
        self.pl.set_sleep(after="track")
        self.poll("PLAYING", 198)
        self.poll("STOPPED", 0)
        self.assertEqual((self.pl.sleep.reached, self.pl.index, self.dev.told), (True, 1, []), "the next one stands ready")
        asked = []

        def no(dev, on):
            asked.append(on)
            raise UpnpError("Amp did not go to sleep")

        with mock.patch.object(streammagic, "set_power", no):
            for _ in range(3):
                self.pl._sleep_if_due()
        self.assertEqual((asked, self.pl.error, self.pl.sleep.armed), ([False], "sleep timer: Amp did not go to sleep", False))

    def test_at_its_hour_a_device_that_does_not_answer_is_asked_for_a_while(self):
        self.own_api()
        self.pl.set_sleep(10)
        with mock.patch.object(streammagic, "set_power", side_effect=UpnpError("no answer")) as power:
            self.passes(601)
            self.pl._sleep_if_due()
            self.passes(sleeptimer.TRIES - 2)
            self.pl._sleep_if_due()
            self.assertEqual((power.call_count, self.pl.sleep.armed), (2, True))
            self.passes(2)
            self.pl._sleep_if_due()
            self.pl._sleep_if_due()
            self.assertEqual((power.call_count, self.pl.sleep.armed), (3, False))

    def test_the_quiet_minutes_begin_again_after_it_was_away_or_measured(self):
        for name, value in (("connected", False), ("calibrating", True)):
            with self.subTest(name), mock.patch.object(renderers, "idle_sleep", return_value=2):
                self.own_api()
                self.asleep = self.pl.standby = False
                self.poll("PAUSED_PLAYBACK", 50)
                self.pl.connected = True
                for seconds, busy, asleep in (
                    (0, False, False),
                    (119, False, False),
                    (0, True, False),
                    (2, False, False),
                    (119, False, False),
                    (2, False, True),
                ):
                    self.passes(seconds)
                    with mock.patch.object(self.pl, name, value if busy else not value):
                        self.pl._sleep_if_idle()
                    self.assertEqual(self.asleep, asleep)

    def test_a_player_without_a_device_puts_none_to_sleep(self):
        pl = player.Player(poll=False)
        with mock.patch.object(pl, "go_to_sleep") as sleeps:
            pl._quiet_since = 0.0
            pl._sleep_if_idle()
        sleeps.assert_not_called()


class LookTest(Listening):
    """What a look at the device says, and what follows from it."""

    def theirs(self, **more):
        """Another wax-player's song on this device."""
        track = {"id": otherserver.FOREIGN + 7, "title": "Elsewhere", "artist": "Somebody", "duration": 300}
        self.dev.uri = "http://10.0.0.9:8780/media/7.flac?e=1"
        music = otherserver.Music("http://10.0.0.9:8780", self.dev.udn, **{"track": track, "ours": False, "playing": True, "queue": {"index": 4}, **more})
        self.patch(otherserver, "follow", lambda udn, uri, before: music if uri == self.dev.uri and "10.0.0.9" in uri else None)

    def test_another_servers_song_that_was_paused_gives_way_to_what_plays(self):
        self.theirs()
        s = self.poll("PLAYING", 20)
        self.assertEqual((s["track"]["title"], s["index"], s["now"], s["clock"] is None), ("Elsewhere", 4, None, False))
        for own, shown in (
            (None, True),
            ({**RADIO, "state": "pause"}, True),
            ({**RADIO, "title": "Elsewhere", "artist": "Somebody"}, True),
            (dict(RADIO), False),
        ):
            with self.subTest(own):
                self.own = None
                self.poll("PLAYING", 20)
                self.own = own
                self.passes(1)
                s = self.poll("PAUSED_PLAYBACK", 20)
                if shown:
                    self.assertEqual((s["track"]["title"], s["now"], s["external"], s["clock"]), ("Elsewhere", None, False, None))
                    self.assertIsNone(self.pl.clock.position(self.now), "its seconds stand still")
                else:
                    self.assertEqual((s["track"], s["now"]["title"], s["external"], s["index"]), (None, "News", True, 0))

    def test_another_servers_song_that_left_our_library(self):
        self.theirs(ours=True, track={"id": 2, "duration": 200})
        s = self.poll("PLAYING", 20)
        self.assertEqual((s["track"]["title"], s["index"]), ("Song 2", 4), "their queue")
        self.gone(2)
        s = self.pl.state()
        self.assertEqual((s["track"], s["external"], s["index"]), (None, True, 0), "not known: our own queue is shown")

    def test_a_leftover_of_the_devices_own_queue_does_not_play(self):
        self.poll("PLAYING", 198)
        self.dev.uri = self.pl._item(2)[0]
        s = self.poll("PLAYING", 0)
        self.assertEqual((s["index"], self.dev.told), (1, ["load 2", "play"]), "the next one of ours")
        for index, refuses, told in ((0, "SetAVTransportURI", ["load 2"]), (2, "Stop", ["stop"])):
            with self.subTest(index=index):
                self.pl.play_tracks([1, 2, 3], index)
                self.poll("PLAYING", 198)
                self.dev.uri = self.pl._item(2 - index)[0]
                self.dev.told.clear()
                self.dev.refuses[refuses] = refused("Amp says no")
                s = self.poll("PLAYING", 0)
                self.assertEqual((s["index"], s["error"], self.dev.told), (index, "Amp says no", told))
                self.dev.refuses.clear()

    def test_a_song_taken_out_that_the_device_kept_is_another_source_when_somebody_skips_to_it_there(self):
        player._action_cache[self.dev.udn].add("SetNextAVTransportURI")
        self.poll("PLAYING", 51)
        kept = self.pl._item(1)[0]
        self.pl.remove(1)
        self.assertEqual(self.dev.told, ["next 2", "next 3"])
        self.dev.uri = kept
        s = self.poll("PLAYING", 1)
        self.assertEqual((s["external"], s["track"], s["index"], self.dev.told), (True, None, 0, ["next 2", "next 3"]))

    def test_a_next_song_that_the_device_refuses_is_said_and_plays_all_the_same(self):
        player._action_cache[self.dev.udn].add("SetNextAVTransportURI")
        self.dev.refuses["SetNextAVTransportURI"] = refused("Amp takes no next")
        self.assertEqual(self.poll("PLAYING", 51)["error"], "Amp takes no next")
        self.assertEqual(self.poll("PLAYING", 198)["error"], "", "told once for each song")
        self.poll("STOPPED", 0)
        self.assertEqual(self.dev.told, ["next 2", "load 2", "play"])

    def test_an_empty_next_that_the_device_refuses_is_no_error(self):
        player._action_cache[self.dev.udn].add("SetNextAVTransportURI")
        self.pl.play_tracks([1, 2])
        self.poll("PLAYING", 51)
        self.dev.refuses["SetNextAVTransportURI"] = refused("Amp takes no empty next")
        self.assertEqual(self.pl.clear_upcoming()["error"], "")
        self.assertEqual(self.dev.told[-1], "next None")

    def test_how_long_a_radio_took_to_sound_is_noted_while_it_loads_ours(self):
        streammagic._known[self.dev.udn] = True
        for own, seen in ((dict(RADIO), True), (None, False)):
            self.own, self.dev.uri = own, "http://10.0.0.99/x" if own else self.pl._item(0)[0]
            with mock.patch.object(self.pl.times, "seen") as times:
                self.poll("TRANSITIONING", 0)
            self.assertEqual([c.args[0] for c in times.call_args_list], [True] if seen else [])

    def silent(self, *tracks, **modes):
        """The device stays stopped on the song it was given: one of these, or what it has."""
        for k, v in modes.items():
            setattr(self.pl, k, v)
        if tracks:
            self.pl.play_tracks(list(tracks))
        self.dev.told.clear()
        for seconds in (1, 3, player.NOT_PLAYED_SECONDS):
            self.assertEqual(self.dev.told, [], "it may still begin")
            self.passes(seconds)
            s = self.poll("STOPPED", 0)
        return s

    def test_a_song_that_left_the_library_and_cannot_be_played(self):
        self.pl.play_tracks([1, 2])
        self.gone(1)
        s = self.silent()
        self.assertEqual((s["error"], self.dev.told), ("Amp could not play a track: on to the next track", ["load 2", "play"]))

    def test_one_of_unknown_length_was_not_too_short_to_be_seen(self):
        s = self.silent(6, 1)
        self.assertEqual((s["error"], self.dev.told), ("Amp could not play Song 6: on to the next track", ["load 1", "play"]))

    def test_the_same_song_again_is_not_tried_for_ever(self):
        s = self.silent(1, 2, repeat="one")
        self.assertEqual((s["error"], s["index"], s["playing"], self.dev.told), ("Amp could not play Song 1", 0, False, []))

    def test_a_device_with_a_radio_on_that_went_away(self):
        self.dev.uri = "http://10.0.0.99/stream"
        self.pl.transport = ""
        self.poll("PLAYING", 0)
        self.pl.transport = "STOPPED"  # as one says it whose own API tells what plays
        self.dev.refuses["GetTransportInfo"] = UpnpError("no answer")
        for seconds, external in ((0, True), (player.GONE_SECONDS - 1, True), (2, False)):
            self.passes(seconds)
            self.pl.poll_once()
            self.assertEqual(self.pl.state()["external"], external)
        self.assertEqual(self.pl.state()["error"], "no answer")

    def test_when_the_next_look_comes(self):
        with mock.patch.object(random, "uniform", lambda a, b: (a + b) / 2):
            self.pl.clock.reset()
            self.assertEqual(self.pl._next_poll(), player.POLL_SECONDS)
            self.assertIsNone(self.pl.clock.next_tick(self.now))
            self.pl.clock.observe("x", 50, self.now)
            self.assertNotEqual(self.pl._next_poll(), player.POLL_SECONDS, "timed for its next second")
            self.pl.clock.observe("x", 50.5, self.now + 0.5)
            self.assertEqual((self.pl.clock.spread(), self.pl._next_poll()), (0, player.POLL_SECONDS), "known well enough")

    def test_a_browser_that_left_is_not_looked_at_once_more(self):
        looks = []
        self.pl._wake = mock.Mock(wait=lambda timeout: looks.append(timeout) or self.pl.end())
        self.pl._loop()
        self.assertEqual(len(looks), 1)
        with mock.patch.object(self.pl, "_step") as step:
            self.pl._ended_for_good = False
            self.pl._loop()
        step.assert_not_called()

    def test_a_device_that_is_measured_is_left_alone(self):
        with mock.patch.object(self.pl, "poll_once") as look:
            for self.pl.calibrating, looks in ((True, 0), (False, 1)):
                self.pl._step()
                self.assertEqual(look.call_count, looks)


class LevelTest(Listening):
    """The volume of an album: when it is set for the next one."""

    def setUp(self):
        super().setUp()
        for target, name in (
            (self.pl.lev, "on"),
            (loudness, "want"),
            (self.pl.lev, "schedule"),
            (self.pl.lev, "album_starts"),
            (self.pl.lev, "nothing_to_level"),
        ):
            p = mock.patch.object(target, name, return_value=True)
            setattr(self, name, p.start())
            self.addCleanup(p.stop)
        self.first, self.second = database.level_key(1), database.level_key(4)

    def looks(self, *tracks, index=0, rel=150, precise=True, dur=200):
        """Plays these, and is looked at twice: just after a second began, and just before the next one."""
        self.pl.play_tracks(list(tracks), index)
        self.schedule.reset_mock()
        self.poll("PLAYING", rel, dur)
        self.passes(0.9 if precise else 0.1)
        self.poll("PLAYING", rel, dur)
        return [(c.args[0], c.args[1], round(c.args[2] - self.now)) for c in self.schedule.call_args_list]

    def test_it_is_timed_for_the_end_of_an_album_and_for_nothing_else(self):
        renderers.set_meter_settings(self.dev.udn, delay_ms=2000)
        told = self.looks(3, 4)
        self.assertEqual(told, [(self.pl.queue[1].entry, self.second, 200 - 151 + 2)], "as it is heard")
        self.want.assert_called_with(self.second)
        for what, tracks, more in (
            ("the same album goes on", (2, 3), {}),
            ("nothing comes", (3,), {}),
            ("the device's seconds are too coarse yet", (3, 4), {"precise": False}),
        ):
            with self.subTest(what):
                self.assertEqual(self.looks(*tracks, **more), [])
        self.pl.repeat = "one"
        self.assertEqual(self.looks(3, 4), [], "the same song again")
        self.pl.repeat = "off"
        self.assertEqual(self.looks(6, 4, dur=0), [], "nobody knows when it ends")
        with mock.patch.object(database, "level_key", lambda n: self.first if n == 3 else ""):
            self.assertEqual(self.looks(3, 4), [], "a song of no album")
        self.on.return_value = False
        self.assertEqual(self.looks(3, 4), [], "levelling is off")

    def test_not_while_a_seek_is_on_its_way(self):
        self.looks(3, 4)
        self.pl.seek(190)
        self.schedule.reset_mock()
        self.passes(1)
        self.poll("PLAYING", 152)
        self.schedule.assert_not_called()

    def test_an_album_that_goes_on_keeps_its_volume(self):
        self.pl.lev.album_key, self.pl.lev.carried = self.first, False
        self.album_starts.reset_mock()
        self.pl.jump(1)
        self.album_starts.assert_not_called()
        self.pl.lev.carried = True  # it plays with the level of the album it was part of before
        self.pl.jump(2)
        self.album_starts.assert_called_once_with(self.first)
        self.nothing_to_level.assert_not_called()
        self.assertEqual([self.pl._album_of(n) for n in (-1, 0, 2, 3)], [None, self.first, self.first, None])
        with mock.patch.object(database, "level_key", lambda n: ""):
            self.pl.jump(0)
        self.assertEqual((self.album_starts.call_count, self.nothing_to_level.call_count), (1, 0), "a song of no album leaves it as it is")

    def test_what_comes_next_is_reached_only_while_ours_plays(self):
        first, second, third = (e.entry for e in self.pl.queue)
        self.assertEqual([self.pl.reaches(n) for n in (first, second, third)], [True, True, False])
        self.pl.jump(2)
        self.assertEqual([self.pl.reaches(n) for n in (first, second, third)], [False, False, True])
        self.pl.pause()
        self.assertFalse(self.pl.reaches(third))


class HeardTest(Listening):
    """What the history keeps."""

    def rows(self):
        rows = database.query("SELECT title, outcome, position, counted FROM u.listens /* every profile */ ORDER BY id")
        return [(r["title"], r["outcome"], round(r["position"]), r["counted"]) for r in rows]

    def hears(self, *seconds, dur=200):
        for at in seconds:
            self.passes(3)
            self.poll("PLAYING", at, dur)

    def test_a_song_of_unknown_length_is_never_called_finished(self):
        self.forget()
        self.pl.play_tracks([6, 1])
        self.hears(1, 4, 7, dur=0)
        self.pl.next()
        self.assertEqual(self.rows(), [("Song 6", "skipped", 7, 0)])

    def test_a_song_that_left_the_library_is_asked_for_once(self):
        self.pl.play_tracks([2])
        self.forget()
        c = database.conn()
        c.execute("UPDATE tracks SET id = 902 WHERE id = 2")
        self.addCleanup(c.execute, "UPDATE tracks SET id = 2 WHERE id = 902")
        with mock.patch.object(history, "open_listen", side_effect=history.open_listen) as opened:
            self.hears(1, 4, 7, 40, dur=0)
        self.assertEqual((opened.call_count, self.rows(), self.pl.listen_id), (1, [], None))
        self.assertEqual(self.pl.state()["position"], 40, "it plays on")

    def test_a_song_that_counted_before_a_long_pause_keeps_what_was_heard_after_it(self):
        self.forget()
        self.pl.play_tracks([1, 2])
        self.hears(*range(1, 120, 3))
        self.poll("PAUSED_PLAYBACK", 120)
        self.passes(player.PAUSE_ENDS_LISTEN + 60)
        self.poll("PAUSED_PLAYBACK", 120)
        self.assertEqual(self.rows(), [("Song 1", "stopped", 118, 1)])
        self.pl.resume()
        self.hears(121)
        self.pl.next()
        self.assertEqual([r[:2] for r in self.rows()], [("Song 1", "stopped"), ("Song 1", "skipped")])
        self.hears(1)
        self.pl.play_tracks([3])
        self.assertEqual(len(self.rows()), 2, "one that was only passed through leaves nothing")


class AnswerTest(Listening):
    """What a page is told."""

    def test_the_colour_of_a_cover_is_looked_for_once(self):
        head = {"title": "Album", "art_hash": "aaaaaaaaaaaaaaaa"}
        for album, color, asked in (
            ({**head, "cover_color": "#112233"}, "#112233", []),
            ({**head, "cover_color": None}, None, [mock.call("a" * 16)]),
            ({}, None, []),
        ):
            with self.subTest(album), mock.patch.object(database, "album_head", return_value=album), mock.patch.object(covercolors, "soon") as soon:
                track = self.pl.state()["track"]
                self.assertEqual((track["cover_color"], track["album"], soon.call_args_list), (color, "Album", asked))

    def test_the_cover_of_another_source(self):
        self.assertEqual(player.now_art_url(self.pl), "", "ours plays")
        self.dev.uri, self.own = "http://10.0.0.99/stream", {**RADIO, "art_url": "http://10.0.0.99/a.jpg"}
        self.poll("PLAYING", 1)
        self.assertEqual(player.now_art_url(self.pl), "http://10.0.0.99/a.jpg")
        self.own = None
        self.pl.now = None
        self.poll("PLAYING", 1)
        self.assertTrue(self.pl.external)
        self.assertEqual(player.now_art_url(self.pl), "", "it does not say what")


class EpisodesTest(test_mixed_queue.MixedTest):
    """Episodes among music, on the device and with the fake publisher of test_mixed_queue, in real time."""

    vars().update({name: None for name in dir(test_mixed_queue.MixedTest) if name.startswith("test_")})
    GONE = staticmethod(lambda h: h.say(404))

    def left_the_library(self):
        """Nothing is known of the episode any more."""
        real = player._track
        p = mock.patch.object(player, "_track", lambda n, *a: None if n == self.number else real(n, *a))
        p.start()
        self.addCleanup(p.stop)

    def reversed(self):
        return mock.patch.object(random, "shuffle", lambda x: x.reverse())

    # ── what comes of a queue when podcasts are off ──

    def test_a_queue_that_comes_here_while_podcasts_are_off(self):
        renderers.save_settings(podcasts=False)
        for tracks, index, music, then, plays in (
            ((1, "E", 2), 2, [1, 2], 1, True),
            ((1, "E", 2), 1, [1, 2], 1, False),
            ((1, 2, "E"), 2, [1, 2], 1, False),
            (("E", 1, 2), -1, [1, 2], -1, False),
            ((1, 2), 1, [1, 2], 1, True),
        ):
            with self.subTest(tracks, index=index):
                self.pl = self.a_player()
                self.dev.uri, self.dev.transport = "", "STOPPED"
                queue = player._entries([self.number if t == "E" else t for t in tracks])
                moved = {"queue": queue, "index": index, "cursor": None, "at": 50.0, "mode": "play" if index >= 0 else ""}
                with mock.patch.object(self.pl, "_seek_once_playing") as to:
                    self.pl._take_over(moved)
                self.assertEqual((self.tracks(), self.pl.index, self.pl._playing_ours()), (music, then, plays))
                self.assertEqual([c.args for c in to.call_args_list], [(50.0,)] if plays else [], "an episode's place is no song's")
                self.assertEqual("/media/2." in self.dev.uri, plays)

    def test_they_are_passed_over_while_podcasts_are_off(self):
        self.queue(1, 2, "E", 2)
        self.pl.queue[1].track = 999  # a song that left the library
        self.assertEqual(self.pl._next_pos(), 2)
        with mock.patch.object(podcasts, "ready", lambda: False):
            self.assertEqual(self.pl._next_pos(), 3)

    def test_one_that_is_tapped_as_podcasts_are_turned_off(self):
        self.pl.play_episode(self.number)  # its publisher has answered
        self.queue(1, "E")
        with mock.patch.object(podcasts, "ready", lambda: False), self.assertRaisesRegex(UpnpError, "podcasts are turned off"):
            self.pl.jump(1)
        self.assertEqual((self.now(), "/media/1." in self.dev.uri), (1, True))

    def test_turned_off_before_anything_played(self):
        for tracks, left in (((self.number, 1), [1]), ((1, 2), [1, 2])):
            pl = self.a_player()
            pl.add(list(tracks))
            version = pl.version
            pl.no_episodes()
            self.assertEqual(([e.track for e in pl.queue], pl.index, pl.version > version), (left, -1, self.number in tracks))

    # ── where a queue and an episode begin ──

    def test_from_a_place_that_was_asked_for(self):
        with database.lock():
            database.conn().execute("UPDATE u.podcast_episodes SET duration = ?", (LENGTH,))
            database.conn().commit()
        self.put(AT)
        for at, begins in ((1200, 1200), (LENGTH + 50, LENGTH - podcasts.END_MARGIN), (None, BEGINS)):
            self.pl.play_episode(self.number, at=at)
            self.assertEqual(self.pl._goes_on[1], begins)
        with database.lock():
            database.conn().execute("UPDATE u.podcast_episodes SET duration = 0")
            database.conn().commit()
        self.pl.play_episode(self.number, at=LENGTH + 50)
        self.assertEqual(self.pl._goes_on[1], LENGTH + 50, "nobody knows how long it is")

    def test_why_it_cannot_be_had(self):
        for status, words in ((503, "too many episodes play at once"), (404, "cannot be had from its publisher")):
            with mock.patch.object(podcastrelay, "file", side_effect=podcastrelay.Failed(status)), self.assertRaisesRegex(UpnpError, words):
                self.pl.play_episode(self.number)
        self.assertEqual(self.pl.queue, [])

    def test_a_list_without_a_place_to_start_at(self):
        with self.reversed(), mock.patch.object(random, "randrange", lambda n: n - 1):
            self.queue("E", 1, 2, start=None)
            self.assertEqual((self.now(), self.tracks()), ("E", ["E", 1, 2]), "the first")
            self.pl.play_tracks([1, self.number, 2], None, shuffle=True)
        self.assertEqual((self.now(), self.pl.shuffle), (2, True), "any of them")

    def test_a_list_that_begins_with_one_nobody_knows_any_more(self):
        self.server.answers["/walk1.mp3"] = self.GONE
        self.left_the_library()
        self.queue("E", 1)
        self.assertEqual((self.now(), self.pl.state()["error"]), (1, "An episode could not be had: on to the next one"))

    def test_only_so_many_of_a_new_list_are_asked_for(self):
        asked = []
        self.server.answers["/walk1.mp3"] = lambda h: (asked.append(1), h.say(404))
        with mock.patch.object(podcastrelay, "AGAIN", 0):
            self.queue(*["E"] * 9, 1)
        self.assertEqual((len(asked), self.pl.index, self.now()), (player.MISSING_MOST, 9, 1))

    # ── one that cannot be had ──

    def test_after_five_that_repeat_the_music_begins_again(self):
        asked = []
        self.server.answers["/walk1.mp3"] = lambda h: (asked.append(1), h.say(404))
        with mock.patch.object(podcastrelay, "AGAIN", 0):
            self.queue("E", 1, *["E"] * 9, start=1, repeat="all")
            self.assertEqual(self.ends(), 1)
        self.assertEqual((len(asked), self.pl.index), (player.MISSING_MOST, 1))

    def test_passed_over_by_a_page_that_cannot_play_them(self):
        self.queue(*["E"] * 9, 1)
        for n in range(1, player.MISSING_MOST):
            self.assertEqual(self.pl.next(skipped=True)["index"], n)
        self.assertEqual(self.pl.next(skipped=True)["index"], 9, "after five in a row only music is looked for")
        self.queue(*["E"] * 9, 1)
        for n in range(1, player.MISSING_MOST + 2):
            self.assertEqual(self.pl.next()["index"], n, "somebody who presses Next hears each")

    def test_whoever_queued_it_follows_it_no_more(self):
        asked = []
        self.queue(1, "E", 2)
        self.pl.queue[1].by = profiles.add("Bo", None)  # of whom that is so: others follow it still
        with mock.patch.object(podcastrelay, "file", side_effect=lambda *a: asked.append(a)):
            self.assertEqual(self.ends(), 2)
        self.assertEqual(asked, [], "its publisher is not asked")
        self.assertIn("could not be had", self.pl.state()["error"])

    def test_one_that_nobody_knows_any_more(self):
        self.queue(1, "E", 2)
        self.server.answers["/walk1.mp3"] = self.GONE
        self.left_the_library()
        self.assertEqual(self.ends(), 2)
        self.assertEqual(self.pl.state()["error"], "An episode could not be had: on to the next one")

    def test_a_queue_of_nothing_that_is_still_there(self):
        pl = self.a_player()
        pl.add([self.number])
        pl.repeat = "one"
        self.assertTrue(pl.state()["has_next"])
        podcasts.remove(1)
        with database.lock():
            database.conn().execute("DELETE FROM u.podcast_episodes")
            database.conn().commit()
        self.assertFalse(pl.state()["has_next"])

    def test_a_fault_while_it_is_asked_for_does_not_stop_the_music(self):
        for overtaken, on in ((False, 2), (True, 1)):
            with self.subTest(overtaken=overtaken):
                self.queue(1, "E", 2)
                self.forget()
                self.poll("PLAYING", 198, 200)
                go, ended = threading.Event(), threading.Event()

                def fault(*a, go=go):
                    go.wait(5)
                    raise RuntimeError("odd")

                with mock.patch.object(player.Player, "_look_at", fault), mock.patch.object(threading, "excepthook", lambda a, ended=ended: ended.set()):
                    self.poll("STOPPED", 0, 200)
                    self.assertEqual(self.now(), "E")
                    if overtaken:
                        self.pl.play_tracks([1, 2])
                    go.set()
                    self.assertTrue(ended.wait(5))
                self.assertEqual((self.now(), self.pl.state()["playing"]), (on, True))

    def test_a_publisher_that_stays_busy_is_asked_for_so_long(self):
        now = [100.0]
        with (
            mock.patch.object(time, "monotonic", lambda: now[0]),
            mock.patch.object(time, "sleep", lambda s: now.__setitem__(0, now[0] + s)),
            mock.patch.object(podcastrelay, "file", side_effect=podcastrelay.Failed(503)) as asked,
        ):
            with self.assertRaises(podcastrelay.Failed):
                player.Player._look_at(self.number, "", 1.0, lambda: True)
            self.assertEqual((asked.call_count, now[0]), (6, 101.25))
            with self.assertRaises(podcastrelay.Failed):
                player.Player._look_at(self.number, "", 1.0, lambda: False)
            self.assertEqual(asked.call_count, 7, "nobody wants it any more")

    # ── while its publisher is asked ──

    def test_the_device_has_another_source_and_refuses_to_stop(self):
        for code, status in (("701", 0), ("", 500)):
            with self.subTest(code=code, status=status):
                self.forget()
                self.queue(1, "E")
                real = self.dev.call

                def call(service, action, real=real, code=code, status=status, **args):
                    if action == "Stop":
                        raise refused("no", code, status)
                    return real(service, action, **args)

                with mock.patch.object(self.dev, "call", call):
                    self.pl.jump(1)
                    self.until(self.answered)
                self.assertIn(f"/media/{self.number}", self.starts())

    def test_from_its_start_also_when_its_publisher_is_asked_once_more(self):
        self.put(AT)
        self.pl.standby = True
        with mock.patch.object(self.pl, "wake", side_effect=lambda: (self.pl.pause(), True)[1]):
            self.pl.play_episode(self.number, from_start=True)
        self.assertEqual((self.now(), self.pl.state()["playing"]), ("E", False), "held, as the device woke up")
        self.pl.standby = False
        slow = self.slow()
        self.pl.resume()
        self.until(lambda: slow.asked)
        self.assertEqual((self.pl.state()["playing"], self.pl.state()["position"]), (True, 0))
        self.answers(slow)
        self.assertNotEqual((self.pl._goes_on or [None])[0], self.pl._started, "it begins at its start")

    def test_sent_to_sleep_by_its_remote_meanwhile(self):
        slow = self.chosen()
        with mock.patch.object(streammagic, "zone", lambda dev: {"standby": True, "volume_db": None, "volume_percent": None}):
            self.poll("STOPPED", 0, 200)
        s = self.pl.state()
        self.assertEqual((self.now(), s["playing"], self.pl.standby), ("E", False, True))
        slow.go.set()
        time.sleep(0.1)
        self.assertNotIn(f"/media/{self.number}", self.dev.uri)

    def paused_as_it_was_chosen(self):
        slow = self.chosen()
        self.pl.pause()
        slow.go.set()
        self.until(lambda: podcastrelay.known(self.number))  # its publisher has answered: that is not taken for an answer to the next one
        self.dev.calls.clear()

    def test_what_the_device_plays_just_after_that_pause(self):
        for what, uri, external in (("another app's", "http://10.0.0.99/x.mp3", True), ("the episode, by its remote", "", False)):
            with self.subTest(what):
                self.paused_as_it_was_chosen()
                self.dev.uri = uri or self.pl._item(1)[0]
                with mock.patch.object(time, "time", lambda paused=self.pl._unasked_at: paused + 1):  # a second after it, however busy the computer is
                    s = self.poll("PLAYING", 5)
                self.assertEqual((self.now(), s["external"], s["playing"]), ("E", external, not external))
                self.assertEqual(self.dev.calls.count("Pause"), 0, "nobody is hushed")

    def test_the_clock_was_set_back_after_that_pause(self):
        self.paused_as_it_was_chosen()
        self.pl._unasked_at += 3600
        s = self.poll("PLAYING", 61, 200)
        self.assertEqual((self.now(), s["playing"]), (1, True), "what it plays is taken as it is")

    # ── whose place ──

    def test_who_takes_over_what_somebody_left_who_does_not_follow_it(self):
        for who, told, ear in (("bo", ["Play"], "bo"), ("cy", ["Play"], "cy"), ("main", ["SetAVTransportURI", "Play"], "")):
            with self.subTest(who):
                people = {"bo": self.bo_listens("E", name=f"Bo {who}"), "cy": profiles.add(f"Cy {who}", None), "main": "main"}
                self.poll("PLAYING", 300)
                self.poll("PAUSED_PLAYBACK", 300)
                self.pl._paused_at = time.time() - player.PAUSE_ENDS_LISTEN - 1
                self.dev.calls.clear()
                with profiles.use(people[who]):
                    self.pl.resume()
                self.assertEqual((self.did(), self.pl.queue[0].ear), (told, people.get(ear, "")))

    def test_who_follows_it_since_they_began_goes_on_where_they_are(self):
        bo = self.bo_listens("E")
        self.poll("PLAYING", 300)
        self.poll("PAUSED_PLAYBACK", 300)
        self.pl._paused_at = time.time() - player.PAUSE_ENDS_LISTEN - 1
        self.dev.calls.clear()
        with profiles.use(bo), mock.patch.object(podcasts, "follows", return_value=True), mock.patch.object(podcasts, "begins_at", return_value=900.0):
            self.pl.resume()
        self.assertEqual(self.did(), ["Play"])

    def test_a_pause_just_after_a_play_that_would_go_on_elsewhere(self):
        self.paused_at(1200)
        self.elsewhere(3000)
        wakes = self.pl._wake_for

        def then_pause(number, **k):
            self.pl.pause()
            return wakes(number, **k)

        self.dev.calls.clear()
        with mock.patch.object(self.pl, "_wake_for", then_pause):
            self.pl.resume()
        self.assertEqual(self.did(), [], "Pause was the last word")

    def test_back_from_an_episode_that_is_heard_without_a_trace(self):
        self.put(AT)
        self.queue(1, "E", 2, start=1)
        self.pl.transport, self.dev.transport = "STOPPED", "STOPPED"
        bo = profiles.add("Bo", None)
        with profiles.use(bo):
            self.pl.resume()
            self.poll("PLAYING", 300)
            self.pl.jump(0)
        self.assertEqual([(e.by, e.ear) for e in self.pl.queue], [(bo, ""), ("main", bo), (bo, "")], "their music, as they listen")

    def test_in_private_nothing_is_looked_up_that_was_heard_elsewhere(self):
        self.addCleanup(profiles.keep, "incognito", False, "main")
        for private, told in ((False, ["SetAVTransportURI", "Play"]), (True, ["Play"])):
            self.put(0)
            self.paused_at(1200)
            self.elsewhere(3000)
            profiles.keep("incognito", private, "main")
            self.dev.calls.clear()
            self.pl.resume()
            self.assertEqual(self.did(), told)

    def test_until_the_device_is_at_its_place_that_place_stays(self):
        """A jump is sent there, and the device says for a while where it was. Then that it never went."""
        real = self.dev.call

        def late(service, action, **args):
            if action == "Seek":
                self.sought.append(args["Target"])
                return {}
            return real(service, action, **args)

        self.dev.call = late
        for bo in (False, True):
            with self.subTest(bo=bo):
                self.pl = self.a_player()
                self.put(AT)
                if bo:
                    other = profiles.add("Bo", None)
                    self.queue("E")
                    self.pl.queue[0].ear = other
                    self.pl._seek_once_playing(BEGINS)
                else:
                    self.queue("E")
                self.sought.clear()
                self.poll("PLAYING", 2)
                self.until(lambda: self.sought)
                self.until(lambda: self.pl._seek_hold)
                self.assertGreater(self.poll("PLAYING", 3)["position"], BEGINS - 1)
                self.assertEqual(self.pl._leads_to, BEGINS, "only the device's own word is that it is there")
                self.pl._seek_hold.at -= player.Player.SEEK_HOLD + 1
                self.later()
                self.assertEqual(self.poll("PLAYING", 10)["position"], 10)
                self.assertAlmostEqual(self.place()[0], AT if bo else BEGINS, delta=2, msg="not where the device is")
                self.poll("PLAYING", int(BEGINS) + 1)
                self.assertEqual(self.pl._leads_to, 0)

    def test_a_jump_is_its_place_only_when_it_plays_there(self):
        self.pl.play_episode(self.number, from_start=True)
        self.poll("PLAYING", 900)
        self.dev.transport = "TRANSITIONING"  # it loads
        self.pl.seek(600)
        self.assertEqual((self.pl.state()["position"], self.place()), (600, (900, 0)))
        self.later()
        self.poll("PLAYING", 601)
        self.assertEqual(self.place(), (601, 0))

    # ── what is shown ──

    def test_a_radio_that_does_not_say_its_place_shows_none_of_ours(self):
        self.started()
        self.assertEqual(self.pl.state()["position"], 293)
        with mock.patch.object(streammagic, "now_playing", lambda dev: dict(RADIO)):
            s = self.poll("STOPPED", 0)
        self.assertEqual((s["external"], s["position"]), (True, 0))

    def test_the_colour_of_its_picture(self):
        self.queue("E")
        for color in ("#112233", None):
            with mock.patch.object(covercolors, "known", lambda art, color=color: color), mock.patch.object(covercolors, "soon") as soon:
                self.assertEqual(self.pl.state()["track"]["cover_color"], color)
            self.assertEqual(soon.call_count, color is None, "looked for only when nobody did")


if __name__ == "__main__":
    unittest.main()
