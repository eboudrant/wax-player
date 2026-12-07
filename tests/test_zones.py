"""One player per device (zones): each page chooses its device, a browser plays only for itself, music that plays
goes along to the device chosen next, and the "shared" mode keeps one queue for every page (like before zones)."""

import http.server
import json
import tempfile
import threading
import unittest
import urllib.request
from pathlib import Path

from test_player_logic import ScriptedRenderer

from server import browser, config, database, player, renderers, streammagic
from server.handler import Handler

MAC, PHONE = "mac-browser-0001", "phone-browser-0002"


class ZonesTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        root = Path(self.tmp.name)
        self.saved = (renderers.SETTINGS_FILE, player.POLL_SECONDS, config.DATA_DIR, config.PUBLIC_HOST, player.POLL_ZONES)
        renderers.SETTINGS_FILE, player.POLL_SECONDS, config.DATA_DIR, config.PUBLIC_HOST = root / "settings.json", 3600, root, "127.0.0.1"
        player.POLL_ZONES = False
        database.connect(root / "library.db", root / "user.db")
        c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (1, 'A\x1fa', 'Album', 'Artist', 'A')")
        for n in (1, 2, 3):
            c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)"
                      " VALUES (?, ?, 'A', 0, 0, ?, 'Artist', 'Album', ?, 200, 1)", (n, f"A/0{n}.flac", f"Song {n}", n))  # fmt: skip
        c.commit()
        self.evo = ScriptedRenderer(udn="uuid:evo")
        streammagic._known[self.evo.udn] = False
        player._action_cache[self.evo.udn] = {"SetAVTransportURI", "Play"}
        with renderers._lock:
            renderers._devices[self.evo.udn] = self.evo
        self.mac = self._browser(MAC, "Chrome on Mac")
        self.phone = self._browser(PHONE, "Safari on iPhone")

    def tearDown(self):
        with renderers._lock:
            for udn in (self.evo.udn, browser.udn_of(MAC), browser.udn_of(PHONE)):
                renderers._devices.pop(udn, None)
        player._zones.clear()
        renderers.SETTINGS_FILE, player.POLL_SECONDS, config.DATA_DIR, config.PUBLIC_HOST, player.POLL_ZONES = self.saved
        self.tmp.cleanup()

    def _browser(self, client, name):
        dev = browser.register(client, name)
        dev.sync("tab", {}, claim=True)
        return dev

    def test_each_browser_plays_for_itself(self):
        mac = player.zone_for(MAC, browser.udn_of(MAC))
        player.choose(MAC, mac, browser.udn_of(MAC))
        mac.play_tracks([1, 2], 0)
        self.assertEqual(player.zone_for(PHONE, browser.udn_of(MAC)).zone_udn(), "", "another browser cannot use it")
        phone = player.zone_for(PHONE, browser.udn_of(PHONE))
        player.choose(PHONE, phone, browser.udn_of(PHONE))
        phone.play_tracks([3], 0)
        self.assertEqual((mac.state()["track"]["title"], phone.state()["track"]["title"]), ("Song 1", "Song 3"), "two queues")
        self.assertEqual(self.mac.want, "PLAYING")
        with self.assertRaises(player.UpnpError):
            player.choose(PHONE, phone, browser.udn_of(MAC))
        listed = [r["udn"] for r in renderers.status(phone.zone_udn(), browser.udn_of(PHONE))["renderers"]]
        self.assertIn(browser.udn_of(PHONE), listed)
        self.assertIn(self.evo.udn, listed)
        self.assertNotIn(browser.udn_of(MAC), listed, "the other browser is not listed")

    def test_music_that_plays_goes_along(self):
        mac = player.zone(browser.udn_of(MAC))
        player.choose(MAC, mac, browser.udn_of(MAC))
        mac.play_tracks([1, 2, 3], 1)
        self.mac.sync("tab", {"cmd": self.mac.cmd, "uri": self.mac.uri, "state": "PLAYING", "position": 42, "duration": 200})
        mac._poll()
        s = player.choose(MAC, mac, self.evo.udn)
        self.assertEqual((s["zone"], s["track"]["title"], s["queue_length"]), (self.evo.udn, "Song 2", 3))
        self.assertEqual(self.evo.transport, "PLAYING")
        self.assertEqual(self.mac.want, "STOPPED", "the browser went quiet")
        self.assertEqual(mac.state()["queue_length"], 0)
        self.assertEqual(player.default_udn(PHONE), self.evo.udn, "a new page starts on the last network device")

    def test_a_device_that_plays_keeps_its_music(self):
        evo = player.zone(self.evo.udn)
        player.choose(PHONE, evo, self.evo.udn)
        evo.play_tracks([3], 0)
        evo._poll()
        mac = player.zone(browser.udn_of(MAC))
        player.choose(MAC, player.zone(""), browser.udn_of(MAC))
        mac.play_tracks([1, 2], 0)
        self.mac.sync("tab", {"cmd": self.mac.cmd, "uri": self.mac.uri, "state": "PLAYING", "position": 10, "duration": 200})
        mac._poll()
        s = player.choose(MAC, mac, self.evo.udn)
        self.assertEqual(s["track"]["title"], "Song 3", "the Evo goes on with its own music")
        self.assertEqual(mac.state()["track"]["title"], "Song 1", "and the browser's music stays there")

    def test_a_paused_queue_stays_where_it_is(self):
        mac = player.zone(browser.udn_of(MAC))
        player.choose(MAC, mac, browser.udn_of(MAC))
        mac.play_tracks([1], 0)
        mac.pause()
        s = player.choose(MAC, mac, self.evo.udn)
        self.assertEqual(s["queue_length"], 0)
        self.assertEqual(mac.state()["queue_length"], 1)

    def test_shared_mode_is_one_queue_for_every_page(self):
        player.set_queue_mode("shared")
        first = player.zone_for(PHONE, "")
        player.choose(PHONE, first, self.evo.udn)
        evo = player.zone_for(PHONE, browser.udn_of(PHONE))
        self.assertIs(evo, player.zone(self.evo.udn), "the page's own choice does not count")
        evo.play_tracks([1, 2], 0)
        self.evo.transport = "PAUSED_PLAYBACK"
        evo._poll()
        s = player.choose(MAC, player.zone_for(MAC, ""), browser.udn_of(MAC))
        self.assertEqual((s["zone"], s["queue_length"], s["transport"]), (browser.udn_of(MAC), 2, "STOPPED"), "paused, moved")
        self.assertIs(player.zone_for(PHONE, ""), player.zone(browser.udn_of(MAC)), "every page follows")
        listed = [r["udn"] for r in renderers.status(browser.udn_of(MAC), browser.udn_of(PHONE), "shared")["renderers"]]
        self.assertIn(browser.udn_of(MAC), listed, "the current device is seen by all")
        with self.assertRaises(ValueError):
            player.set_queue_mode("other")

    def test_incognito_is_one_setting(self):
        a, b = player.zone(self.evo.udn), player.zone(browser.udn_of(MAC))
        a.set_incognito(True)
        self.assertTrue(b.state()["incognito"])
        b.set_incognito(False)
        self.assertFalse(a.state()["incognito"])

    def test_queues_are_kept_per_device_and_the_old_queue_file_is_taken(self):
        renderers.save_settings(renderer_udn=self.evo.udn)
        (config.DATA_DIR / "queue.json").write_text(json.dumps({"index": 0, "paths": ["A/01.flac", "A/02.flac"], "entries": [5, 6]}))
        pl = player.start()
        self.assertEqual((pl.zone_udn(), pl.state()["queue_length"]), (self.evo.udn, 2), "before zones: the saved device's")
        self.assertFalse((config.DATA_DIR / "queue.json").exists())
        mac = player.zone(browser.udn_of(MAC))
        mac.add([3])
        mac._save_queue()
        pl._save_queue()
        player._zones.clear()
        player.start()
        self.assertEqual(player.zone(self.evo.udn).state()["queue_length"], 2, "after a restart")
        self.assertNotIn(browser.udn_of(MAC), player._zones, "a browser's comes back with its page")
        self.assertEqual(player.zone(browser.udn_of(MAC)).state()["queue_length"], 1)

    def test_requests_name_their_device(self):
        httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=httpd.serve_forever, daemon=True).start()
        base = f"http://127.0.0.1:{httpd.server_address[1]}"

        def call(path, client, zone, body=None):
            req = urllib.request.Request(base + path, data=json.dumps(body).encode() if body is not None else None,
                                         headers={"X-Wax-Client": client, "X-Wax-Zone": zone, "Content-Type": "application/json"})  # fmt: skip
            with urllib.request.urlopen(req, timeout=5) as r:
                return json.loads(r.read())

        try:
            mac = browser.udn_of(MAC)
            self.assertEqual(call("/api/renderers/select", MAC, "", {"udn": mac})["zone"], mac)
            self.assertEqual(call("/api/player/play", MAC, mac, {"track_ids": [1]})["track"]["title"], "Song 1")
            self.assertEqual(call("/api/player", PHONE, mac)["zone"], "", "not the phone's to see")
            self.assertEqual(call("/api/player/queue", MAC, mac)["items"][0]["title"], "Song 1")
            listed = [r["udn"] for r in call("/api/renderers", PHONE, "")["renderers"]]
            self.assertNotIn(mac, listed)
            self.assertEqual(call("/api/settings/queue_mode", MAC, mac, {"mode": "shared"})["queue_mode"], "shared")
            self.assertEqual(call("/api/renderers", PHONE, "")["queue_mode"], "shared")
            self.assertEqual(call("/api/player", PHONE, "")["zone"], mac, "the page that switched keeps its device, for all")
        finally:
            httpd.shutdown()
            httpd.server_close()


if __name__ == "__main__":
    unittest.main()
