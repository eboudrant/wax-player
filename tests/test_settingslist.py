"""The list of settings for clients (server/settingslist.py): what it offers is what the server takes."""

import http.client
import json
import unittest
from pathlib import Path
from unittest import mock

from server import autoupdate, backup, config, history, player, renderers, scanner, settingslist, streamed, updates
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


class SettingsValuesTest(unittest.TestCase):
    """The values and the reasons why one is off, with the server's own parts mocked."""

    def listed(self, check=None, release=True, self_update=True, night=True, available=True, device=None, at_home=True, admin=True):
        u = {"check": {"on": True, "offline": False, "locked": False, **(check or {})}, "self_update": self_update, "release": release}
        with (
            mock.patch.object(backup, "settings", return_value={"local_on": True, "time": "03:00", "keep": 5, "include_library": False}),
            mock.patch.object(updates, "public", return_value=u),
            mock.patch.object(history, "usage", return_value={"listens": 0, "limit_mb": 0}),
            mock.patch.object(scanner, "check_minutes", return_value=0),
            mock.patch.object(streamed, "public", return_value={"on": False, "off": "no ffmpeg"}),
            mock.patch.object(autoupdate, "settings", return_value={"on": night, "time": "04:30"}),
            mock.patch.object(autoupdate, "available", return_value=available),
        ):
            self.got = settingslist.answer([{**DEVICE, **(device or {})}], "device", at_home, admin)
            return listed(self.got)

    def test_updates_at_night_with_their_time(self):
        s = self.listed()
        self.assertEqual((s["update_auto"]["value"], s["update_time"]["value"], s["update_auto"]["off"]), (True, "04:30", ""))
        s = self.listed(night=False)
        self.assertEqual((s["update_auto"]["value"], s["update_auto"]["off"]), (False, ""))
        self.assertNotIn("update_time", s)

    def test_updates_at_night_need_the_news_of_new_versions(self):
        s = self.listed(available=False)
        self.assertFalse(s["update_auto"]["value"])
        self.assertIn("Tell me about new versions", s["update_auto"]["off"])
        self.assertNotIn("update_time", s)

    def test_no_update_at_night_where_the_server_cannot_update_itself(self):
        self.assertNotIn("update_auto", self.listed(self_update=False))
        self.assertNotIn("update_auto", self.listed(release=False))

    def test_why_there_is_no_look_for_new_versions(self):
        self.assertIn("UPDATE_CHECK=0", self.listed(check={"locked": True, "offline": True})["update_check"]["off"])
        s = self.listed(check={"offline": True})["update_check"]
        self.assertEqual((s["value"], s["off"]), (False, config.stays_offline("To look for new versions")))
        for docker, how in ((True, "set METADATA_ONLINE=1 in its project file."), (False, "start it without --offline, and without METADATA_ONLINE=0.")):
            with mock.patch.object(Path, "exists", lambda path, docker=docker: docker):
                self.assertEqual(config.stays_offline("To use podcasts"), f"This server is set to stay offline. To use podcasts, {how}")
        self.assertFalse(self.listed(check={"on": False})["update_check"]["value"])

    def test_who_is_no_admin_reads_that_first(self):
        s = self.listed(admin=False, at_home=False)
        self.assertEqual({x["off"] for x in s.values()}, {settingslist.NOT_ADMIN})

    def test_a_device_that_says_little(self):
        s = self.listed(device={"capabilities": None, "manufacturer": "", "model": "Nine", "power": ""})
        self.assertEqual((s["max_volume"]["off"], s["levelling"]["off"]), ("", ""))
        self.assertIn("Nine", [g["about"] for p in self.got["pages"] for g in p["groups"]])
        s = self.listed(device={"capabilities": {"volume": "", "levelling": "no_db"}})
        self.assertEqual(s["levelling"]["off"], settingslist.NO_DB)


if __name__ == "__main__":
    unittest.main()
