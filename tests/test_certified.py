"""Certified models: the list that ships (server/devices.json), what the page gets (server/certified.py), and the tool that brings the list
from the reports' repository (tools/device_list.py)."""

import json
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from test_devicereport import device_reports, tested

from server import certified, devicereport, devicetest, renderers
from server.upnp.device import Device

import device_list  # isort: skip  (tools/, on the path since test_devicereport)


def device(maker="Fernhill Audio", model="Stream 2", udn="uuid:1", name="Den"):
    return Device(location="", udn=udn, name=name, manufacturer=maker, model=model, device_type="")


def listed():
    """A model as devices.json has it."""
    m = device_reports.model("fernhill-audio/stream-2", [{"by": "ann", "issue": 7, "status": "certified", "report": devicereport.make(tested())}])
    return {k: v for k, v in m.items() if k != "reports"}


class ListTest(unittest.TestCase):
    def test_the_list_that_ships_is_good(self):
        self.assertEqual(certified.problems(json.loads(certified.LIST.read_text())), [])

    def test_a_bad_list_is_said(self):
        good = listed()
        self.assertEqual(certified.problems({"devices": [good]}), [])
        self.assertEqual(certified.problems({"devices": [{**good, "key": "fernhill-audio/stream-2/17"}]}), [], "split by model number")
        for change in (
            {"key": "x/y"},
            {"key": "fernhill-audio/stream-20"},
            {"status": "gold"},
            {"people": 0},
            {"model": "<b>"},
            {"not_ok": {"flac": "x"}},
            {"more": 1},
        ):
            with self.subTest(change):
                self.assertTrue(certified.problems({"devices": [{**good, **change}]}))
        self.assertTrue(certified.problems({"devices": [good, good]}))
        self.assertTrue(certified.problems([]))


class ToolTest(unittest.TestCase):
    def test_what_changed_is_said_and_a_bad_list_is_not_written(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        ours = Path(tmp.name) / "devices.json"
        ours.write_text('{"devices": []}')
        good = listed()

        def run(new, *args):
            with (mock.patch.object(certified, "LIST", ours), mock.patch.object(device_list, "fetch", side_effect=[new]),
                  mock.patch("sys.argv", ["device_list.py", *args]), mock.patch("sys.stderr"), mock.patch("builtins.print") as said):  # fmt: skip
                return device_list.main(), " ".join(str(c.args[0]) for c in said.call_args_list)

        self.assertEqual(run({"devices": [good]}, "--check"), (1, "+ fernhill-audio/stream-2: certified, tested by 1"))
        self.assertEqual(json.loads(ours.read_text()), {"devices": []})
        self.assertEqual(run({"devices": [good]})[0], 0)
        self.assertEqual(json.loads(ours.read_text()), {"devices": [good]})
        self.assertEqual(run({"devices": [{**good, "people": 2}]}, "--check"), (1, "~ fernhill-audio/stream-2: people"))
        self.assertEqual(run({"devices": [{**good, "model": "<b>"}]})[0], 2)
        self.assertEqual(run(OSError("offline"))[0], 2)
        self.assertEqual(json.loads(ours.read_text()), {"devices": [good]})
        self.assertEqual(run({"devices": []}, "--check"), (1, "- fernhill-audio/stream-2: withdrawn"))


class PageTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        models = {"fernhill-audio/stream-2": listed()}
        for p in (mock.patch.object(renderers, "SETTINGS_FILE", Path(tmp.name) / "settings.json"), mock.patch.object(certified, "_models", lambda: models)):
            p.start()
            self.addCleanup(p.stop)

    def test_a_model_however_it_is_written(self):
        got = certified.of(device("FERNHILL AUDIO", "Stream-2 (Den)"))
        self.assertEqual((got["status"], got["people"], got["url"]), ("certified", 1, "https://github.com/eboudrant/wax-player-certified"))
        self.assertIsNone(certified.of(device(model="Stream 3")))
        self.assertIsNone(certified.of(device(udn="browser:1")))

    def test_the_offer_once_and_only_where_it_makes_sense(self):
        other = device(model="Stream 3", udn="uuid:2")
        self.assertFalse(certified.ask(device()), "certified already")
        self.assertFalse(certified.ask(device(model="Stream 3", udn="browser:1")))
        self.assertTrue(certified.ask(other))
        with mock.patch.object(devicetest, "last", return_value={"verdict": "pass"}):
            self.assertFalse(certified.ask(other), "tested here")
        certified.close_ask(other.udn)
        certified.close_ask(other.udn)
        self.assertFalse(certified.ask(other))
        self.assertEqual(renderers.load_settings()["devicetest_closed"], ["uuid:2"])


if __name__ == "__main__":
    unittest.main()
