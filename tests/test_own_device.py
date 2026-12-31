"""A phone, a tablet or a browser is a device for itself only, in every setting of the queues: shared/cases/own-device.json, on the server's own players."""

import http.server
import json
import os
import threading
import time
import unittest
import urllib.error
import urllib.request
from pathlib import Path
from unittest import mock

import test_zones
from test_zones import MAC, PHONE

from server import browser, player, renderers
from server.handler import Handler

CASES = json.loads((Path(__file__).parents[1] / "shared" / "cases" / "own-device.json").read_text(encoding="utf-8"))["cases"]
CLIENTS = {"mac": MAC, "phone": PHONE}


class OwnDeviceTest(test_zones.Zones):
    def setUp(self):
        super().setUp()
        self.at = {"mac": "", "phone": ""}  # what each keeps, as its answers say: X-Wax-Zone
        self.names = {"speaker": self.evo.udn, "kitchen": self._room("uuid:kitchen", "Kitchen").udn, "": ""}
        self.names |= {who: browser.udn_of(client) for who, client in CLIENTS.items()}
        self.called = {udn: name for name, udn in self.names.items()}

    def zone(self, who):
        return player.zone_for(CLIENTS[who], self.at[who])

    def play_on(self):
        """Every device does what it was told, and its player hears of it."""
        for udn, pl in list(player._zones.items()):
            dev = renderers.get(udn)
            if browser.is_browser(dev):
                state = dev.want if dev.uri else "STOPPED"
                dev.sync("tab", {"cmd": dev.cmd, "load": dev.load, "seek": dev.seek_seq, "uri": dev.uri, "state": state, "position": 5, "duration": 200})
            if dev:
                pl.poll_once()

    def step(self, s):
        if s.get("restart"):
            for pl in player._zones.values():
                pl._save_queue()
            player._zones.clear()
            for client, name in ((MAC, "Chrome on Mac"), (PHONE, "Safari on iPhone")):
                renderers._devices.pop(browser.udn_of(client))
                self._browser(client, name)
            return
        who = s["who"]
        client, own = CLIENTS[who], self.names[who]
        if "asks" in s:
            self.at[who] = self.names[s["asks"]]
        if "sets" in s:
            player.set_queue_mode(s["sets"], self.zone(who).zone_udn())
        if "chooses" in s and s.get("refused"):
            with self.assertRaises(player.UpnpError):
                player.choose(client, self.zone(who), self.names[s["chooses"]])
        elif "chooses" in s:
            self.at[who] = player.choose(client, self.zone(who), self.names[s["chooses"]])["zone"]
        if "plays" in s:
            self.zone(who).play_tracks(s["plays"], 0)
        self.play_on()
        pl = self.zone(who)
        state = pl.state()
        self.at[who] = state["zone"]
        sees = s.get("sees", {})
        if "listed" in sees:
            status = renderers.status(pl.zone_udn(), own, player.queue_mode(), player.queue_auto())
            self.assertEqual(sorted(self.called[r["udn"]] for r in status["renderers"]), sorted(sees["listed"]))
        said = {"on": self.called[state["zone"]], "queue": [e.track for e in pl.queue], "playing": state["playing"]}
        self.assertEqual({k: said[k] for k in sees if k in said}, {k: v for k, v in sees.items() if k in said})

    def test_the_shared_cases(self):
        first = True
        for case in CASES:
            for mode in case["settings"]:
                if not first:
                    self.doCleanups()
                    self.tearDown()
                    self.setUp()
                first = False
                player.set_queue_mode(mode)
                for n, s in enumerate(case["steps"], 1):
                    with self.subTest(case=case["name"], setting=mode, step=n, what=json.dumps(s)):
                        self.step(s)

    def _one_for_all_and_one_on_the_phone(self):
        player.set_queue_mode("shared")
        for s in ({"who": "mac", "chooses": "speaker"}, {"who": "mac", "plays": [1, 2]}, {"who": "phone", "chooses": "phone"}, {"who": "phone", "plays": [3]}):
            self.step(s)
        return [player.zone(self.names[n]) for n in ("speaker", "kitchen", "phone")]

    def _queues(self, *players):
        return [[e.track for e in pl.queue] for pl in players]

    def test_a_device_that_is_slow_to_say_that_it_plays_keeps_the_queue_of_all(self):
        speaker, kitchen, phone = self._one_for_all_and_one_on_the_phone()
        dev, real = kitchen.device or renderers.get(self.names["kitchen"]), type(self.evo).call

        def slow(service, action, **kw):
            said = real(dev, service, action, **kw)
            return {**said, "CurrentTransportState": "STOPPED"} if action == "GetTransportInfo" else said

        with mock.patch.object(dev, "call", slow):
            player.choose(PHONE, phone, self.names["kitchen"])
        self.assertEqual(self._queues(speaker, kitchen, phone), [[], [1, 2], [3]])

    def test_the_phone_that_is_left_is_silent_also_when_its_page_was_not_heard_of(self):
        speaker, kitchen, phone = self._one_for_all_and_one_on_the_phone()
        self.phone.seen = time.time() - 200
        player.choose(PHONE, phone, self.names["kitchen"])
        self.assertEqual(self._queues(speaker, kitchen, phone), [[], [1, 2], [3]])
        self.assertEqual(renderers.load_settings()["renderer_udn"], self.names["kitchen"])
        before = {"cmd": self.phone.cmd - 1, "uri": self.phone.uri, "state": "PLAYING", "position": 20}
        self.assertEqual(self.phone.sync(self.phone.tab or "t", before)["want"], "PAUSED_PLAYBACK")

    def test_right_after_a_start_the_device_of_all_is_asked_whether_it_plays(self):
        speaker, kitchen, phone = self._one_for_all_and_one_on_the_phone()
        speaker.transport, speaker.looked = "NO_MEDIA_PRESENT", False
        player.choose(PHONE, phone, self.names["kitchen"])
        self.assertEqual(self._queues(speaker, kitchen, phone), [[], [1, 2], [3]])

    def test_a_device_that_does_not_wake_up_costs_nobody_a_queue(self):
        for playing in (True, False):
            with self.subTest(playing=playing):
                if not playing:
                    self.doCleanups()
                    self.tearDown()
                    self.setUp()
                speaker, kitchen, phone = self._one_for_all_and_one_on_the_phone()
                if not playing:
                    self.evo.transport = "PAUSED_PLAYBACK"
                    speaker._poll()
                with mock.patch.object(kitchen, "wake", side_effect=player.UpnpError("asleep")), self.assertRaises(player.UpnpError):
                    player.choose(PHONE, phone, self.names["kitchen"])
                self.assertEqual(self._queues(speaker, kitchen, phone), [[1, 2], [], [3]])
                self.assertEqual(renderers.load_settings()["renderer_udn"], self.names["speaker"])

    def test_the_settings_of_a_phone_are_its_own(self):
        httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=httpd.serve_forever, daemon=True).start()
        try:
            for what, body in (
                ("max_volume", {"max_volume": 10}),
                ("power", {"on": False}),
                ("idle_sleep", {"minutes": 10}),
                ("levelling", {"on": True}),
                ("meters", {}),
            ):
                req = urllib.request.Request(f"http://127.0.0.1:{httpd.server_address[1]}/api/renderers/{what}",
                                             data=json.dumps({"udn": self.names["phone"], **body}).encode(),
                                             headers={"X-Wax-Client": MAC, "Content-Type": "application/json"})  # fmt: skip
                with self.subTest(what), self.assertRaises(urllib.error.HTTPError) as refused:
                    urllib.request.urlopen(req, timeout=5)
                self.assertEqual(refused.exception.code, 403)
        finally:
            httpd.shutdown()
            httpd.server_close()

    def test_a_full_disk_after_the_update_stops_no_server(self):
        renderers.save_settings(renderer_udn=self.names["phone"])
        with mock.patch.object(renderers, "save_settings", side_effect=OSError(28, "No space left on device")), mock.patch("builtins.print"):
            player.start()

    def test_a_test_of_the_device_of_all_is_nothing_to_the_phone(self):
        speaker, _, _ = self._one_for_all_and_one_on_the_phone()
        with mock.patch.object(speaker, "testing", True):
            self.assertEqual(player.choose(PHONE, speaker, self.names["phone"])["zone"], self.names["phone"])

    def test_a_phone_that_was_the_device_of_all_before(self):
        """Saved by an older version: nobody else is on it any more, and its queue stays with it."""
        player.set_queue_mode("shared")
        renderers.save_settings(renderer_udn=self.names["phone"], renderer_location="browser:")
        self.zone("phone").device = self.phone
        self.at["phone"] = self.names["phone"]
        player.zone_for(PHONE, self.at["phone"]).device = self.phone
        self.step({"who": "phone", "plays": [3]})
        self.at["mac"] = self.names["phone"]
        self.step({"who": "mac", "sees": {"listed": ["speaker", "kitchen", "mac"], "on": "", "queue": []}})
        self.step({"who": "mac", "chooses": "speaker"})
        self.step({"who": "phone", "sees": {"on": "phone", "queue": [3], "playing": True}})

    def test_the_update_brings_everybody_back_to_the_last_device_of_the_house(self):
        player.set_queue_mode("shared")
        for n, name in enumerate(("speaker", "kitchen", "phone")):
            pl = player.zone(self.names[name])
            pl.add([n + 1])
            pl._save_queue()
            os.utime(pl.queue_file, (1000 + n, 1000 + n))
        renderers.save_settings(renderer_udn=self.names["phone"], renderer_location="browser:")
        player._zones.clear()
        self.evo.calls.clear()
        player.start()
        self.at = {"mac": self.names["phone"], "phone": self.names["phone"]}
        self.assertEqual([self.called[self.zone(who).zone_udn()] for who in ("mac", "phone")], ["kitchen", "phone"])
        self.assertEqual([[e.track for e in self.zone(who).queue] for who in ("mac", "phone")], [[2], [3]])
        self.play_on()
        said = [c for name in ("speaker", "kitchen") for c in renderers.get(self.names[name]).calls if not c.startswith("Get")]
        self.assertEqual(said, [], "nothing starts by itself")


if __name__ == "__main__":
    unittest.main()
