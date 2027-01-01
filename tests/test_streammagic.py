"""Cambridge StreamMagic's local API (server/streammagic.py): what is asked of a device and what its answers mean. No network."""

import json
import unittest
import urllib.error
from unittest import mock

from server import streammagic
from server.upnp.device import Device, UpnpError


class Case(unittest.TestCase):
    def setUp(self):
        for name in ("_known", "_volume_off", "_ask_again"):
            self.patch(name, {})
        self.dev = Device("http://192.168.1.4:8050/d.xml", "uuid:evo", "Evo", "Cambridge", "Evo", "", {})
        self.now = 1000.0
        self.asked = []
        self.answers = {"system/info": {"data": {"udn": "x"}}}
        self.patch("http_get", self.http_get)
        p = mock.patch.object(streammagic.time, "time", lambda: self.now)
        p.start()
        self.addCleanup(p.stop)

    def patch(self, name, value):
        p = mock.patch.object(streammagic, name, value)
        p.start()
        self.addCleanup(p.stop)

    def http_get(self, url, timeout=0):
        path = url.split("/smoip/", 1)[1]
        self.asked.append(path)
        answer = self.answers.get(path.split("?")[0], {})
        if isinstance(answer, BaseException):
            raise answer
        return answer if isinstance(answer, bytes) else json.dumps(answer).encode()

    def say(self, path, data):
        self.answers[path] = {"data": data}


def http_error(code):
    return urllib.error.HTTPError("http://192.168.1.4", code, "no", None, None)


class SupportedTest(Case):
    def test_where_it_is_asked(self):
        self.assertEqual(streammagic._base(self.dev), "http://192.168.1.4")
        with mock.patch.object(streammagic, "PORT", 8123):
            self.assertEqual(streammagic._base(self.dev), "http://192.168.1.4:8123")

    def test_what_says_that_a_device_has_it(self):
        self.assertFalse(streammagic.supported(None))
        self.assertFalse(streammagic.known(None))
        self.assertFalse(streammagic.known(self.dev), "nothing asked yet")
        self.assertTrue(streammagic.supported(self.dev))
        self.assertTrue(streammagic.supported(self.dev))
        self.assertTrue(streammagic.known(self.dev))
        self.assertEqual(self.asked, ["system/info"])

    def test_a_refusal_for_now_is_not_a_no(self):
        for error in (http_error(503), urllib.error.URLError(TimeoutError()), ConnectionResetError()):
            streammagic._ask_again.clear()
            self.answers["system/info"] = error
            with self.subTest(error=error):
                self.assertFalse(streammagic.supported(self.dev))
                self.assertEqual((streammagic._known, streammagic._ask_again), ({}, {"uuid:evo": 1000.0 + streammagic.ASK_AGAIN}))

    def test_asked_again_only_after_a_while(self):
        self.answers["system/info"] = TimeoutError()
        self.assertFalse(streammagic.supported(self.dev))
        self.now += streammagic.ASK_AGAIN - 1
        self.assertFalse(streammagic.supported(self.dev))
        self.assertEqual(len(self.asked), 1)

    def test_something_else_there_is_a_no(self):
        for answer in (http_error(404), urllib.error.URLError(ConnectionRefusedError()), UpnpError("not http"), b"<html>", {"data": 5}, [1]):
            streammagic._known.clear()
            self.answers["system/info"] = answer
            with self.subTest(answer=answer):
                self.assertFalse(streammagic.supported(self.dev))
                self.assertEqual(streammagic._known, {"uuid:evo": False})


class ReadTest(Case):
    def test_the_firmware(self):
        self.say("system/info", {"versions": [1, {"component": "other"}, {"component": "service-pack", "version": "v2.1"}]})
        self.assertEqual(streammagic.firmware(self.dev), "v2.1")
        for versions in ([{"component": "service-pack"}], [], "v1", None):
            self.say("system/info", {"versions": versions})
            self.assertEqual(streammagic.firmware(self.dev), "", versions)
        self.answers["system/info"] = OSError()
        self.assertEqual(streammagic.firmware(self.dev), "")
        streammagic._known[self.dev.udn] = False
        self.asked.clear()
        self.assertEqual(streammagic.firmware(self.dev), "")
        self.assertEqual(self.asked, [])

    def test_the_zone(self):
        self.say("zone/state", {"power": False, "volume_db": -20, "volume_percent": 33.0})
        self.assertEqual(streammagic.zone(self.dev), {"standby": True, "volume_db": -20.0, "volume_percent": 33})
        self.assertTrue(streammagic.standby(self.dev))
        self.assertFalse(streammagic.is_on(self.dev))
        for db in (-121, 31, "loud", True, None):
            self.say("zone/state", {"volume_db": db, "volume_percent": True, "power": "on"})
            self.assertEqual(streammagic.zone(self.dev), {"standby": False, "volume_db": None, "volume_percent": None}, db)
            self.assertIsNone(streammagic.is_on(self.dev))

    def test_a_device_that_does_not_say(self):
        for answer in (OSError(), b"{", [1], {"data": [1]}):
            self.answers["zone/state"] = answer
            with self.subTest(answer=answer):
                self.assertEqual(streammagic.zone(self.dev), {"standby": False, "volume_db": None, "volume_percent": None})
                self.assertIsNone(streammagic.is_on(self.dev))
        self.assertFalse(streammagic.volume_off(self.dev))

    def test_the_volume_is_off_only_when_it_says_both(self):
        for state, off in (
            ({"pre_amp_mode": False}, True),
            ({"pre_amp_mode": False, "volume_percent": 10}, False),
            ({"pre_amp_mode": True}, False),
            ({}, False),
        ):
            self.say("zone/state", state)
            streammagic.zone(self.dev)
            self.assertEqual(streammagic.volume_off(self.dev), off, state)

    def test_what_plays(self):
        md = {"name": "Spotify", "playback_source": "Connect", "title": "T", "artist": "A", "album": "B", "art_url": "u", "duration": "200"}
        self.say("zone/play_state", {"state": "play", "position": 12, "metadata": {**md, "encoding": "OGG"}})
        self.assertEqual(
            streammagic.now_playing(self.dev),
            {"state": "play", "title": "T", "artist": "A", "album": "B", "art_url": "u", "source": "Spotify · Connect",
             "position": 12.0, "duration": 200.0, "encoding": "OGG"},
        )  # fmt: skip

    def test_the_source_is_not_said_twice(self):
        for md, source in (
            ({"source": "AirPlay"}, "AirPlay"),
            ({"playback_source": "Radio"}, "Radio"),
            ({"name": "Radio One", "playback_source": "Radio"}, "Radio One"),
            ({}, ""),
        ):
            self.say("zone/play_state", {"metadata": md})
            self.assertEqual(streammagic.now_playing(self.dev)["source"], source, md)

    def test_answers_that_make_no_sense(self):
        self.say("zone/play_state", {"position": -3, "metadata": "x"})
        got = streammagic.now_playing(self.dev)
        self.assertEqual((got["position"], got["duration"], got["title"], got["state"]), (0.0, 0.0, "", ""))
        self.say("zone/play_state", {"position": "soon", "metadata": {"station": "FM", "duration": []}})
        got = streammagic.now_playing(self.dev)
        self.assertEqual((got["position"], got["duration"], got["title"]), (0.0, 0.0, "FM"))
        self.answers["zone/play_state"] = OSError()
        self.assertIsNone(streammagic.now_playing(self.dev))
        streammagic._known[self.dev.udn] = False
        self.assertIsNone(streammagic.now_playing(self.dev))


class SendTest(Case):
    def test_a_button(self):
        streammagic.control(self.dev, "next")
        self.assertEqual(self.asked[-1], "zone/play_control?action=next")
        with self.assertRaisesRegex(ValueError, "unknown action reboot"):
            streammagic.control(self.dev, "reboot")
        self.assertEqual(len(self.asked), 2, "nothing sent for it")

    def test_a_button_that_is_not_taken(self):
        self.answers["zone/play_control"] = http_error(409)
        for action, words in (("previous", "the previous track"), ("pause", "pause")):
            with self.assertRaisesRegex(UpnpError, f"Evo refused {words} for what it plays now") as e:
                streammagic.control(self.dev, action)
            self.assertEqual(e.exception.status, 409)
        self.answers["zone/play_control"] = TimeoutError("timed out")
        with self.assertRaisesRegex(UpnpError, "Evo did not take pause: timed out"):
            streammagic.control(self.dev, "pause")
        streammagic._known[self.dev.udn] = False
        with self.assertRaisesRegex(UpnpError, "cannot be controlled"):
            streammagic.control(self.dev, "pause")

    def test_the_volume(self):
        for volume, sent in ((30, 30), (140, 100), (-2, 0), ("12", 12)):
            streammagic.set_volume(self.dev, volume)
            self.assertEqual(self.asked[-1], f"zone/state?volume_percent={sent}")
        self.answers["zone/state"] = OSError("no route")
        with self.assertRaisesRegex(UpnpError, "Evo did not take the volume: no route"):
            streammagic.set_volume(self.dev, 10)


class PowerTest(Case):
    def sleep(self, seconds):
        self.now += seconds
        self.slept.append(seconds)
        if self.after and len(self.slept) == self.after[0]:
            self.say("zone/state", {"power": self.after[1]})

    def setUp(self):
        super().setUp()
        self.slept, self.after = [], None
        p = mock.patch.object(streammagic.time, "sleep", self.sleep)
        p.start()
        self.addCleanup(p.stop)

    def test_returns_once_the_device_says_so(self):
        self.say("zone/state", {"power": False})
        self.after = (3, True)
        streammagic.set_power(self.dev, True)
        self.assertIn("system/power?power=ON", self.asked)
        self.assertEqual(len(self.slept), 3)
        self.say("zone/state", {"power": False})
        streammagic.set_power(self.dev, False)
        self.assertIn("system/power?power=NETWORK", self.asked)

    def test_a_device_that_does_not_do_it(self):
        self.say("zone/state", {"power": True})
        with self.assertRaisesRegex(UpnpError, "^Evo did not go to sleep$"):
            streammagic.set_power(self.dev, False)
        self.assertAlmostEqual(sum(self.slept), streammagic.POWER_TAKES, delta=0.4)

    def test_a_device_that_does_not_answer(self):
        self.answers["system/power"] = OSError("gone")
        with self.assertRaisesRegex(UpnpError, "Evo did not wake up: gone"):
            streammagic.set_power(self.dev, True)
        self.assertEqual(self.slept, [])

    def test_a_device_that_cannot_sleep(self):
        streammagic._known[self.dev.udn] = False
        with self.assertRaisesRegex(UpnpError, "Evo cannot be put to sleep from here"):
            streammagic.set_power(self.dev, False)
        self.assertEqual(self.asked, [])


if __name__ == "__main__":
    unittest.main()
