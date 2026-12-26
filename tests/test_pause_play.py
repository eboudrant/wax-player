"""Pause and Play on a device with two APIs (UPnP, which our music comes by, and its own) that refuses what makes no sense. A client that
paused, and again a moment later, was told "HTTP Error 400"."""

import time
import unittest
from unittest import mock

import test_player_logic as logic

from server import otherserver, player, streammagic
from server.upnp.device import UpnpError


class Strict(logic.ScriptedRenderer):
    """Refuses to pause what is paused and to play what plays, on both APIs. Its own one refuses everything for music sent by UPnP."""

    def __init__(self):
        super().__init__(udn="uuid:strict")
        self.lags = None  # what its own API still says a moment after a change
        self.source = None  # another source: its state
        self.told: list[str] = []
        self.refuses_but_does = False
        self.late = None  # what UPnP still says of its state

    def call(self, service_type, action, **args):
        if action in ("Pause", "Play"):
            self.told.append(action)
            if (self.transport == "PLAYING") == (action == "Play"):
                raise UpnpError(f"{action} failed: Transition not available 701", "701")
        if action == "Pause":
            self.transport = "PAUSED_PLAYBACK"
            if self.refuses_but_does:
                raise UpnpError("Pause failed", "501")
        if action == "GetTransportInfo" and self.late:
            return {"CurrentTransportState": self.late}
        return super().call(service_type, action, **args)

    def now(self, dev):
        state = self.source or self.lags or {"PLAYING": "play", "PAUSED_PLAYBACK": "pause"}.get(self.transport, "stop")
        return {"state": state, "title": "T", "artist": "", "album": "", "art_url": "", "source": "S", "position": 1.0, "duration": 0.0, "encoding": ""}

    def control(self, dev, action):
        self.told.append(f"own {action}")
        if not self.source or self.source == {"pause": "pause", "play": "play"}[action]:
            raise UpnpError(f"Strict refused {action} for what it plays now", "400")
        self.source = action


class PausePlayTest(logic.PlayerLogicTest):
    def setUp(self):
        self.dev = Strict()
        for p in (
            mock.patch.dict(streammagic._known, {self.dev.udn: True}),
            mock.patch.object(streammagic, "now_playing", self.dev.now),
            mock.patch.object(streammagic, "control", self.dev.control),
            mock.patch.object(streammagic, "zone", return_value={"standby": False, "volume_db": None, "volume_percent": None}),
            mock.patch.object(player, "LOOK_AGAIN", (0, 0)),
        ):
            p.start()
            self.addCleanup(p.stop)
        with logic.renderers._lock:
            logic.renderers._devices[self.dev.udn] = self.dev
        player._action_cache[self.dev.udn] = {"SetAVTransportURI", "Play"}
        self.pl = player.Player(poll=False)
        self.pl.select(self.dev.udn)
        self.dev.transport = "STOPPED"
        self.pl.play_tracks([1, 2, 3], 0)
        self.poll("PLAYING", 20)
        self.dev.told.clear()
        self.settled()

    def settled(self):
        """Some seconds later: the last command is over, and both APIs would say the same."""
        self.pl._said, self.pl._switched_at = (self.pl._said[0], 0.0), 0.0

    # ── our own music ──

    def test_twice(self):
        for _ in range(2):
            self.assertFalse(self.pl.pause()["playing"])
        for _ in range(2):
            self.assertTrue(self.pl.resume()["playing"])
        self.assertEqual(self.dev.told, ["Pause", "Pause", "Play", "Play"], "always sent: the device knows best")

    def test_its_own_api_still_says_it_plays(self):
        self.dev.lags = "play"
        s = self.pl.pause()
        self.assertEqual((s["external"], s["playing"]), (False, False), "our own pause is not another source")
        self.pl.pause()
        self.assertTrue(self.pl.resume()["playing"])
        self.assertEqual(self.dev.told, ["Pause", "Pause", "Play"])

    def test_upnp_still_says_it_is_paused(self):
        """Its answer is late after a Play: a pause then is sent all the same."""
        self.pl.pause()
        self.dev.late = "PAUSED_PLAYBACK"
        self.assertFalse(self.pl.resume()["external"])
        self.pl.pause()
        self.assertEqual((self.dev.told, self.dev.transport), (["Pause", "Play", "Pause"], "PAUSED_PLAYBACK"))

    def test_a_track_just_started_and_the_device_still_says_stopped(self):
        self.dev.late = self.dev.transport = "STOPPED"
        self.pl.play_tracks([1, 2, 3], 0)
        self.pl._poll()
        self.pl.pause()
        self.assertEqual(self.dev.transport, "PAUSED_PLAYBACK")

    def test_refused_right_after_a_play_the_devices_word_is_not_enough(self):
        self.pl.pause()
        self.pl.resume()
        self.dev.late = "PAUSED_PLAYBACK"
        with mock.patch.object(self.dev, "call", side_effect=self.refusing(self.dev.call)), self.assertRaises(UpnpError):
            self.pl.pause()

    def test_refused_right_after_a_start(self):
        self.dev.transport = "STOPPED"
        self.pl.play_tracks([1, 2, 3], 0)
        self.dev.late = "STOPPED"
        with mock.patch.object(self.dev, "call", side_effect=self.refusing(self.dev.call)), self.assertRaises(UpnpError):
            self.pl.pause()

    def test_a_poll_from_before_a_refused_pause_is_out_of_date(self):
        real, told = self.dev.call, []

        def call(service_type, action, **args):
            answer = real(service_type, action, **args)
            if action == "GetTransportInfo" and not told:
                told.append(True)
                self.dev.transport = "PAUSED_PLAYBACK"  # its remote, and then a client says it too
                self.pl.pause()
            return answer

        with mock.patch.object(self.dev, "call", call):
            self.pl._poll()
        self.assertFalse(self.pl.state()["playing"])

    def test_the_moment_is_short(self):
        self.assertLessEqual(player.SETTLES, 5, "an input switched on right after a pause is shown that much later")

    def test_a_pause_that_is_needed_is_never_left_out(self):
        self.pl.pause()
        self.dev.transport = "PLAYING"  # its remote, a moment ago: we have not seen it
        self.pl.pause()
        self.assertEqual((self.dev.told, self.dev.transport), (["Pause", "Pause"], "PAUSED_PLAYBACK"))

    def test_paused_on_the_device_while_we_think_it_plays(self):
        self.dev.transport = "PAUSED_PLAYBACK"
        self.assertFalse(self.pl.pause()["playing"])

    def test_refused_but_done(self):
        self.dev.refuses_but_does = True
        self.assertFalse(self.pl.pause()["playing"])

    def test_paused_between_two_tracks(self):
        self.pl.last_playing_position = self.pl.duration
        self.dev.transport = "STOPPED"
        self.pl.pause()
        self.pl._poll()
        self.assertEqual((self.dev.told, self.pl.state()["playing"]), (["Pause"], False), "the next track does not start")

    def test_play_on_what_plays_keeps_whose_music_it_is(self):
        before = [e.by for e in self.pl.queue]
        with mock.patch.object(player.profiles, "current", return_value="zed"), mock.patch.object(player.profiles, "chosen", side_effect=lambda p: p):
            self.pl.resume()
        self.assertEqual([e.by for e in self.pl.queue], before)

    def test_a_slow_device_is_not_asked_for_ever(self):
        asked = []
        with mock.patch.object(player, "LOOK_SECONDS", -1), mock.patch.object(self.pl, "_file_state", side_effect=lambda: asked.append(1) or "PLAYING"):
            with mock.patch.object(self.dev, "call", side_effect=self.refusing(self.dev.call)), self.assertRaises(UpnpError):
                self.pl.pause()
        self.assertEqual(len(asked), 1)

    def test_a_refusal_that_matters_is_said(self):
        with mock.patch.object(self.dev, "call", side_effect=self.refusing(self.dev.call)), self.assertRaisesRegex(UpnpError, "Pause failed"):
            self.pl.pause()

    @staticmethod
    def refusing(real):
        def call(service_type, action, **args):
            if action == "Pause":
                raise UpnpError("Pause failed: Action failed 501", "501")
            return real(service_type, action, **args)

        return call

    def test_a_device_that_does_not_answer_is_not_asked_again(self):
        asked = []

        def silent(service_type, action, **args):
            asked.append(action)
            raise UpnpError("Strict unreachable")

        with mock.patch.object(self.dev, "call", silent), self.assertRaisesRegex(UpnpError, "unreachable"):
            self.pl.pause()
        self.assertEqual(asked, ["Pause"])

    def test_a_file_that_is_not_in_the_queue_any_more(self):
        self.dev.uri = "http://127.0.0.1:8780/media/99.flac?e=99"
        self.pl._poll()
        self.assertTrue(self.pl.state()["external"])
        self.pl.pause()
        self.pl.pause()
        self.settled()
        self.pl._poll()
        owners = [e.by for e in self.pl.queue]
        with mock.patch.object(player.profiles, "current", return_value="zed"), mock.patch.object(player.profiles, "chosen", side_effect=lambda p: p):
            self.pl.resume()
        self.assertEqual(self.dev.told, ["Pause", "Pause", "Play"])
        self.assertEqual([e.by for e in self.pl.queue], owners, "not our queue: it stays with who made it")

    def test_the_radio_over_a_file_that_is_not_in_the_queue(self):
        self.dev.uri, self.dev.transport = "http://127.0.0.1:8780/media/99.flac?e=99", "PAUSED_PLAYBACK"
        self.dev.source = "play"
        self.pl._poll()
        self.pl.pause()
        self.pl.resume()
        self.assertEqual(self.dev.told, ["own pause", "own play"], "the radio again, not the old file under it")

    def test_the_music_of_another_server_that_does_not_answer(self):
        self.dev.uri = "http://192.0.2.9:8780/media/7.flac?e=3"
        with mock.patch.object(otherserver, "follow", return_value=None):
            self.pl._poll()
            self.pl.pause()
            self.pl.resume()
        self.assertEqual(self.dev.told, ["Pause", "Play"])

    def test_the_answer_does_not_wait_for_the_questions(self):
        asked = []
        real = self.dev.call

        def call(service_type, action, **args):
            asked.append(action)
            return real(service_type, action, **args)

        with mock.patch.object(self.dev, "call", call):
            s = self.pl.pause()
        self.assertEqual((asked, s["playing"], s["transport"]), (["Pause"], False, "PAUSED_PLAYBACK"))
        self.assertTrue(self.pl._wake.is_set(), "the poll comes right after")
        self.assertAlmostEqual(s["position"], 20, delta=2)

    def test_put_right_when_the_device_says_otherwise(self):
        self.pl.pause()
        self.dev.transport = "PLAYING"
        self.pl._poll()
        self.assertTrue(self.pl.state()["playing"])

    def test_a_poll_from_before_the_pause_does_not_undo_it(self):
        real, late = self.dev.call, []

        def call(service_type, action, **args):
            answer = real(service_type, action, **args)
            if action == "GetTransportInfo" and not late:
                late.append(True)
                self.pl.pause()
            return answer

        with mock.patch.object(self.dev, "call", call):
            self.pl._poll()
        self.assertFalse(self.pl.state()["playing"])

    def test_paused_right_after_another_track_was_picked(self):
        self.poll("PLAYING", 150)
        self.dev.transport = "STOPPED"
        self.pl.play_tracks([1, 2, 3], 2)
        self.assertLess(self.pl.pause()["position"], 5, "not the place in the track before")

    # ── another source ──

    def radio(self, state):
        self.dev.transport, self.dev.uri, self.dev.source = "STOPPED", "", state
        self.pl._poll()
        self.assertTrue(self.pl.state()["external"])

    def test_the_radio_twice(self):
        self.radio("play")
        for _ in range(2):
            self.pl.pause()
        for _ in range(2):
            self.pl.resume()
        self.assertEqual(self.dev.told, ["own pause", "own pause", "own play", "own play"])

    def test_the_radio_started_again_on_the_device(self):
        self.radio("pause")
        self.dev.source = "play"
        self.pl.pause()
        self.assertEqual(self.dev.told, ["own pause"])

    def test_another_source_over_our_paused_track(self):
        self.pl.pause()
        self.dev.source = "play"
        self.pl._poll()
        self.assertFalse(self.pl.state()["external"], "right after our own pause: not yet")
        now = time.time()
        with mock.patch.object(time, "time", lambda: now + player.SETTLES + 0.1):
            self.pl._poll()
            self.assertTrue(self.pl.state()["external"])
            self.dev.told.clear()
            self.pl.pause()
        self.assertEqual(self.dev.told, ["own pause"])

    def test_a_hiccup_of_the_other_source(self):
        """One "buffering" or a missed answer: it is the other source again with the next answer."""
        self.pl.pause()
        self.settled()
        self.dev.source = "play"
        self.pl._poll()
        for now in ({**self.dev.now(None), "state": "buffering"}, None):
            with mock.patch.object(streammagic, "now_playing", return_value=now):
                self.pl._poll()
            self.pl._poll()
            self.assertTrue(self.pl.state()["external"], now)

    def test_the_radio_switched_on_at_the_end_of_a_track(self):
        self.pl.last_playing_position = self.pl.duration
        for just_resumed in (False, True):
            self.pl._switched_at = time.time() if just_resumed else 0.0
            self.pl.was_playing = True
            self.dev.transport, self.dev.source = "STOPPED", "play"
            with mock.patch.object(self.pl, "_play_at") as start:
                self.pl._poll()
            start.assert_not_called()


class WordsTest(unittest.TestCase):
    def test_a_refusal_in_plain_words(self):
        dev = logic.ScriptedRenderer(udn="uuid:words")
        no = streammagic.urllib.error.HTTPError("http://x", 400, "Bad Request", None, None)
        self.addCleanup(no.close)
        with mock.patch.dict(streammagic._known, {dev.udn: True}), mock.patch.object(streammagic, "http_get", side_effect=no):
            for action, words in (("pause", "Scripted refused pause for what it plays now"), ("next", "Scripted refused the next track for what it plays now")):
                with self.assertRaises(UpnpError) as e:
                    streammagic.control(dev, action)
                self.assertEqual(str(e.exception), words)


for _name in dir(logic.PlayerLogicTest):  # its library and its tidying up are used here, not its tests
    if _name.startswith("test_"):
        setattr(PausePlayTest, _name, None)


if __name__ == "__main__":
    unittest.main()
