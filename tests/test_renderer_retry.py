"""The saved renderer is asked for until it answers: it can be off, or the network not up yet, when the server starts."""

import tempfile
import unittest
from pathlib import Path
from unittest import mock

from server import renderers
from server.upnp.device import AVT, Device, Elsewhere, Service, UpnpError

UDN, LOCATION = "uuid:saved", "http://127.0.0.1:8050/saved/description.xml"


def _device(udn=UDN, location=LOCATION, services=(AVT,)):
    return Device(location, udn, "Amp", "Maker", "Model", "MediaRenderer", {s: Service(s, "http://127.0.0.1/c", "http://127.0.0.1/e") for s in services})


class RendererRetryTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.slept = 0.0
        self.clock = 1000.0
        for p in (
            mock.patch.object(renderers, "SETTINGS_FILE", Path(tmp.name) / "settings.json"),
            mock.patch.object(renderers, "_devices", {}),
            mock.patch.object(renderers, "_seen_at", {}),
            mock.patch.object(renderers, "_rejected", {}),
            mock.patch.object(renderers.config, "RENDERER_FILTER", ""),
            mock.patch.object(renderers.time, "time", lambda: self.clock),
        ):
            p.start()
            self.addCleanup(p.stop)
        renderers.save_settings(renderer_udn=UDN, renderer_location=LOCATION)

    def sleep(self, seconds):
        self.slept += seconds
        self.clock += seconds
        self.assertLess(self.slept, 20000, "still looking")

    def test_a_saved_device_that_does_not_answer_at_the_start_is_found_later(self):
        answers = [OSError("No route to host"), UpnpError("timed out"), _device()]
        with mock.patch.object(renderers, "load", side_effect=answers) as load, mock.patch.object(renderers, "search") as search:
            renderers.add_location(LOCATION, force=True)  # the search at the start
            self.assertIsNone(renderers.get(UDN))
            renderers.keep_looking(self.sleep)
        self.assertIsNotNone(renderers.get(UDN))
        self.assertEqual(load.call_count, 3)
        self.assertEqual(self.slept, 2 * renderers.RETRY_SECONDS)
        search.assert_not_called()  # its address was enough

    def test_a_new_address_is_found_by_searches_further_and_further_apart(self):
        at = []

        def search(sweep):
            at.append(self.slept)
            if len(at) == 3:
                renderers._devices[UDN] = _device(location="http://127.0.0.2:8050/saved/description.xml")

        with mock.patch.object(renderers, "load", side_effect=OSError("unreachable")), mock.patch.object(renderers, "search", search):
            renderers.keep_looking(self.sleep)
        self.assertEqual(at, [300, 900, 2100])

    def test_something_else_that_answers_does_not_end_the_search(self):
        """The search asks every address of the network the same question; a lamp or a printer may answer anything."""
        odd = [b"[]", b'"ok"', b"1", b"null", b'{"data": null}', b'{"data": []}', b'{"data": {}}', b'{"data": {"udn": 5}}', b"<html>", b"\xff"]
        answers = {f"http://10.0.0.{n}/smoip/system/info": a for n, a in enumerate(odd, 10)}
        answers["http://10.0.0.99/smoip/system/info"] = b'{"data": {"udn": "uuid:saved"}}'

        def http_get(url, timeout=0):
            if url not in answers:
                raise OSError("nobody there")
            return answers[url]

        with (
            mock.patch.object(renderers, "http_get", http_get),
            mock.patch.object(renderers.ssdp, "lan_ips", return_value=["10.0.0.2"]),
            mock.patch.object(renderers.ssdp, "msearch", return_value=set()),
            mock.patch.object(renderers, "load", side_effect=lambda location: _device(location=location) if ".99:" in location else self.fail(location)),
        ):
            renderers.save_settings(renderer_location="")
            renderers.search()
        self.assertEqual(renderers.get(UDN).location, "http://10.0.0.99:8050/uuid%3Asaved/description.xml")

    def test_only_its_number_is_known(self):
        """After an update from a browser as the device of everybody: found by a search, and its place is kept for the next start."""
        renderers.save_settings(renderer_location="")
        searched = []

        def search(sweep):
            searched.append(sweep)
            if len(searched) == 2:
                renderers._devices[UDN] = _device()

        with mock.patch.object(renderers, "search", search), mock.patch.object(renderers, "load") as load:
            renderers.keep_looking(self.sleep)
        load.assert_not_called()
        self.assertEqual((searched, renderers.load_settings()["renderer_location"]), ([True, True], LOCATION))

    def test_nothing_to_look_for(self):
        with mock.patch.object(renderers, "load") as load:
            renderers._devices[UDN] = _device()
            renderers.keep_looking(self.sleep)  # already found
            renderers._devices.clear()
            renderers.save_settings(renderer_udn="browser:1")  # a page, not a device on the network
            renderers.keep_looking(self.sleep)
            renderers.save_settings(renderer_udn="")
            renderers.keep_looking(self.sleep)
        load.assert_not_called()
        self.assertEqual(self.slept, 0)

    def test_another_device_chosen_meanwhile_ends_it(self):
        def sleep(seconds):
            self.sleep(seconds)
            renderers._devices["uuid:other"] = _device("uuid:other", "http://127.0.0.3/d.xml")
            renderers.save_settings(renderer_udn="uuid:other", renderer_location="http://127.0.0.3/d.xml")

        with mock.patch.object(renderers, "load", side_effect=OSError("unreachable")):
            renderers.keep_looking(sleep)
        self.assertEqual(self.slept, renderers.RETRY_SECONDS)

    def test_a_device_that_announces_itself_after_a_failure_is_not_ignored(self):
        there = "http://192.168.1.5:8050/description.xml"
        with mock.patch.object(renderers, "load", side_effect=[OSError("unreachable"), _device()]):
            renderers._on_notify(there, "upnp:rootdevice")
            renderers._on_notify(there, "upnp:rootdevice")  # the same burst of announcements: not asked again at once
            self.assertIsNone(renderers.get(UDN))
            self.clock += 11
            renderers._on_notify(there, "upnp:rootdevice")
        self.assertIsNotNone(renderers.get(UDN))

    def test_only_an_address_at_home_is_asked(self):
        good = ("http://192.168.1.5:8050/d.xml", "http://10.0.0.7/d", "http://172.20.1.1:80/x", "http://169.254.3.4/x", "http://[fd00::5]:80/x")
        bad = ("http://127.0.0.1:8780/x", "http://localhost/x", "http://[::1]/x", "http://0.0.0.0/x", "http://8.8.8.8/x", "http://player.example.com/x", "http://nas.local/x",
               "http://2130706433/x", "https://192.168.1.5/x", "file:///etc/hosts", "http://[bad/x", "http://[::ffff:127.0.0.1]/x",
               "http://224.0.0.1/x", "", "http://", "http://192.168.1.5:99999/x", "http://192.168.1.5:abc/x",
               "http://192.168.1.5:0/x", "http://x@192.168.1.9/", "http://192.168.1.5/a b", "http://192.168.1.5/\n", " http://192.168.1.5/")  # fmt: skip
        with mock.patch.object(renderers, "load", side_effect=OSError("off")) as load:
            for location in (*good, *bad):
                renderers._on_notify(location, "upnp:rootdevice")
            self.assertEqual([c.args[0] for c in load.call_args_list], list(good))
            load.reset_mock()
            found = mock.patch.multiple(renderers.ssdp, lan_ips=lambda: ["192.168.1.2"], msearch=lambda *a, **k: {*good, *bad})
            with found, mock.patch.object(renderers, "streammagic_location", return_value=None):
                renderers.search(sweep=False)
            self.assertEqual({c.args[0] for c in load.call_args_list}, {*good, LOCATION}, "the saved one is the owner's, wherever it is")

    def test_a_player_on_this_very_machine_is_found(self):
        mine = renderers.ssdp.local_ip_towards()
        if renderers.ssdp.ipaddress.ip_address(mine).is_loopback:
            self.skipTest("this machine has no network")
        with mock.patch.object(renderers, "load", return_value=_device(location=f"http://{mine}:49152/d.xml")):
            renderers._on_notify(f"http://{mine}:49152/d.xml", "upnp:rootdevice")
        self.assertIsNotNone(renderers.get(UDN))

    def test_what_was_refused_is_not_kept_for_ever(self):
        with mock.patch.object(renderers, "load", side_effect=OSError("off")), mock.patch.object(renderers, "MOST_REJECTED", 20):
            for n in range(60):
                renderers._on_notify(f"http://192.168.1.5/{n}", "upnp:rootdevice")
            self.assertEqual(list(renderers._rejected), [f"http://192.168.1.5/{n}" for n in range(40, 60)], "the newest ones")
            self.clock += 10_000
            renderers._on_notify("http://192.168.1.5/new", "upnp:rootdevice")
            self.assertEqual(list(renderers._rejected), ["http://192.168.1.5/new"])

    def test_a_player_that_sends_its_commands_elsewhere_is_said_once(self):
        there = "http://192.168.1.5/d.xml"
        with (
            mock.patch.object(renderers, "load", side_effect=Elsewhere("its description names another address for its commands")),
            mock.patch("builtins.print") as said,
        ):
            for _ in range(3):
                renderers._on_notify(there, "upnp:rootdevice")
        self.assertEqual(said.call_count, 1)
        self.assertIn("another address", said.call_args.args[0])

    def test_something_that_is_not_a_renderer_is_left_alone_for_a_while(self):
        with mock.patch.object(renderers, "load", return_value=_device(services=())) as load:
            renderers.add_location(LOCATION)
            self.clock += 60
            renderers.add_location(LOCATION)
            self.assertEqual(load.call_count, 1)


if __name__ == "__main__":
    unittest.main()
