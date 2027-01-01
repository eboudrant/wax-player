"""The devices and what is kept about each (server/renderers.py): the settings file, limits, meters, volume steps and the search. No network."""

import json
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from server import renderers
from server.upnp.device import AVT, Device, Service


def device(udn="uuid:amp", name="Amp", location="http://127.0.0.1:9/d.xml", manufacturer="Maker", services=(AVT,), room=""):
    return Device(location, udn, name, manufacturer, "Model", "MediaRenderer", {s: Service(s, "", "") for s in services}, room)


class Case(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.file = Path(tmp.name) / "settings.json"
        self.state = {"searching": False, "last_search": 0.0, "listener_error": ""}
        self.said = []
        self.patch(renderers, "SETTINGS_FILE", self.file)
        self.patch(renderers, "_known", {"file": None, "text": ""})
        self.patch(renderers, "_later", 0.0)
        self.patch(renderers, "_devices", {})
        self.patch(renderers, "_seen_at", {})
        self.patch(renderers, "_rejected", {})
        self.patch(renderers, "_state", self.state)
        self.patch(renderers.config, "RENDERER_FILTER", "")
        self.patch(renderers.config, "RENDERER_HOSTS", "")
        printing = mock.patch("builtins.print", lambda *a, **k: self.said.append(" ".join(map(str, a))))
        printing.start()
        self.addCleanup(printing.stop)

    def patch(self, target, name, value):
        p = mock.patch.object(target, name, value)
        p.start()
        self.addCleanup(p.stop)

    def add(self, *devices):
        for d in devices:
            renderers._devices[d.udn] = d


class SettingsFileTest(Case):
    def test_a_file_that_is_not_an_object_is_damaged(self):
        self.file.write_text("[1]")
        self.assertEqual(renderers.load_settings(), {})
        aside = list(self.file.parent.glob("settings.json.damaged-*"))
        self.assertEqual([a.read_text() for a in aside], ["[1]"])
        self.assertIn("no copy to go back to", self.said[-1])

    def test_a_damaged_copy_is_no_copy(self):
        self.file.write_text("{")
        self.file.with_name("settings.json.bak").write_text("{")
        self.assertEqual(renderers.load_settings(), {})
        self.assertFalse(self.file.exists())

    def test_the_copy_takes_the_place_of_a_damaged_file(self):
        self.file.write_text("{")
        self.file.with_name("settings.json.bak").write_text('{"a": 1}')
        self.assertEqual(renderers.load_settings(), {"a": 1})
        self.assertEqual(json.loads(self.file.read_text()), {"a": 1})

    def test_a_file_that_cannot_be_read(self):
        renderers.save_settings(a=1)
        with mock.patch.object(renderers, "_read", side_effect=PermissionError("denied")):
            self.assertEqual(renderers.load_settings(), {"a": 1}, "the last that was known")
            renderers._known.update(file=None)
            self.file.with_name("settings.json.bak").unlink()
            self.assertEqual(renderers.load_settings(), {})
            self.assertEqual(self.said[-1], "  settings.json cannot be read: denied")
            with self.assertRaises(OSError):
                renderers.save_settings(b=2)
        self.assertEqual(json.loads(self.file.read_text()), {"a": 1}, "nothing was lost")

    def test_a_copy_that_cannot_be_written_stops_no_save(self):
        real = renderers._write

        def write(file, text):
            if file.name.endswith(".bak"):
                raise OSError("full")
            real(file, text)

        with mock.patch.object(renderers, "_write", write):
            renderers.save_settings(a=1)
        self.assertEqual(json.loads(self.file.read_text()), {"a": 1})
        self.assertEqual(self.said, ["  no copy of the settings could be kept: full"])

    def test_a_copy_is_made_at_the_start_of_what_was_read_only(self):
        renderers.keep_settings_copy()
        copy = self.file.with_name("settings.json.bak")
        self.assertFalse(copy.exists(), "no settings, no copy")
        self.file.write_text('{"a": 2}')
        renderers.keep_settings_copy()
        self.assertEqual(copy.read_text(), '{"a": 2}')


class LimitsTest(Case):
    def test_the_highest_volume(self):
        self.assertEqual(renderers.set_max_volume("uuid:a", "40"), 40)
        self.assertEqual(renderers.max_volume("uuid:a"), 40)
        self.assertEqual(renderers.max_volume("uuid:b"), 100)
        renderers.set_max_volume("uuid:a", 100)
        self.assertEqual(renderers.load_settings()["max_volume"], {}, "no limit is nothing kept")
        for bad in (0, 101):
            with self.assertRaises(ValueError):
                renderers.set_max_volume("uuid:a", bad)
        for bad in (0, 101, "40", None):
            renderers.save_settings(max_volume={"uuid:a": bad})
            self.assertEqual(renderers.max_volume("uuid:a"), 100, bad)

    def test_a_browser_outside_has_the_settings_it_has_at_home(self):
        renderers.save_settings(max_volume={"browser:1": 30}, idle_sleep={"browser:1": 60})
        self.assertEqual((renderers.max_volume("browser:1@ann"), renderers.idle_sleep("browser:1@ann")), (30, 60))
        self.assertEqual(renderers.said("uuid:a@b"), "uuid:a@b")

    def test_the_minutes_before_sleep(self):
        self.assertEqual(renderers.idle_sleep("uuid:a"), 20)
        self.assertEqual(renderers.set_idle_sleep("uuid:a", 0), 0)
        self.assertEqual(renderers.idle_sleep("uuid:a"), 0)
        for bad in (15, True, False, "10", None):
            with self.subTest(bad=bad), self.assertRaisesRegex(ValueError, "minutes must be one of 0, 10, 20"):
                renderers.set_idle_sleep("uuid:a", bad)
        renderers.save_settings(idle_sleep={"uuid:a": 7})
        self.assertEqual(renderers.idle_sleep("uuid:a"), 20)


class MeterTest(Case):
    def test_settings_of_the_meters(self):
        self.assertEqual(renderers.meter_settings("uuid:a"), renderers.METER_DEFAULTS)
        got = renderers.set_meter_settings("uuid:a", delay_ms="-2000", power_w="5000", sensitivity="130")
        self.assertEqual(got, {"delay_ms": -2000, "power_w": 5000, "sensitivity": 130})
        self.assertEqual(renderers.set_meter_settings("uuid:a"), got, "nothing said, nothing changed")
        for bad in ({"delay_ms": 2001}, {"delay_ms": -2001}, {"power_w": 0}, {"power_w": 5001}, {"sensitivity": 49}, {"sensitivity": 131}):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                renderers.set_meter_settings("uuid:a", **bad)
        self.assertEqual(renderers.meter_settings("uuid:a"), got)

    def test_what_is_kept_wrong_counts_as_not_kept(self):
        for bad in ({"delay_ms": 2001, "power_w": 0, "sensitivity": 200}, {"delay_ms": "5", "power_w": 1.5, "sensitivity": None}):
            renderers.save_settings(meters={"uuid:a": bad})
            self.assertEqual(renderers.meter_settings("uuid:a"), renderers.METER_DEFAULTS, bad)

    def test_old_things_kept_are_dropped_at_the_next_save(self):
        renderers.save_settings(meters={"uuid:a": {"theme": "blue", "follow_volume": True}})
        renderers.set_meter_settings("uuid:a", delay_ms=10)
        self.assertEqual(renderers.load_settings()["meters"]["uuid:a"], {"theme": "blue", "delay_ms": 10})

    def test_following_the_volume_is_forgotten(self):
        renderers.save_settings(meters={"uuid:a": {"follow_volume": True, "delay_ms": 5}, "uuid:b": {"delay_ms": 1}, "odd": 3})
        self.assertEqual(renderers.forget_old_meter_settings(), 1)
        self.assertEqual(renderers.load_settings()["meters"], {"uuid:a": {"delay_ms": 5}, "uuid:b": {"delay_ms": 1}, "odd": 3})
        before = renderers.saves
        self.assertEqual(renderers.forget_old_meter_settings(), 0)
        self.assertEqual(renderers.saves, before, "nothing saved")
        renderers.save_settings(meters=[])
        self.assertEqual(renderers.forget_old_meter_settings(), 0)


class VolumeStepsTest(Case):
    def test_what_says_nothing_is_not_learned(self):
        for step, db in ((0, -20), (101, -20), (10, -100), (10, 21)):
            renderers.learn_volume("uuid:a", step, db)
        self.assertFalse(renderers.tells_db("uuid:a"))
        renderers.learn_volume("uuid:a", 10, -40.04)
        self.assertTrue(renderers.tells_db("uuid:a"))
        before = renderers.saves
        renderers.learn_volume("uuid:a", 10, -40.01)
        self.assertEqual(renderers.saves, before, "the same, not saved again")

    def test_a_damaged_curve(self):
        for raw in ("nonsense", [["a", 1], [1], 5, [2, None]]):
            renderers.save_settings(meters={"uuid:a": {"curve": raw}})
            self.assertFalse(renderers.tells_db("uuid:a"), raw)

    def test_a_browser_is_its_gain(self):
        self.assertEqual(renderers.db_at_step("browser:1", 100), 0.0)
        self.assertEqual(renderers.db_at_step("browser:1", 50), -6.0)
        self.assertEqual(renderers.db_at_step("browser:1", 0), -120.0)

    def curve(self, *points):
        renderers.save_settings(meters={"uuid:a": {"curve": [list(p) for p in points]}})

    def at(self, step):
        return renderers.db_at_step("uuid:a", step)

    def test_between_and_beyond_the_steps_seen(self):
        self.assertIsNone(self.at(10))
        self.curve((20, -40), (30, -34))
        self.assertEqual((self.at(20), self.at(25)), (-40.0, -37.0))
        self.assertEqual(self.at(40), -28.0, "the slope of the last two, 0.6")
        self.assertEqual(self.at(10), -46.0, "below, the slope of the first two")
        self.curve((20, -60), (30, -30))
        self.assertEqual(self.at(40), -23.0, "3 dB a step is never carried up: 0.7")
        self.curve((20, -40), (30, -40))
        self.assertEqual((self.at(40), self.at(10)), (-38.0, -42.0), "a flat curve still rises 0.2 a step")

    def test_one_step_seen(self):
        self.curve((20, -40))
        self.assertEqual((self.at(30), self.at(10)), (-33.0, -55.0))

    def test_never_above_twenty_db(self):
        self.curve((10, 18))
        self.assertEqual(self.at(100), 20.0)

    def test_the_step_closest_to_a_level(self):
        self.assertIsNone(renderers.step_for_db("uuid:a", -30))
        self.curve((20, -40), (30, -30))
        self.assertEqual(renderers.step_for_db("uuid:a", -35.2), 25)
        self.assertEqual(renderers.step_for_db("uuid:a", 0, top=40), 40, "never above the limit")
        self.assertEqual(renderers.step_for_db("uuid:a", -30, top=0), 1)


class RegistryTest(Case):
    def test_which_devices_are_ours(self):
        amp = device(manufacturer="Maker", name="Kitchen")
        self.assertTrue(renderers.matches(amp))
        self.assertFalse(renderers.matches(device(services=())))
        for wanted, ours in (("maker", True), (" KITCHEN ", True), ("model", True), ("other", False)):
            with mock.patch.object(renderers.config, "RENDERER_FILTER", wanted):
                self.assertEqual(renderers.matches(amp), ours, wanted)

    def test_a_description_is_loaded_once(self):
        with mock.patch.object(renderers, "load", return_value=device()) as load:
            first = renderers.add_location("http://127.0.0.1:9/d.xml")
            self.assertIs(renderers.add_location("http://127.0.0.1:9/d.xml"), first)
            self.assertEqual(load.call_count, 1)
        self.assertIs(renderers.get("uuid:amp"), first)

    def test_one_that_is_not_ours_is_not_listed(self):
        with mock.patch.object(renderers, "load", return_value=device(services=())) as load:
            self.assertIsNone(renderers.add_location("http://x/d.xml"))
            self.assertIsNone(renderers.add_location("http://x/d.xml"))
            self.assertEqual(load.call_count, 1)
            self.assertIsNone(renderers.add_location("http://x/d.xml", force=True))
            self.assertEqual(load.call_count, 2, "asked for, asked again")
        self.assertEqual(renderers.all_devices(), [])

    def test_why_it_is_not_usable_is_said_when_asked_for(self):
        with mock.patch.object(renderers, "load", side_effect=ValueError("odd")):
            self.assertIsNone(renderers.add_location("http://x/d.xml"))
            self.assertEqual(self.said, [])
            self.assertIsNone(renderers.add_location("http://x/d.xml", force=True))
        self.assertEqual(self.said, ["  renderer at http://x/d.xml not usable: odd"])

    def test_a_sonos_speaker_goes_by_its_room(self):
        for sonos, room, name in ((True, "Kitchen", "Kitchen"), (True, "", "10.0.0.5 - RINCON"), (False, "Kitchen", "10.0.0.5 - RINCON")):
            renderers._devices.clear()
            with (
                self.subTest(sonos=sonos, room=room),
                mock.patch.object(renderers, "load", return_value=device(name="10.0.0.5 - RINCON", room=room)),
                mock.patch.object(renderers.sonos, "is_sonos", lambda d, s=sonos: s),
            ):
                self.assertEqual(renderers.add_location("http://x/d.xml").name, name)

    def test_groups_are_asked_about_and_new_speakers_added(self):
        self.add(device("uuid:b", "b"), device("uuid:a", "A"))
        added = []
        with (
            mock.patch.object(renderers.sonos, "refresh", lambda devices, now: [d.name for d in devices] + [str(now)]),
            mock.patch.object(renderers, "add_location", added.append),
        ):
            renderers.refresh_groups(now=True)
        self.assertEqual(added, ["A", "b", "True"], "by name, whatever its capitals")

    def test_a_group_plays_through_its_leader_once_it_is_known(self):
        with mock.patch.object(renderers.sonos, "leader", lambda udn: "uuid:lead"):
            self.assertEqual(renderers.plays_for("uuid:a"), "uuid:a")
            self.add(device("uuid:lead"))
            self.assertEqual(renderers.plays_for("uuid:a"), "uuid:lead")


class StatusTest(Case):
    def setUp(self):
        super().setUp()
        self.patch(renderers, "refresh_groups", lambda: None)
        self.add(device("uuid:a", "Attic"), device("browser:1", "This browser"), device("browser:2", "Another"))

    def test_each_page_sees_only_its_own_browser(self):
        got = renderers.status(own="browser:1", selected="uuid:a", queue_mode="shared", queue_auto=True)
        self.assertEqual([r["udn"] for r in got["renderers"]], ["uuid:a", "browser:1"])
        self.assertEqual([r["selected"] for r in got["renderers"]], [True, False])
        self.assertEqual((got["selected"], got["queue_mode"], got["queue_auto"]), ("uuid:a", "shared", True))

    def test_the_saved_one_is_selected_when_a_page_says_nothing(self):
        renderers.save_settings(renderer_udn="uuid:a", levelling={"uuid:a": True}, max_volume={"uuid:a": 60})
        renderers._seen_at["uuid:a"] = 12.0
        got = renderers.status()
        self.assertEqual(got["selected"], "uuid:a")
        row = got["renderers"][0]
        self.assertEqual((row["selected"], row["levelling"], row["max_volume"], row["last_seen"], row["idle_sleep"]), (True, True, 60, 12.0, 20))

    def test_a_speaker_in_a_group_has_no_line_of_its_own(self):
        self.add(device("uuid:b", "Bath"), device("uuid:c", "Cellar"))
        with (
            mock.patch.object(renderers.sonos, "leader", lambda udn: "uuid:a" if udn == "uuid:b" else udn),
            mock.patch.object(renderers.sonos, "unseen", lambda udn: udn == "uuid:c"),
        ):
            got = renderers.status(selected="uuid:b")
        self.assertEqual([r["udn"] for r in got["renderers"]], ["uuid:a"])
        self.assertEqual((got["selected"], got["renderers"][0]["selected"]), ("uuid:a", True))


class SearchTest(Case):
    FOUND = "http://10.0.0.9:8050/d.xml"

    def test_a_streamer_says_where_its_description_is(self):
        asked = []

        def http_get(url, timeout=0):
            asked.append((url, timeout))
            return b'{"data": {"udn": "a b/../c"}}'

        with mock.patch.object(renderers, "http_get", http_get):
            self.assertEqual(renderers.streammagic_location("10.0.0.7"), "http://10.0.0.7:8050/a%20b/../c/description.xml")
        self.assertEqual(asked, [("http://10.0.0.7/smoip/system/info", 0.8)])

    def test_every_address_of_the_house_network_is_asked_but_ours(self):
        with mock.patch.object(renderers, "streammagic_location", lambda ip: f"loc:{ip}" if ip.endswith((".2", ".9")) else None):
            self.assertEqual(renderers.streammagic_sweep("192.168.4.2"), {"loc:192.168.4.9"})

    def test_no_sweep_of_anything_but_a_house_network(self):
        with mock.patch.object(renderers, "streammagic_location") as ask:
            self.assertEqual(renderers.streammagic_sweep("8.8.8.8"), set())
            self.assertEqual(renderers.streammagic_sweep("not an address"), set())
        ask.assert_not_called()

    def search(self, msearch=(), told=None, sweep=True):
        told = told or {}
        added, swept, asked = [], [], []
        with (
            mock.patch.object(renderers.ssdp, "lan_ips", lambda: ["10.0.0.2"]),
            mock.patch.object(renderers.ssdp, "msearch", lambda *a, **k: set(msearch)),
            mock.patch.object(renderers, "streammagic_location", lambda ip, timeout=0: asked.append((ip, timeout)) or told.get(ip)),
            mock.patch.object(renderers, "streammagic_sweep", lambda ip: swept.append(ip) or {"swept"}),
            mock.patch.object(renderers, "add_location", lambda loc, force=False: added.append((loc, force))),
        ):
            renderers.search(sweep=sweep)
        return sorted(added), swept, asked

    def test_one_round_of_searching(self):
        renderers.save_settings(renderer_location="saved")
        answered = [self.FOUND, "http://8.8.8.8/d.xml", "http://127.0.0.1:8780/", "http://amp.example.com/d.xml", "https://10.0.0.9/d.xml"]
        with mock.patch.object(renderers.config, "RENDERER_HOSTS", " 10.0.0.7, ,10.0.0.8"):
            added, swept, asked = self.search(answered, {"10.0.0.7": "by-hand"})
        self.assertEqual(added, [("by-hand", True), (self.FOUND, True), ("saved", True), ("swept", True)], "of those that answered, the one at home")
        self.assertEqual((swept, asked), (["10.0.0.2"], [("10.0.0.7", 3), ("10.0.0.8", 3)]))
        self.assertFalse(self.state["searching"])
        self.assertGreater(self.state["last_search"], 0)

    def test_without_a_sweep(self):
        self.assertEqual(self.search([self.FOUND], sweep=False)[:2], ([(self.FOUND, True)], []))

    def test_one_search_at_a_time(self):
        self.state["searching"] = True
        self.assertEqual(self.search([self.FOUND]), ([], [], []))
        self.assertEqual(self.state, {"searching": True, "last_search": 0.0, "listener_error": ""})

    def test_a_search_that_fails_ends_all_the_same(self):
        with mock.patch.object(renderers.ssdp, "lan_ips", side_effect=OSError("no network")):
            with self.assertRaises(OSError):
                renderers.search()
        self.assertFalse(self.state["searching"])

    def test_a_search_asked_for_runs_beside(self):
        with mock.patch.object(renderers.threading, "Thread") as thread:
            renderers.request_search(sweep=False)
        self.assertIs(thread.call_args.kwargs["target"], renderers.search)
        self.assertEqual((thread.call_args.kwargs["kwargs"], thread.call_args.kwargs["daemon"]), ({"sweep": False}, True))
        thread.return_value.start.assert_called_once()

    def test_which_announcements_are_followed(self):
        kinds = ("urn:x:device:MediaRenderer:1", "upnp:rootdevice", "urn:x:service:AVTransport:1", "urn:x:device:Printer:1")
        with mock.patch.object(renderers, "add_location") as add:
            for n, nt in enumerate(kinds):
                renderers._on_notify(f"http://10.0.0.9/{n}", nt)
                renderers._on_notify(f"http://8.8.8.8/{n}", nt)
        self.assertEqual([c.args for c in add.call_args_list], [(f"http://10.0.0.9/{n}",) for n in range(3)], "a player, and one at home")


class KeptPlaceTest(Case):
    def test_the_place_of_the_chosen_device_is_kept_once(self):
        self.add(device("uuid:a", location="http://new/d.xml"), device("browser:1"))
        for saved, kept in (
            ({"renderer_udn": "uuid:a"}, "http://new/d.xml"),
            ({"renderer_udn": "uuid:a", "renderer_location": "http://old/d.xml"}, "http://old/d.xml"),
            ({"renderer_udn": "browser:1"}, None),
            ({"renderer_udn": "uuid:gone"}, None),
        ):
            with self.subTest(saved=saved):
                self.file.write_text(json.dumps(saved))
                renderers._keep_location()
                self.assertEqual(renderers.load_settings().get("renderer_location"), kept)

    def test_a_disk_that_does_not_take_it(self):
        self.add(device("uuid:a"))
        renderers.save_settings(renderer_udn="uuid:a")
        with mock.patch.object(renderers, "save_settings", side_effect=OSError("full")):
            renderers._keep_location()
        self.assertEqual(self.said, ["  the place of Amp is not kept: full"])


class StartTest(Case):
    def test_listens_then_searches_then_keeps_looking(self):
        done = []

        class Listener:
            error = "no port"

            def __init__(self, on_alive):
                done.append(("listener", on_alive))

            def start(self):
                done.append("listening")

        class Thread:
            def __init__(self, target, name, daemon):
                self.target = target

            def start(self):
                self.target()

        with (
            mock.patch.object(renderers.ssdp, "NotifyListener", Listener),
            mock.patch.object(renderers.threading, "Thread", Thread),
            mock.patch.object(renderers.time, "sleep", lambda s: done.append(("slept", s))),
            mock.patch.object(renderers, "forget_old_meter_settings", lambda: done.append("forgot")),
            mock.patch.object(renderers, "search", lambda sweep: done.append(("search", sweep))),
            mock.patch.object(renderers, "keep_looking", lambda: done.append("looking")),
        ):
            renderers.start()
        self.assertEqual(done, ["forgot", ("listener", renderers._on_notify), "listening", ("slept", 0.5), ("search", True), "looking"])
        self.assertEqual(self.state["listener_error"], "no port")


if __name__ == "__main__":
    unittest.main()
