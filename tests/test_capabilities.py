"""What a device can do, and what of it is on now (server/capabilities.py): a volume turned off in the device's settings
(StreamMagic says so), one that is refused, one that takes a change and does nothing, and no volume at all."""

import time
import unittest
from unittest import mock

import test_player_logic as logic

from server import capabilities, player, renderers, streammagic
from server.upnp.device import CM, RC, Service, UpnpError


class VolumeDevice(logic.ScriptedRenderer):
    """A volume that follows, refuses ("refuses") or is fixed ("fixed")."""

    def __init__(self, udn, kind="follows"):
        super().__init__(udn=udn)
        self.kind, self.level = kind, 30

    def call(self, service_type, action, **args):
        if action == "SetVolume":
            self.calls.append(action)
            if self.kind == "refuses":
                raise UpnpError("SetVolume failed: Action Failed 501", "501")
            if self.kind == "gone":
                raise UpnpError("Scripted unreachable: timed out")
            if self.kind == "follows":
                self.level = args["DesiredVolume"]
            return {}
        if action == "GetVolume":
            return {"CurrentVolume": str(self.level)}
        return super().call(service_type, action, **args)


class VolumeTest(unittest.TestCase):
    def player(self, kind):
        dev = VolumeDevice(f"uuid:cap-{self._testMethodName}", kind)
        streammagic._known[dev.udn] = False
        self.addCleanup(streammagic._known.pop, dev.udn, None)
        self.addCleanup(capabilities.try_volume_again, dev.udn)
        pl = player.Player(poll=False)
        pl.device = dev
        pl.poll_once()
        self.assertTrue(pl.state()["can_volume"])
        return pl, dev

    def later(self, pl):
        """The poll some seconds after a volume change."""
        if pl._volume_asked:
            asked, before, at = pl._volume_asked
            pl._volume_asked = (asked, before, at - player.VOLUME_FOLLOWS)
        pl.poll_once()

    def test_a_volume_that_follows_stays(self):
        pl, dev = self.player("follows")
        for v in (20, 25, 25, 40):
            pl.set_volume(v)
            self.later(pl)
        self.assertEqual((dev.level, pl.state()["can_volume"]), (40, True))

    def test_a_refusal_takes_the_volume_away_until_tried_again(self):
        pl, dev = self.player("refuses")
        with self.assertRaisesRegex(UpnpError, "turned off in the settings"):
            pl.set_volume(20)
        self.assertFalse(pl.state()["can_volume"])
        self.assertEqual(capabilities.of(dev)["volume"], "refused")
        self.assertEqual(capabilities.of(dev)["levelling"], "volume")
        asked = dev.calls.count("SetVolume")
        with self.assertRaises(UpnpError):
            pl.set_volume(20)
        self.assertEqual(dev.calls.count("SetVolume"), asked, "not sent again")
        capabilities.try_volume_again(dev.udn)
        self.assertTrue(pl.state()["can_volume"])

    def test_no_answer_is_not_a_refusal(self):
        pl, _ = self.player("gone")
        with self.assertRaises(UpnpError):
            pl.set_volume(20)
        self.assertTrue(pl.state()["can_volume"])

    def test_a_fixed_volume_is_noticed_the_second_time(self):
        pl, _ = self.player("fixed")
        pl.set_volume(20)
        self.assertTrue(pl.state()["can_volume"], "it may only be slow")
        self.later(pl)
        self.assertTrue(pl.state()["can_volume"], "once says nothing")
        pl.set_volume(10)
        self.later(pl)
        self.assertFalse(pl.state()["can_volume"])

    def test_a_day_later_it_is_tried_again(self):
        _, dev = self.player("fixed")
        capabilities.volume_refused(dev.udn)
        self.assertEqual(capabilities.volume_off(dev), "refused")
        with mock.patch.object(capabilities.time, "time", return_value=time.time() + capabilities.REFUSED_FOR + 1):
            self.assertEqual(capabilities.volume_off(dev), "")

    def test_no_volume_service(self):
        _, dev = self.player("follows")
        del dev.services[RC]
        self.assertEqual(capabilities.volume_off(dev), "none")
        self.assertEqual(capabilities.volume_off(None), "none")


class StreamMagicVolumeTest(unittest.TestCase):
    """zone/state as a CXN100 gives it with its volume turned off in its settings, then on."""

    OFF = {"power": True, "pre_amp_mode": False, "pre_amp_state": "disabled_user", "cbus": "off"}
    ON = {"power": True, "pre_amp_mode": True, "pre_amp_state": "on", "volume_percent": 11, "volume_db": -58}

    def setUp(self):
        self.dev = logic.ScriptedRenderer(udn="uuid:cap-sm")
        streammagic._known[self.dev.udn] = True
        self.state = self.OFF
        patch = mock.patch.object(streammagic, "_get", lambda dev, path: dict(self.state) if path == "zone/state" else {})
        patch.start()
        self.addCleanup(patch.stop)
        self.addCleanup(streammagic._known.pop, self.dev.udn, None)
        self.addCleanup(streammagic._volume_off.pop, self.dev.udn, None)
        self.pl = player.Player(poll=False)
        self.pl.device = self.dev

    def test_off_then_on_again_in_the_device(self):
        self.pl.poll_once()
        self.assertFalse(self.pl.state()["can_volume"])
        self.assertEqual(capabilities.of(self.dev)["volume"], "off")
        self.assertEqual(capabilities.levelling_off(self.dev), "volume")
        with mock.patch.object(streammagic, "set_volume") as sent, self.assertRaisesRegex(UpnpError, "turned off in the settings"):
            self.pl.set_volume(20)
        sent.assert_not_called()
        self.state = self.ON
        self.pl.poll_once()
        self.assertTrue(self.pl.state()["can_volume"], "noticed at the next poll")
        self.assertEqual(capabilities.levelling_off(self.dev), "")

    def test_known_without_a_player(self):
        self.assertTrue(streammagic.is_on(self.dev))  # what the list of devices asks
        self.assertEqual(capabilities.volume_off(self.dev), "off")


class ListsTest(unittest.TestCase):
    def test_what_the_lists_say(self):
        dev = logic.ScriptedRenderer(udn="uuid:cap-lists")
        streammagic._known[dev.udn] = False
        self.addCleanup(streammagic._known.pop, dev.udn, None)
        dev.services[CM] = Service(CM, "", "")
        sink = "http-get:*:audio/x-flac:*,http-get:*:audio/mpeg:DLNA.ORG_PN=MP3,http-get:*:audio/L16;rate=44100:*"
        actions = {RC: {"GetVolume"}, "avt": {"Play", "Seek"}}
        with (
            mock.patch.object(capabilities, "action_names", lambda d, t: actions.get(t, actions["avt"])),
            mock.patch.object(dev, "call", return_value={"Sink": sink}) as asked,
        ):
            capabilities.look(dev)
            capabilities.look(dev)
            self.assertEqual(asked.call_count, 1, "asked once")
        c = capabilities.of(dev)
        self.assertEqual((c["volume"], c["gapless"], c["seek"], c["formats"]), ("none", False, True, ["flac", "mp3"]))
        self.assertEqual(c["levelling"], "volume")

    def test_a_device_that_does_not_tell_its_db_is_not_levelled(self):
        dev = logic.ScriptedRenderer(udn="uuid:cap-nodb")
        streammagic._known[dev.udn] = False
        self.addCleanup(streammagic._known.pop, dev.udn, None)
        with mock.patch.object(renderers, "tells_db", return_value=False):
            self.assertEqual(capabilities.levelling_off(dev), "db")


class LookTest(unittest.TestCase):
    def setUp(self):
        for name in ("_facts", "_look_at", "_refused", "_missed"):
            p = mock.patch.object(capabilities, name, {})
            p.start()
            self.addCleanup(p.stop)
        self.dev = logic.ScriptedRenderer(udn="uuid:cap-look")
        self.dev.services[CM] = Service(CM, "", "")
        streammagic._known[self.dev.udn] = False
        self.addCleanup(streammagic._known.pop, self.dev.udn, None)
        self.lists = {"rc": {"SetVolume"}, "avt": {"Play", "SetNextAVTransportURI"}}
        self.sink = "http-get:*:audio/flac:*"

    def look(self, dev=None):
        dev = dev or self.dev

        def call(service_type, action, **args):
            if isinstance(self.sink, Exception):
                raise self.sink
            return {"Sink": self.sink} if self.sink is not None else {}

        names = lambda d, t: self.lists["rc" if t == RC else "avt"]  # noqa: E731
        with mock.patch.object(capabilities, "action_names", side_effect=names) as asked, mock.patch.object(dev, "call", call):
            capabilities.look(dev)
        return asked.call_count

    def formats(self, sink):
        capabilities._look_at.clear()
        capabilities._facts.clear()
        self.sink = sink
        self.look()
        return capabilities.of(self.dev)["formats"]

    def test_the_formats_a_device_says(self):
        self.assertEqual(self.formats("http-get:*:*:*"), list(capabilities.FORMATS))
        self.assertEqual(self.formats("http-get:*:audio/*:*"), list(capabilities.FORMATS))
        self.assertEqual(self.formats("http-get:*:AUDIO/WAV;x=1:*,junk"), ["wav"])
        self.assertEqual(self.formats("http-get:*:video/mp4:*"), [])
        for nothing in ("", None, "junk", UpnpError("no")):
            self.assertIsNone(self.formats(nothing), nothing)
        del self.dev.services[CM]
        self.assertIsNone(self.formats("http-get:*:audio/flac:*"))

    def test_asked_again_after_a_while_until_it_answers_all(self):
        self.lists, self.sink = {"rc": set(), "avt": set()}, None
        self.assertEqual(self.look(), 2)
        c = capabilities.of(self.dev)
        self.assertEqual((c["volume"], c["gapless"], c["seek"], c["formats"]), ("", None, None, None))
        self.assertEqual(self.look(), 0, "not at once")
        capabilities._look_at[self.dev.udn] -= capabilities.LOOK_AGAIN
        self.lists, self.sink = {"rc": {"SetVolume"}, "avt": {"Seek"}}, "http-get:*:audio/flac:*"
        self.assertEqual(self.look(), 2)
        capabilities._look_at[self.dev.udn] -= 10 * capabilities.LOOK_AGAIN
        self.assertEqual(self.look(), 0, "all is known")

    def test_what_was_known_stays_when_it_stops_answering(self):
        self.sink = None
        self.look()
        capabilities._look_at.clear()
        self.lists = {"rc": set(), "avt": set()}
        self.look()
        self.assertEqual(capabilities.of(self.dev)["gapless"], True)

    def test_a_list_that_did_not_come_is_asked_for_again(self):
        for lists, sink in (({"rc": set(), "avt": {"Play"}}, "http-get:*:audio/flac:*"), ({"rc": {"SetVolume"}, "avt": {"Play"}}, None)):
            capabilities._look_at.clear()
            self.lists, self.sink = lists, sink
            self.look()
            self.assertLess(capabilities._look_at[self.dev.udn], float("inf"), lists)

    def test_a_device_without_those_services_has_nothing_more_to_say(self):
        del self.dev.services[RC], self.dev.services[CM]
        self.lists = {"rc": set(), "avt": {"Play"}}
        self.look()
        self.assertEqual(capabilities._look_at[self.dev.udn], float("inf"))

    def test_a_browser_is_not_asked_and_has_its_volume(self):
        browser = logic.ScriptedRenderer(udn="browser:cap")
        self.assertEqual(self.look(browser), 0)
        capabilities.volume_refused(browser.udn)
        self.assertEqual((capabilities.volume_off(browser), capabilities.levelling_off(browser)), ("", ""))
        self.assertEqual(capabilities.levelling_off(None), "volume")

    def test_looking_in_the_background(self):
        known = logic.ScriptedRenderer(udn="uuid:cap-known")
        capabilities._look_at[known.udn] = float("inf")
        with mock.patch.object(capabilities.threading, "Thread") as thread:
            capabilities.look_soon([self.dev, known, logic.ScriptedRenderer(udn="browser:1")])
        self.assertEqual([c.kwargs["args"] for c in thread.call_args_list], [(self.dev,)])
        self.assertIs(thread.call_args.kwargs["target"], capabilities.look)
        thread.return_value.start.assert_called_once()

    def test_a_volume_that_moves_takes_a_refusal_back(self):
        udn = self.dev.udn
        capabilities.volume_moved(udn, False)
        capabilities.volume_moved(udn, True)
        capabilities.volume_moved(udn, False)
        self.assertEqual(capabilities.volume_off(self.dev), "", "the misses are counted anew")
        capabilities.volume_moved(udn, False)
        self.assertEqual(capabilities.volume_off(self.dev), "refused")
        capabilities.volume_moved(udn, True)
        self.assertEqual(capabilities.volume_off(self.dev), "")

    def test_a_group_of_rooms_is_not_held_to_one_refusal(self):
        capabilities.volume_refused(self.dev.udn)
        with mock.patch.object(capabilities.sonos, "room_names", return_value=["One", "Two"]):
            self.assertEqual(capabilities.volume_off(self.dev), "")

    def test_the_list_of_actions_says_there_is_no_volume(self):
        self.lists = {"rc": {"GetVolume"}, "avt": {"Play"}}
        self.look()
        self.assertEqual(capabilities.volume_off(self.dev), "none")


if __name__ == "__main__":
    unittest.main()
