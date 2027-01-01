"""Sleep, wake and the sleep timer (server/sleeptimer.py), with a pretend Cambridge device: in standby it still answers, says
"paused" as a CXN100 does, and has forgotten the track it had."""

import contextlib
import http.server
import json
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from unittest import mock

import test_player_logic as logic

from server import config, database, player, renderers, sleeptimer, streammagic
from server.handler import Handler
from server.upnp.device import AVT, UpnpError


class Sleeper(logic.QueueingRenderer):
    on = True
    asleep_it_says = "PAUSED_PLAYBACK"

    def call(self, service_type, action, **args):
        if not self.on and action == "GetTransportInfo":
            self.calls.append(action)
            return {"CurrentTransportState": self.asleep_it_says}
        if not self.on and action == "Play":
            self.calls.append(action)  # nothing is heard
            return {}
        if action == "Pause":
            self.transport = "PAUSED_PLAYBACK"
        return super().call(service_type, action, **args)

    def power(self, on):
        if self.on and not on:
            self.rel, self.transport = 0, "PAUSED_PLAYBACK"
        self.on = on


class FakeCambridge(http.server.BaseHTTPRequestHandler):
    dev: Sleeper
    asked: list[str] = []
    stuck = False
    turning: threading.Timer | None = None

    def log_message(self, *args):
        pass

    def do_GET(self):
        url = urllib.parse.urlparse(self.path)
        if url.path == "/smoip/system/power":
            want = urllib.parse.parse_qs(url.query)["power"][0]
            FakeCambridge.asked.append(want)
            if not FakeCambridge.stuck:
                if FakeCambridge.turning:
                    FakeCambridge.turning.cancel()  # the last one said is what it does
                FakeCambridge.turning = threading.Timer(0.1, FakeCambridge.dev.power, (want == "ON",))  # it takes a moment
                FakeCambridge.turning.start()
            data = {}
        elif url.path == "/smoip/zone/state":
            data = {"power": FakeCambridge.dev.on, "volume_percent": 20}
        elif url.path == "/smoip/zone/play_state":
            data = {"state": "pause" if FakeCambridge.dev.on else "PROMPT", "metadata": {}}
        else:
            data = {"udn": "uuid:sleeper"}
        body = json.dumps({"data": data}).encode()
        self.send_response(200)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


class SleepTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        root = Path(cls.tmp.name)
        cls.root = root
        saved = (config.PUBLIC_HOST, renderers.SETTINGS_FILE, player.POLL_SECONDS, streammagic.PORT, player.player, streammagic.POWER_TAKES)

        def back():
            config.PUBLIC_HOST, renderers.SETTINGS_FILE, player.POLL_SECONDS, streammagic.PORT, player.player, streammagic.POWER_TAKES = saved

        cls.addClassCleanup(cls.tmp.cleanup)
        cls.addClassCleanup(back)
        config.PUBLIC_HOST, renderers.SETTINGS_FILE, player.POLL_SECONDS = "127.0.0.1", root / "settings.json", 3600
        streammagic.POWER_TAKES = 2.0
        database.connect(root / "library.db", root / "user.db")
        c = database.conn()
        for a in (1, 2):
            c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (?, ?, ?, 'Artist', 'A')", (a, f"A\x1f{a}", f"Album {a}"))
        for n in (1, 2, 3, 4):  # two songs on each album
            c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)"
                      " VALUES (?, ?, 'A', 0, 0, ?, 'Artist', 'Album', ?, 200, ?)", (n, f"A/0{n}.flac", f"Song {n}", n, (n + 1) // 2))  # fmt: skip
        c.commit()
        for attr, handler in (("fake", FakeCambridge), ("httpd", Handler)):
            srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler)
            setattr(cls, attr, srv)
            threading.Thread(target=srv.serve_forever, daemon=True).start()
            cls.addClassCleanup(srv.server_close)
            cls.addClassCleanup(srv.shutdown)
        streammagic.PORT = cls.fake.server_address[1]
        cls.base = f"http://127.0.0.1:{cls.httpd.server_address[1]}"

    def setUp(self):
        database.conn().execute("DELETE FROM u.listens")
        database.conn().commit()
        self.dev = self.device("uuid:sleeper")
        FakeCambridge.dev, FakeCambridge.asked, FakeCambridge.stuck = self.dev, [], False
        streammagic._known[self.dev.udn] = True
        self.qfile = self.root / "queue.json"
        self.qfile.unlink(missing_ok=True)
        self.pl = player.player = player.Player(queue_file=self.qfile, poll=False)
        player._zones[self.dev.udn] = self.pl
        self.pl.select(self.dev.udn)
        self.pl.play_tracks([1, 2, 3, 4], 0)
        self.poll("PLAYING", 50)

    def device(self, udn):
        dev = Sleeper(udn=udn)
        dev.location = dev.location.replace("10.0.0.20", "127.0.0.1")
        with renderers._lock:
            renderers._devices[udn] = dev
        player._action_cache[udn] = {"SetAVTransportURI", "Play", "SetNextAVTransportURI"}

        def gone():
            with renderers._lock:
                renderers._devices.pop(udn, None)
            player._zones.pop(udn, None)

        self.addCleanup(gone)
        return dev

    def poll(self, transport, rel, dur=200):
        self.dev.transport, self.dev.rel, self.dev.dur = transport, rel, dur
        self.pl._step()
        return self.pl.state()

    def post(self, path, body):
        req = urllib.request.Request(self.base + path, data=json.dumps(body).encode(), method="POST", headers={"Content-Type": "application/json"})
        try:
            with urllib.request.urlopen(req, timeout=10) as r:
                return r.status, json.load(r)
        except urllib.error.HTTPError as e:
            with e:
                return e.code, json.load(e)

    def seeks(self):
        """Where the player seeks once the track plays (it waits for that in a thread)."""
        return mock.patch.object(self.pl, "_seek_once_playing")

    # ── sleep and wake ──

    def test_sleep_pauses_and_play_wakes_it_where_it_was(self):
        self.poll("PLAYING", 90)
        code, s = self.post("/api/renderers/power", {"udn": self.dev.udn, "on": False})
        self.assertEqual((code, FakeCambridge.asked), (200, ["NETWORK"]))
        self.assertEqual([r["power"] for r in s["renderers"] if r["udn"] == self.dev.udn], ["standby"])
        self.assertIn("Pause", self.dev.calls)
        s = self.pl.state()
        self.assertEqual((s["standby"], s["playing"], s["position"], s["can_sleep"]), (True, False, 90, True), "its place is kept, the device says 0")
        self.assertEqual(database.query("SELECT outcome, position FROM u.listens ORDER BY id DESC LIMIT 1")[0]["outcome"], "stopped")
        self.dev.calls.clear()
        with self.seeks() as seek:
            code, s = self.post("/api/player/resume", {})
        self.assertEqual((code, FakeCambridge.asked), (200, ["NETWORK", "ON"]))
        self.assertIn("SetAVTransportURI", self.dev.calls, "the device had forgotten the track")
        seek.assert_called_once_with(90)
        self.assertEqual((s["index"], s["standby"], s["playing"]), (0, False, True))

    def test_wake_alone_plays_nothing(self):
        self.pl.go_to_sleep()
        self.dev.calls.clear()
        _, s = self.post("/api/renderers/power", {"udn": self.dev.udn, "on": True})
        self.assertEqual([r["power"] for r in s["renderers"] if r["udn"] == self.dev.udn], ["on"])
        self.assertNotIn("Play", self.dev.calls)
        self.assertEqual(self.pl.state()["position"], 50)

    def test_put_to_sleep_at_the_end_of_a_track(self):
        self.dev.asleep_it_says = "STOPPED"  # as it says at the end of a track that has no next one
        self.poll("PLAYING", 198)
        self.dev.power(False)
        self.dev.calls.clear()
        self.pl._step()
        self.pl._step()
        s = self.pl.state()
        self.assertEqual([c for c in self.dev.calls if not c.startswith("Get")], [], "nobody asked for the next track")
        self.assertEqual((s["standby"], s["playing"], s["index"], s["position"]), (True, False, 0, 198))
        with self.seeks():
            self.pl.resume()
        self.assertEqual(self.pl.state()["index"], 0, "Play goes on where it was")

    def test_put_to_sleep_with_its_own_remote(self):
        self.poll("PLAYING", 120)
        self.dev.power(False)
        self.pl._step()
        s = self.pl.state()
        self.assertEqual((s["standby"], s["index"], s["position"]), (True, 0, 120))
        with self.seeks() as seek:
            self.pl.resume()
        seek.assert_called_once_with(120)

    def test_an_album_chosen_while_it_sleeps_wakes_it(self):
        self.pl.go_to_sleep()
        s = self.pl.play_tracks([3], 0)
        self.assertEqual((FakeCambridge.asked, s["track"]["title"]), (["NETWORK", "ON"], "Song 3"))

    def test_a_track_tapped_while_the_device_wakes_up_is_the_one_that_plays(self):
        """The queue is changed meanwhile, or another track is tapped: a place counted before is another track after."""
        playing = lambda: self.pl.queue[self.pl.index].track  # noqa: E731
        with mock.patch.object(self.pl, "wake", side_effect=lambda: self.pl.remove(1)):
            self.pl.jump(2)
        self.assertEqual(playing(), 3)
        with mock.patch.object(self.pl, "wake") as wake:
            wake.side_effect = lambda: (setattr(wake, "side_effect", None), self.pl.jump(2))  # tapped a moment later, and awake first
            self.pl.jump(0)
        self.assertEqual(playing(), 4, "the last tap")
        with mock.patch.object(self.pl, "wake", side_effect=lambda: self.pl.remove(0)), self.assertRaisesRegex(UpnpError, "no longer in the queue"):
            self.pl.jump(0)
        self.assertEqual(playing(), 4)

    def test_a_pause_right_after_a_tapped_track_is_the_last_word(self):
        """Also while the player is busy with something else, and the tap has to wait for it."""
        with self.pl.lock:
            jump = threading.Thread(target=self.pl.jump, args=(2,))
            before = self.pl._commands
            jump.start()
            end = time.monotonic() + 5
            while self.pl._commands == before and time.monotonic() < end:
                time.sleep(0.01)
            self.assertGreater(self.pl._commands, before, "the tap has its number before the lock is free")
            self.pl._new_command()  # the pause
        jump.join(5)
        self.assertEqual(self.pl.queue[self.pl.index].track, 1, "it does not start after the pause")

    def meanwhile(self, command):
        """`command` comes while the device wakes up for the one before, and is done first: it finds the device awake."""
        wake = mock.patch.object(self.pl, "wake")
        w = wake.start()
        self.addCleanup(wake.stop)
        w.side_effect = lambda: (setattr(w, "side_effect", None), command())

    def tracks(self):
        return [e.track for e in self.pl.queue], self.pl.index

    def test_the_album_chosen_last_while_the_device_wakes_up_is_the_one_that_plays(self):
        self.meanwhile(lambda: self.pl.play_tracks([4, 3], 1))
        state = self.pl.play_tracks([1, 2], 0)
        self.assertEqual((self.tracks(), state["track"]["title"]), (([4, 3], 1), "Song 3"))
        self.meanwhile(lambda: self.pl.play_tracks([1, 2], 0))
        with mock.patch.object(player.history, "get", return_value={"track_id": 4, "outcome": "finished", "position": 0, "duration": 9}):
            self.pl.play_history(1)
        self.assertEqual(self.tracks(), ([1, 2], 0), "a track of the history was asked for before")

    def test_a_tap_on_a_track_that_is_gone_does_not_keep_the_album_from_playing(self):
        self.pl.play_tracks([1, 2], 0)

        def tap():
            with self.assertRaisesRegex(UpnpError, "no longer in the queue"):
                self.pl.jump(1, entry=10**9)

        self.meanwhile(tap)
        self.pl.play_tracks([4, 3], 0)
        self.assertEqual(self.tracks(), ([4, 3], 0))
        self.meanwhile(lambda: self.pl.jump(1))
        self.pl.play_tracks([1, 2], 0)
        self.assertEqual(self.tracks(), ([4, 3], 1), "one that is there was chosen last")

    def as_it_wakes(self, *commands):
        """What is pressed while the device wakes up, and before it says that it is awake."""
        power, pressed = streammagic.set_power, list(commands)

        def slow(dev, on):
            power(dev, on)
            while on and pressed:
                pressed.pop(0)()

        self.dev.calls.clear()
        return mock.patch.object(streammagic, "set_power", side_effect=slow)

    def test_pause_as_it_goes_to_sleep_does_not_keep_it_awake(self):
        """A Pause, a Stop: nobody asks for music. An album does."""
        poll = self.pl._poll
        for what, press, asleep in (("pause", self.pl.pause, True), ("stop", self.pl.stop, True), ("an album", lambda: self.pl.play_tracks([4, 3], 0), False)):
            with self.subTest(what):
                self.pl.play_tracks([1, 2], 0)
                self.poll("PLAYING", 50)
                pressed = [press]

                def look(*a, pressed=pressed):
                    if pressed:
                        pressed.pop()()
                    return poll(*a)

                with mock.patch.object(self.pl, "_poll", side_effect=look):
                    self.pl.go_to_sleep()
                self.assertEqual(self.pl.state()["standby"], asleep)

    def test_an_album_chosen_as_it_goes_to_sleep_wakes_it_again(self):
        """Chosen while its place is written down, or while the power goes: it waits, and wakes the device."""
        power, close = streammagic.set_power, self.pl._close_listen
        for when in ("its place is written down", "the power goes"):
            with self.subTest(when):
                self.pl.play_tracks([1, 2], 0)
                self.poll("PLAYING", 50)
                said, others = [], []

                def choose(others=others):
                    others.append(threading.Thread(target=self.pl.play_tracks, args=([4, 3], 0)))
                    others[0].start()
                    until = time.monotonic() + 5
                    while not self.pl._waiting and time.monotonic() < until:
                        time.sleep(0.01)

                def write(*a, when=when, others=others, choose=choose, **k):
                    if when == "its place is written down" and not others:
                        choose()
                    return close(*a, **k)

                def slow(dev, on, when=when, said=said, choose=choose):
                    said.append(on)
                    if not on and when == "the power goes":
                        choose()
                        self.assertTrue(self.pl.lock.acquire(timeout=1), "the other buttons do not wait for the power")
                        self.pl.lock.release()
                    power(dev, on)

                with mock.patch.object(streammagic, "set_power", side_effect=slow), mock.patch.object(self.pl, "_close_listen", side_effect=write):
                    self.pl.go_to_sleep()
                    others[0].join(10)
                self.assertEqual((said, self.tracks()), ([False, True], ([4, 3], 0)))
                self.assertEqual((self.pl.state()["standby"], self.pl.state()["playing"], self.pl._going), (False, True, False))

    def test_pause_while_the_device_wakes_up_wins(self):
        listen = {"track_id": 3, "outcome": "stopped", "position": 60, "duration": 200}
        for what, starts, tracks, place in (
            ("an album", lambda: self.pl.play_tracks([4, 3], 1), ([4, 3], 1), 0),
            ("a track of the queue", lambda: self.pl.jump(1), ([4, 3], 1), 0),
            ("one of the history", lambda: self.pl.play_history(1), ([4, 3, 3], 2), 0),
            ("one of the history, where it was", lambda: self.pl.play_history(1, resume=True), ([4, 3, 3, 3], 3), 60),
        ):
            for hold in (self.pl.pause, self.pl.stop):
                with self.subTest(what, by=hold.__name__), mock.patch.object(player.history, "get", return_value=listen):
                    with mock.patch.object(player.history, "resume_point", return_value=77), self.seeks() as seek:
                        self.pl.go_to_sleep()
                        queue = list(self.pl.queue), self.pl.index
                        with self.as_it_wakes(hold):
                            s = starts()
                        self.assertFalse({"Play", "SetAVTransportURI"} & set(self.dev.calls))
                        self.assertEqual((s["standby"], s["playing"], s["position"], self.tracks()), (False, False, place, tracks))
                        self.pl._step()
                        s = self.pl.state()
                        self.assertEqual((s["playing"], s["position"], s["index"]), (False, place, tracks[1]), "and it stays so")
                        self.assertNotIn("Play", self.dev.calls)
                        s = self.pl.resume()
                        self.assertEqual((s["playing"], self.tracks()), (True, tracks))
                        self.assertEqual([c.args for c in seek.call_args_list], [(place,)] if place else [], "from its beginning")
                    if hold == self.pl.pause:
                        self.pl.queue, self.pl.index = queue
                self.poll("PLAYING", 5)

    def test_play_after_the_pause_or_other_music_starts_all_the_same(self):
        self.pl.go_to_sleep()
        with self.as_it_wakes(self.pl.pause, self.pl.resume):
            self.assertTrue(self.pl.play_tracks([4, 3], 0)["playing"])
        self.assertEqual(self.tracks(), ([4, 3], 0))
        self.pl.go_to_sleep()
        with self.as_it_wakes(self.pl.pause):
            self.pl.play_tracks([4, 3], 0)
        self.assertTrue(self.pl.play_tracks([1, 2], 1)["playing"], "chosen after it")
        self.assertEqual(self.tracks(), ([1, 2], 1))
        self.poll("PLAYING", 5)
        self.pl.pause()
        self.assertIn("Pause", self.dev.calls, "a Pause is told to the device again")

    def test_play_next_and_back_that_wake_it_can_be_paused_too(self):
        for starts in (self.pl.resume, self.pl.next, self.pl.previous):
            with self.subTest(starts.__name__):
                self.pl.go_to_sleep()
                with self.as_it_wakes(self.pl.pause):
                    s = starts()
                self.assertEqual((s["standby"], s["playing"], s["index"], s["position"]), (False, False, 0, 50))
                self.assertNotIn("Play", self.dev.calls)
                with self.seeks() as seek:
                    self.assertTrue(self.pl.resume()["playing"])
                seek.assert_called_once_with(50)
                self.poll("PLAYING", 50)

    def test_what_was_held_does_not_silence_what_was_asked_for_since(self):
        album = lambda: self.pl.play_tracks([4, 3], 0)  # noqa: E731
        for name, starts, then, plays in (
            ("Play, then an album", self.pl.resume, album, ([4, 3], 0)),
            ("Next, then an album", self.pl.next, album, ([4, 3], 0)),
            ("an album, then another", lambda: self.pl.play_tracks([1, 2], 0), album, ([4, 3], 0)),
            ("an album, then Next", album, self.pl.next, ([4, 3], 0)),
        ):
            for by_itself in ("STOPPED", "PLAYING"):
                with self.subTest(name, device=by_itself):
                    self.pl.play_tracks([1, 2, 3], 0)
                    self.poll("PLAYING", 5)
                    self.pl.go_to_sleep()
                    self.dev.calls.clear()
                    with self.as_it_wakes(lambda state=by_itself: setattr(self.dev, "transport", state), self.pl.pause, then):
                        starts()
                    self.assertEqual((self.dev.transport, self.pl.state()["playing"], self.tracks()), ("PLAYING", True, plays))
                    self.assertNotIn("Pause", self.dev.calls[self.dev.calls.index("Play") :], "none after it")

    def test_play_after_a_pause_is_for_the_music_that_was_held_not_for_the_radio_it_woke_up_on(self):
        radio = {"title": "", "artist": "", "album": "", "art_url": "", "source": "Radio", "position": 0.0, "duration": 0.0, "encoding": ""}
        on = {"state": "stop"}
        told = lambda dev, action: on.update(state="pause" if action == "pause" else "play")  # noqa: E731
        listen = {"track_id": 3, "outcome": "stopped", "position": 60, "duration": 200}
        for what, starts, place in (
            ("an album", lambda: self.pl.play_tracks([4, 3], 0), 0),
            ("one of the history, where it was", lambda: self.pl.play_history(1, resume=True), 60),
            ("Play", self.pl.resume, 50),
        ):
            with (
                self.subTest(what),
                mock.patch.object(player.history, "get", return_value=listen),
                mock.patch.object(streammagic, "now_playing", side_effect=lambda dev: {**radio, **on}),
                mock.patch.object(streammagic, "control", side_effect=told),
                self.seeks() as seek,
            ):
                self.poll("PLAYING", 50)
                self.pl.go_to_sleep()
                self.dev.uri = ""
                with self.as_it_wakes(lambda: on.update(state="play"), self.pl.pause):
                    starts()
                self.assertEqual(on["state"], "pause")
                self.dev.calls.clear()
                self.pl.resume()
                self.assertEqual(([c.args for c in seek.call_args_list], "Play" in self.dev.calls), ([(place,)] if place else [], True))
                self.assertEqual(on["state"], "pause", "the radio stays off")
                on["state"] = "stop"

    def test_pause_is_told_to_the_device_when_one_of_two_presses_already_plays(self):
        for name, first in (("Play", self.pl.resume), ("Next", self.pl.next), ("an album", lambda: self.pl.play_tracks([4, 3], 0))):
            with self.subTest(name):
                self.pl.play_tracks([1, 2, 3], 0)
                self.poll("PLAYING", 5)
                self.pl.go_to_sleep()
                wake = self.pl.wake
                came, awake = ({k: threading.Event() for k in ("first", "Next")} for _ in range(2))

                def slow(came=came, awake=awake, wake=wake):
                    me = threading.current_thread().name
                    came[me].set()
                    awake[me].wait(5)
                    wake()
                    return True

                with mock.patch.object(self.pl, "wake", side_effect=slow):
                    presses = [threading.Thread(target=first, name="first"), threading.Thread(target=self.pl.next, name="Next")]
                    for t in presses:
                        t.start()
                        came[t.name].wait(5)
                    awake["Next"].set()
                    presses[1].join(5)
                    self.assertEqual(self.dev.transport, "PLAYING")
                    self.pl.pause()
                    awake["first"].set()
                    presses[0].join(5)
                self.assertEqual((self.dev.transport, self.pl.state()["playing"]), ("PAUSED_PLAYBACK", False))

    def test_a_pause_that_looks_what_plays_is_not_for_an_album_chosen_meanwhile(self):
        for hold in (self.pl.pause, self.pl.stop):
            with self.subTest(hold.__name__):
                self.pl.play_tracks([1, 2, 3], 0)
                self.poll("PLAYING", 5)
                sounds, chosen = self.pl.sounds, []

                def meanwhile(sounds=sounds, chosen=chosen):
                    if not chosen:
                        chosen.append(True)
                        t = threading.Thread(target=lambda: self.pl._chooses(self.pl._new_command()))  # it goes on when the lock is free
                        t.start()
                        t.join(5)
                    return sounds()

                self.pl._waiting.add(0)  # an earlier press still waits
                self.dev.calls.clear()
                with mock.patch.object(self.pl, "sounds", side_effect=meanwhile):
                    hold()
                self.assertFalse({"Pause", "Stop"} & set(self.dev.calls))

    def test_an_awake_device_does_not_lose_next(self):
        self.pl.play_tracks([1, 2, 3], 0)
        self.poll("PLAYING", 5)
        control, pressed = self.pl._device_control, []

        def quick(action, number=0):
            if action == "next" and not pressed:
                pressed.append(True)
                self.pl.pause()
                self.pl.resume()
            return control(action, number)

        with mock.patch.object(self.pl, "_device_control", side_effect=quick):
            self.pl.next()
        self.assertEqual((self.dev.transport, self.tracks()), ("PLAYING", ([1, 2, 3], 1)))

    def test_a_pause_right_before_the_music_starts_is_not_lost(self):
        for name, starts in (("Play", self.pl.resume), ("Next", self.pl.next), ("Back", self.pl.previous)):
            with self.subTest(name):
                self.pl.play_tracks([1, 2, 3], 1)
                self.poll("PLAYING", 50)
                self.pl.go_to_sleep()
                holds, pressed = self.pl._holds, []

                def then_pause(number, holds=holds, pressed=pressed):
                    held = holds(number)
                    if not pressed:
                        pressed.append(True)
                        self.pl.pause()
                    return held

                with mock.patch.object(self.pl, "_holds", side_effect=then_pause):
                    starts()
                self.assertEqual((self.dev.transport, self.tracks()), ("PAUSED_PLAYBACK", ([1, 2, 3], 1)))

    def test_play_is_not_lost_behind_a_press_that_starts_nothing(self):
        for name, first, then in (
            ("Back, Play", self.pl.previous, (self.pl.resume,)),
            ("Back, Pause, Play", self.pl.previous, (self.pl.pause, self.pl.resume)),
            ("a track, Back, Play", lambda: self.pl.jump(2), (self.pl.previous, self.pl.resume)),
            ("Next, Play", self.pl.next, (self.pl.resume,)),
            ("an album, Back, Play", lambda: self.pl.play_tracks([4, 3], 0), (self.pl.previous, self.pl.resume)),
        ):
            with self.subTest(name):
                self.pl.play_tracks([1, 2, 3], 1)
                self.poll("PLAYING", 50)
                self.pl.go_to_sleep()
                with self.as_it_wakes(*then):
                    first()
                self.assertEqual((self.dev.transport, self.pl.state()["playing"]), ("PLAYING", True))

    def test_play_is_not_lost_behind_a_press_that_fails(self):
        gone = lambda: self.pl.remove(2)  # noqa: E731
        for name, first, then, plays in (
            ("Next at the end, Play", self.pl.next, (self.pl.resume,), True),
            ("Next at the end, Pause, Play", self.pl.next, (self.pl.pause, self.pl.resume), True),
            ("Next at the end, Play, Pause", self.pl.next, (self.pl.resume, self.pl.pause), False),
            ("Next at the end", self.pl.next, (), False),
            ("a track that goes, Play", lambda: self.pl.jump(2), (gone, self.pl.resume), True),
        ):
            with self.subTest(name):
                self.pl.play_tracks([1, 2, 3], 1 if "goes" in name else 2)
                self.poll("PLAYING", 50)
                self.pl.go_to_sleep()
                with self.as_it_wakes(*then), contextlib.suppress(UpnpError):
                    first()
                self.assertEqual((self.dev.transport == "PLAYING", self.pl.state()["playing"]), (plays, plays))

    def test_next_and_back_from_before_do_not_change_an_album_chosen_since(self):
        for press in (self.pl.next, self.pl.previous):
            with self.subTest(press.__name__):
                self.pl.play_tracks([1, 2, 3], 0)
                self.poll("PLAYING", 50)
                self.pl.go_to_sleep()
                with self.as_it_wakes(lambda: self.pl.play_tracks([4, 3, 1], 1)):
                    press()
                self.assertEqual((self.dev.transport, self.tracks()), ("PLAYING", ([4, 3, 1], 1)))

    def test_an_album_held_twice_still_starts_from_its_beginning(self):
        with self.as_it_wakes(self.pl.pause):
            self.pl.go_to_sleep()
            self.pl.play_tracks([4, 3], 0)
        self.pl.go_to_sleep()
        with self.as_it_wakes(self.pl.pause):
            self.pl.resume()
        with mock.patch.object(player.history, "resume_point", return_value=77), self.seeks() as seek:
            self.pl.resume()
        self.assertEqual((self.dev.transport, seek.called), ("PLAYING", False))

    def test_which_music_the_buttons_are_for_when_the_radio_was_on_too(self):
        on = {"state": "stop", "title": "", "artist": "", "album": "", "art_url": "", "source": "Radio", "position": 0.0, "duration": 0.0, "encoding": ""}
        told = []

        def tell(dev, action):
            told.append(action)
            on["state"] = action if action in ("play", "pause") else on["state"]

        def by_somebody():
            self.pl._hushed = self.pl._switched_at = self.pl._started_at = 0.0  # some time later
            for on["state"] in ("play", "pause"):
                self.poll("STOPPED", 0)

        for name, before, press, plays in (
            ("Next", None, self.pl.next, ([4, 3], 1)),
            ("Back", None, self.pl.previous, ([4, 3], 0)),
            ("Pause again, then Play", self.pl.pause, self.pl.resume, ([4, 3], 0)),
            ("the radio put on since, then Play", by_somebody, self.pl.resume, None),
        ):
            with (
                self.subTest(name),
                mock.patch.object(streammagic, "now_playing", side_effect=lambda dev: dict(on)),
                mock.patch.object(streammagic, "control", side_effect=tell),
                mock.patch.object(player.history, "previous_playable", return_value=None),
            ):
                on["state"] = "stop"
                self.pl.play_tracks([1, 2], 0)
                self.poll("PLAYING", 5)
                self.pl.go_to_sleep()
                self.dev.uri = ""
                with self.as_it_wakes(lambda: on.update(state="play"), self.pl.pause):
                    self.pl.play_tracks([4, 3], 0)
                self.assertEqual(on["state"], "pause")
                if before:
                    before()
                told.clear()
                self.dev.calls.clear()
                press()
                if plays:
                    self.assertEqual((told, "Play" in self.dev.calls, self.tracks()), ([], True, plays))
                else:
                    self.assertEqual((told, "Play" in self.dev.calls), (["play"], False), "it is for the radio then")

    def test_what_the_device_plays_by_itself_as_it_wakes_up_is_paused_too(self):
        self.pl.go_to_sleep()

        def by_itself():
            self.dev.transport = "PLAYING"
            self.pl.pause()

        with self.as_it_wakes(by_itself):
            self.pl.play_tracks([4, 3], 0)
        self.assertEqual((self.dev.calls.count("Pause"), "Play" in self.dev.calls), (1, False))

    def test_a_device_that_does_not_wake_holds_nothing_for_later(self):
        self.pl.go_to_sleep()
        with mock.patch.object(self.pl, "wake", side_effect=UpnpError("away")), self.assertRaises(UpnpError):
            self.pl.play_tracks([4], 0)
        self.assertEqual(self.pl._waiting, set())
        self.assertTrue(self.pl.play_tracks([4], 0)["playing"])

    def test_next_while_the_device_wakes_up_is_a_step_in_the_album_asked_for(self):
        self.meanwhile(self.pl._new_command)  # a Next waits for the device as well, and comes after
        self.pl.play_tracks([4, 3], 0)
        self.assertEqual(self.tracks(), ([4, 3], 0))

    def test_a_device_that_does_not_wake_is_told_and_keeps_the_queue(self):
        self.pl.go_to_sleep()
        FakeCambridge.stuck = True
        code, s = self.post("/api/player/play", {"track_ids": [4]})
        self.assertEqual((code, s["error"]), (409, "Scripted did not wake up"))
        self.assertEqual(s["queue_length"], 4)

    def test_music_taken_to_a_sleeping_device_wakes_it(self):
        other = logic.ScriptedRenderer(udn="uuid:plain", host="127.0.0.2")
        streammagic._known[other.udn] = False
        src, dst = player.Player(poll=False, udn=other.udn), self.pl
        src.device = other
        player._action_cache[other.udn] = {"SetAVTransportURI", "Play"}
        dst.go_to_sleep()
        src.play_tracks([1], 0)
        FakeCambridge.stuck = True
        with self.assertRaises(UpnpError):
            player.transfer(src, dst, everything=False)
        self.assertTrue(src._playing_ours(), "it does not wake: the music stays where it is")
        FakeCambridge.stuck = False
        self.assertTrue(player.transfer(src, dst, everything=False))
        self.assertTrue(self.dev.on)

    def test_a_sleeping_device_is_chosen_for_the_first_time_and_plays_at_once(self):
        nowhere = player.Player(poll=False, udn="")
        for everything, same in (
            (True, False),
            (False, False),
            (True, True),
            (False, True),
        ):  # one queue for all, or each its own; or it was the page's already
            self.dev.power(False)
            FakeCambridge.asked.clear()
            dst = player.Player(poll=False, udn=self.dev.udn)
            dst.device = self.dev  # chosen, and never asked how it is
            player.transfer(dst if same else nowhere, dst, everything)
            self.assertTrue(dst.state()["standby"])
            dst.play_tracks([1], 0)
            self.assertEqual((FakeCambridge.asked, self.dev.on), (["ON"], True))

    def test_other_brands_have_no_power_button(self):
        other = logic.ScriptedRenderer(udn="uuid:plain", host="127.0.0.2")
        streammagic._known[other.udn] = False
        with renderers._lock:
            renderers._devices[other.udn] = other
        self.addCleanup(lambda: renderers._devices.pop(other.udn, None))
        self.assertEqual(player.powers([other, self.dev]), {other.udn: "", self.dev.udn: "on"})
        code, s = self.post("/api/renderers/power", {"udn": other.udn, "on": False})
        self.assertEqual((code, s["error"]), (409, "Scripted cannot be put to sleep from here"))
        self.assertEqual(self.post("/api/renderers/power", {"udn": "uuid:nobody", "on": True})[0], 409)

    # ── asleep when idle ──

    def idle(self, minutes_ago):
        self.pl._quiet_since = time.time() - minutes_ago * 60

    def test_asleep_after_twenty_minutes_of_nothing(self):
        self.pl.pause()
        self.poll("PAUSED_PLAYBACK", 50)
        self.assertIsNotNone(self.pl._quiet_since, "paused counts as nothing")
        self.idle(19)
        self.pl._step()
        self.assertEqual(FakeCambridge.asked, [], "not yet")
        self.idle(21)
        self.dev.transport = "PAUSED_PLAYBACK"
        self.pl._step()
        s = self.pl.state()
        self.assertEqual((FakeCambridge.asked, s["standby"], s["position"]), (["NETWORK"], True, 50))
        with self.seeks() as seek:
            self.pl.resume()
        seek.assert_called_once_with(50)

    def test_music_or_another_source_keeps_it_awake(self):
        self.idle(60)
        self.poll("PLAYING", 60)
        self.assertIsNone(self.pl._quiet_since, "ours playing")
        self.dev.call(AVT, "Stop")
        aux = {"state": "play", "title": "", "artist": "", "album": "", "art_url": "", "source": "Aux", "position": 0.0, "duration": 0.0, "encoding": ""}
        with mock.patch.object(streammagic, "now_playing", return_value=aux):
            self.pl._step()
            self.idle(60)
            self.pl._step()
        self.assertEqual(FakeCambridge.asked, [], "an input that is on plays")

    def test_the_minutes_per_device_and_never(self):
        code, s = self.post("/api/renderers/idle_sleep", {"udn": self.dev.udn, "minutes": 0})
        self.assertEqual((code, [r["idle_sleep"] for r in s["renderers"] if r["udn"] == self.dev.udn]), (200, [0]))
        self.dev.call(AVT, "Stop")
        self.pl._step()
        self.idle(600)
        self.pl._step()
        self.assertEqual(FakeCambridge.asked, [], "never")
        renderers.set_idle_sleep(self.dev.udn, 10)
        self.idle(11)
        self.pl._step()
        self.assertEqual(FakeCambridge.asked, ["NETWORK"])
        for bad in (5, "20", True, None):
            self.assertEqual(self.post("/api/renderers/idle_sleep", {"udn": self.dev.udn, "minutes": bad})[0], 400, bad)
        self.assertEqual(renderers.idle_sleep("uuid:another"), 20, "20 minutes when nothing was chosen")

    def test_a_device_without_standby_or_with_a_timer_is_left_alone(self):
        self.dev.call(AVT, "Stop")
        self.pl.set_sleep(90)
        self.pl._step()
        self.idle(60)
        self.pl._step()
        self.assertEqual(FakeCambridge.asked, [], "the sleep timer decides")
        self.pl.set_sleep()
        streammagic._known[self.dev.udn] = False
        self.pl._step()
        self.idle(60)
        self.pl._step()
        self.assertEqual(FakeCambridge.asked, [])

    # ── the timer ──

    def test_in_so_many_minutes(self):
        code, s = self.post("/api/player/sleep", {"minutes": 30})
        self.assertEqual((code, s["sleep"]), (200, {"after": "", "left": 1800}))
        self.poll("PLAYING", 60)
        self.assertEqual(FakeCambridge.asked, [], "not yet")
        self.pl.sleep.at = time.time() - 1
        s = self.poll("PLAYING", 70)
        self.assertEqual((FakeCambridge.asked, s["standby"], s["sleep"], s["position"]), (["NETWORK"], True, None, 70))

    def test_off_again_and_bad_values(self):
        self.pl.set_sleep(30)
        self.assertIsNone(self.post("/api/player/sleep", {})[1]["sleep"])
        for bad in ({"minutes": 0.5}, {"minutes": 100000}, {"after": "year"}):
            self.assertEqual(self.post("/api/player/sleep", bad)[0], 400, bad)

    def test_after_the_album_then_play_goes_on_with_the_next(self):
        self.pl.set_sleep(after="album")
        self.poll("PLAYING", 198)
        self.dev.track_ends()
        s = self.poll("PLAYING", 1)
        self.assertEqual((s["index"], s["playing"], FakeCambridge.asked), (1, True, []), "Song 2, the same album, goes on")
        self.assertNotIn(self.pl._item(2)[0], self.dev.own, "Song 3 is not given to the device")
        self.poll("PLAYING", 198)
        self.dev.track_ends()
        s = self.poll("STOPPED", 0)
        self.assertEqual((FakeCambridge.asked, s["standby"], s["sleep"]), (["NETWORK"], True, None))
        self.assertEqual((s["index"], s["track"]["title"], s["position"]), (2, "Song 3", 0), "what Play goes on with")
        self.assertEqual(database.query("SELECT outcome FROM u.listens ORDER BY id DESC LIMIT 1")[0]["outcome"], "finished")
        with self.seeks() as seek:
            s = self.pl.resume()
        self.assertEqual((s["track"]["title"], s["playing"], seek.called), ("Song 3", True, False))

    def test_chosen_when_the_device_already_has_the_next_track(self):
        """The Evo does not give a next track back: it starts it, and is stopped there."""
        self.assertIn(self.pl._item(1)[0], self.dev.own)
        self.pl.set_sleep(after="track")
        self.poll("PLAYING", 198)
        self.dev.uri = self.pl._item(1)[0]  # it goes on by itself
        self.pl._step()
        s = self.pl.state()
        self.assertIn("Stop", self.dev.calls)
        self.assertEqual((FakeCambridge.asked, s["index"], s["playing"]), (["NETWORK"], 1, False))

    def test_after_the_album_whatever_repeats(self):
        self.pl.play_tracks([1, 2], 1)
        self.pl.set_repeat("all")
        self.pl.set_sleep(after="album")
        self.assertIsNone(self.pl._next_pos())
        self.poll("PLAYING", 198)
        s = self.poll("STOPPED", 0)
        self.assertEqual((s["index"], FakeCambridge.asked), (0, ["NETWORK"]), "Play starts the queue again, as repeat does")

    def test_at_the_end_of_the_queue(self):
        self.pl.play_tracks([3, 4], 1)
        self.pl.set_sleep(after="album")
        self.poll("PLAYING", 198)
        self.poll("STOPPED", 0)
        self.assertEqual((self.pl.index, self.pl.ended, FakeCambridge.asked), (1, True, ["NETWORK"]))
        s = self.pl.resume()
        self.assertEqual((s["index"], s["playing"]), (0, True), "the queue from its start, as after any end")

    def test_a_device_without_standby_goes_quiet(self):
        streammagic._known[self.dev.udn] = False
        self.pl.set_sleep(10)
        self.pl.sleep.at = time.time() - 1
        s = self.poll("PLAYING", 70)
        self.assertEqual((FakeCambridge.asked, s["transport"], s["sleep"], s["can_sleep"]), ([], "PAUSED_PLAYBACK", None, False))
        self.dev.calls.clear()
        self.pl.resume()
        self.assertNotIn("SetAVTransportURI", self.dev.calls, "paused only: a Play is enough")

    def test_a_device_that_does_not_answer_is_asked_again_for_a_while(self):
        self.pl.set_sleep(10)
        self.pl.sleep.at = time.time() - 1
        real = self.dev.call
        self.dev.call = lambda st, action, **a: (_ for _ in ()).throw(UpnpError("no answer")) if action == "Pause" else real(st, action, **a)
        s = self.poll("PLAYING", 70)
        self.assertIsNotNone(s["sleep"])
        self.assertIn("no answer", s["error"])
        self.pl.sleep.at = time.time() - 1000
        self.assertIsNone(self.poll("PLAYING", 71)["sleep"], "given up")

    def test_kept_across_a_restart(self):
        self.pl.set_sleep(30)
        self.pl._save_queue()
        at = self.pl.sleep.at
        self.assertEqual(player.Player(queue_file=self.qfile, poll=False).sleep.at, at)
        self.pl.set_sleep(after="album")
        self.pl._save_queue()
        self.assertEqual(player.Player(queue_file=self.qfile, poll=False).sleep.after, "album")
        saved = json.loads(self.qfile.read_text())
        self.qfile.write_text(json.dumps({**saved, "sleep": {"at": time.time() - 3600, "after": ""}}))
        self.assertFalse(player.Player(queue_file=self.qfile, poll=False).sleep.armed, "its hour passed while the server was off: not now")
        self.qfile.write_text(json.dumps({**saved, "sleep": ["nonsense"]}))
        self.assertFalse(player.Player(queue_file=self.qfile, poll=False).sleep.armed)

    def test_it_goes_with_the_music_to_another_device(self):
        other = logic.ScriptedRenderer(udn="uuid:plain", host="127.0.0.2")
        streammagic._known[other.udn] = False
        player._action_cache[other.udn] = {"SetAVTransportURI", "Play"}
        dst = player.Player(poll=False, udn=other.udn)
        dst.device = other
        self.pl.set_sleep(after="album")
        self.assertTrue(player.transfer(self.pl, dst, everything=False))
        self.assertEqual((self.pl.sleep.armed, dst.sleep.after), (False, "album"))

    def test_no_timer_for_a_device_asleep(self):
        self.pl.set_sleep(30)
        self.dev.power(False)
        self.assertIsNone(self.poll("PLAYING", 0)["sleep"], "it sleeps already")
        code, s = self.post("/api/player/sleep", {"minutes": 10})
        self.assertEqual((code, s["error"]), (409, "Scripted is asleep already"))

    def test_another_source_goes_to_sleep_too(self):
        self.pl.external, self.pl.now = True, None
        self.dev.call(AVT, "Stop")
        with mock.patch.object(self.pl, "_poll"):
            self.pl.go_to_sleep()
        self.assertEqual(FakeCambridge.asked, ["NETWORK"])
        self.assertNotIn("Pause", self.dev.calls)


class TimerRulesTest(unittest.TestCase):
    """What is kept of a timer, and what a restart brings back."""

    def setUp(self):
        self.t = sleeptimer.SleepTimer(mock.Mock(repeat="off", index=0))
        p = mock.patch.object(sleeptimer.time, "time", lambda: 10_000.0)
        p.start()
        self.addCleanup(p.stop)

    def test_a_time_or_a_place_that_makes_no_sense_is_refused(self):
        for minutes in (None, 0, 0.5, sleeptimer.MAX_MINUTES + 1):
            with self.assertRaisesRegex(ValueError, "minutes"):
                self.t.set(minutes)
        with self.assertRaisesRegex(ValueError, "after"):
            self.t.set(after="disc")
        self.assertFalse(self.t.armed)
        self.assertIsNone(self.t.json())
        self.assertIsNone(self.t.saved())

    def test_what_was_saved_comes_back_unless_it_makes_no_sense(self):
        for bad in (None, "x", {}, {"at": True}, {"at": "soon", "after": "disc"}):
            self.t.set(5)
            self.t.restore(bad)
            self.assertFalse(self.t.armed, bad)
        self.t.restore({"after": "track"})
        self.assertEqual((self.t.json(), self.t.ends_here()), ({"after": "track", "left": None}, True))
        self.t.restore({"at": 10_060})
        self.assertEqual((self.t.saved(), self.t.due()), ({"at": 10_060.0, "after": ""}, False))
        past = 10_000 - sleeptimer.TRIES - 1
        self.t.restore({"at": past})
        self.assertFalse(self.t.armed)
        self.assertEqual(self.t.saved(), {"at": past, "after": ""}, "the server may start once more")
        self.assertFalse(self.t.due())

    def test_the_album_ends_here_when_the_track_repeats_or_nothing_follows(self):
        self.t.set(after="album")
        self.t.pl.repeat = "one"
        self.assertTrue(self.t.ends_here())
        self.t.pl.repeat = "off"
        self.t.pl._first_there.return_value = None
        self.assertTrue(self.t.ends_here())


if __name__ == "__main__":
    unittest.main()
