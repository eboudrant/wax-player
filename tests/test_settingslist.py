"""The list of settings for clients (server/settingslist.py): what it offers is what the server takes."""

import http.client
import json
import unittest
from unittest import mock

from server import backup, history, player, renderers, scanner, settingslist
from tests import test_shared

DEVICE = {
    "udn": "uuid:1", "name": "Living Room", "manufacturer": "Maker", "model": "One", "max_volume": 60, "levelling": False, "idle_sleep": 20,
    "power": "on", "meters": {"delay_ms": 40, "power_w": 150, "sensitivity": 100}, "capabilities": {"volume": "", "levelling": ""},
}  # fmt: skip


def listed(answer):
    return {s["id"]: s for p in answer["pages"] for g in p["groups"] for s in g["settings"]}


class SettingsListTest(test_shared.SharedTest):
    test_hello_says_who_answers = test_the_server_answers_in_the_shapes_of_api_json = None

    def answer(self, device=None, at_home=True):
        return settingslist.answer([{**DEVICE, **(device or {})}], "device", at_home)

    def test_the_choices_are_those_the_server_takes(self):
        all_of = {s["id"]: s for p in settingslist.PAGES for g in p["groups"] for s in g["settings"]}
        values = {i: tuple(c["value"] for c in s["choices"]) for i, s in all_of.items() if s["kind"] == "choice"}
        self.assertEqual(
            values,
            {
                "queue_mode": player.QUEUE_MODES,
                "idle_sleep": renderers.IDLE_SLEEP,
                "scan_check": scanner.CHECK_CHOICES,
                "history_limit": history.LIMITS_MB,
                "backup_keep": backup.KEEP_CHOICES,
            },
        )
        self.assertEqual((all_of["meter_sensitivity"]["min"], all_of["meter_sensitivity"]["max"]), renderers.METER_SENSITIVITY)

    def test_compressed_music_is_where_listening_away_from_home_is(self):
        on = {p["id"]: [s["id"] for g in p["groups"] for s in g["settings"]] for p in settingslist.PAGES}
        self.assertEqual((on["outside"], on["experimental"]), (["small_stream"], []))

    def test_every_value_can_be_sent_back(self):
        """Each setting, changed to what it is: the server takes it at the address the list gives."""
        with mock.patch("server.handler.Handler._renderers", lambda _: {"renderers": [DEVICE], "queue_mode": "device", "queue_auto": False}):
            for s in listed(self.ask("GET", "/api/settings")).values():
                if not s["off"]:
                    self.ask("POST", s["path"], {**s["with"], s["field"]: s["value"]})
        self.assertEqual(renderers.max_volume("uuid:1"), 60)
        self.assertEqual(renderers.meter_settings("uuid:1")["delay_ms"], 40)

    def test_a_change_shows(self):
        self.ask("POST", "/api/settings/scan_check", {"minutes": 60})
        self.assertEqual(listed(self.ask("GET", "/api/settings"))["scan_check"]["value"], 60)

    def test_what_a_device_cannot_do_is_said(self):
        s = listed(self.answer({"power": "", "capabilities": {"volume": "off", "levelling": "volume"}}))
        self.assertNotIn("idle_sleep", s)
        self.assertIn("turned off", s["max_volume"]["off"])
        self.assertIn("volume", s["levelling"]["off"])
        self.assertEqual(listed(self.answer())["max_volume"]["off"], "")

    def test_away_from_home(self):
        away, home = listed(self.answer(at_home=False)), listed(self.answer())
        self.assertEqual(
            {i for i in away if away[i]["off"] == settingslist.NOT_HOME}, {"history_limit", "max_volume"} | {i for i in home if i.startswith("backup_")}
        )
        c = http.client.HTTPConnection(*self.httpd.server_address, timeout=10)
        c.request("GET", "/api/settings", headers={"Cf-Ray": "1"})
        self.assertFalse(json.loads(c.getresponse().read())["at_home"])
        c.close()

    def test_a_smaller_history_asks_first(self):
        with mock.patch.object(history, "usage", return_value={"listens": 30_000, "limit_mb": 0}):
            limit = listed(self.answer())["history_limit"]
        self.assertEqual([c["ask"] for c in limit["choices"]][:3], ["", "This removes your 2,223 oldest listens.", ""])


if __name__ == "__main__":
    unittest.main()
