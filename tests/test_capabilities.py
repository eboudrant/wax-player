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


if __name__ == "__main__":
    unittest.main()
