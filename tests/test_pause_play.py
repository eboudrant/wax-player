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

    def call(self, service_type, action, **args):
        if action in ("Pause", "Play"):
            self.told.append(action)
            if (self.transport == "PLAYING") == (action == "Play"):
                raise UpnpError(f"{action} failed: Transition not available 701", "701")
        if action == "Pause":
            self.transport = "PAUSED_PLAYBACK"
            if self.refuses_but_does:
                raise UpnpError("Pause failed", "501")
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

    # ── our own music ──

    def test_twice(self):
        for _ in range(2):
            self.assertFalse(self.pl.pause()["playing"])
        for _ in range(2):
            self.assertTrue(self.pl.resume()["playing"])
        self.assertEqual(self.dev.told, ["Pause", "Play"])

    def test_its_own_api_still_says_it_plays(self):
        self.dev.lags = "play"
        s = self.pl.pause()
        self.assertEqual((s["external"], s["playing"]), (False, False), "our own pause is not another source")
        self.pl.pause()
        self.assertTrue(self.pl.resume()["playing"])
        self.assertEqual(self.dev.told, ["Pause", "Play"])

    def test_upnp_still_says_it_is_paused(self):
        self.pl.pause()
        real = self.dev.call

        def late(service_type, action, **args):
            return {"CurrentTransportState": "PAUSED_PLAYBACK"} if action == "GetTransportInfo" else real(service_type, action, **args)

        with mock.patch.object(self.dev, "call", late):
            self.assertFalse(self.pl.resume()["external"])
        self.pl.pause()
        self.assertEqual(self.dev.told, ["Pause", "Play", "Pause"])

    def test_a_pause_that_is_needed_is_never_left_out(self):
        self.pl.pause()
        self.dev.transport = "PLAYING"  # its remote, a moment ago: we have not seen it
        self.pl.pause()
        self.assertEqual((self.dev.told, self.dev.transport), (["Pause", "Pause"], "PAUSED_PLAYBACK"))
        self.dev.transport = "PLAYING"
        self.pl._poll()
        self.dev.transport = "PAUSED_PLAYBACK"
        self.pl.resume()
        self.assertEqual((self.dev.told[2:], self.dev.transport), (["Play"], "PLAYING"))

    def test_paused_on_the_device_while_we_think_it_plays(self):
        self.dev.transport = "PAUSED_PLAYBACK"
        self.assertFalse(self.pl.pause()["playing"])
        self.assertEqual(self.dev.told, ["Pause"], "sent, refused, and as wanted: no error")

    def test_refused_but_done(self):
        self.dev.refuses_but_does = True
        self.assertFalse(self.pl.pause()["playing"])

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
        self.pl.resume()
        self.assertEqual(self.dev.told, ["Pause", "Play"])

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
        self.assertEqual(self.dev.told, ["own pause", "own play"])

    def test_the_radio_started_again_on_the_device(self):
        self.radio("pause")
        self.dev.source = "play"
        self.pl.pause()
        self.assertEqual(self.dev.told, ["own pause"])

    def test_another_source_over_our_paused_track(self):
        self.pl.pause()
        self.dev.source = "play"
        self.pl._poll()
        self.assertFalse(self.pl.state()["external"], "not yet")
        now = time.time()
        with mock.patch.object(time, "time", lambda: now + player.TAKES_OVER + 0.1):
            self.pl._poll()
            self.assertTrue(self.pl.state()["external"])
            self.dev.told.clear()
            self.pl.pause()
        self.assertEqual(self.dev.told, ["own pause"])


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
