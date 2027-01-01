"""What somebody who signed in finds at the port for outside (server/door.py): the music, what is theirs, their own browser, and nothing of the house."""

import gzip
import http.client
import json
import os
import re
import secrets
import socket
import threading
import time
import unittest
from unittest import mock

from server import (
    admins,
    browser,
    config,
    database,
    door,
    events,
    handler,
    hello,
    history,
    invitation,
    levelling,
    pagefiles,
    player,
    playlists,
    podcasts,
    profiles,
    renderers,
    seektime,
    signin,
    smaller,
    streamed,
    userdata,
    waveform,
)
from server.handler import Handler
from server.upnp.device import MEDIA_RENDERER, Device
from tests import test_door, test_podcastfeed, test_signin

KIM, SAM = "kim@example.com", "sam@example.com"
C1, C2, C3 = "browser-of-kim-1", "browser-of-sam-1", "browser-at-home-1"


class OutsideTest(test_door.Doors):
    def setUp(self):
        super().setUp()
        for obj, name, value in (
            (config, "MUSIC_DIR", self.root / "secret-music"), (config, "MUSIC_DIR_DISPLAY", "/volume9/secret-music"), (config, "METADATA_ONLINE", False),
            (renderers, "SETTINGS_FILE", self.root / "settings.json"), (player, "POLL_ZONES", False), (player, "player", None),
        ):  # fmt: skip
            p = mock.patch.object(obj, name, value)
            p.start()
            self.addCleanup(p.stop)
        p = mock.patch("builtins.print")
        p.start()
        self.addCleanup(p.stop)
        self.addCleanup(player._zones.clear)
        self.addCleanup(renderers._devices.clear)
        signin._read.clear()
        self.pin()
        c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder, track_count) VALUES (1, 'A\x1fa', 'Album', 'Artist', 'A', 2)")
        (config.MUSIC_DIR / "A").mkdir(parents=True)
        for n in (1, 2):
            (config.MUSIC_DIR / f"A/0{n}.flac").write_bytes(b"x" * 600_000)
            c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, codec, album_id)"
                      " VALUES (?, ?, 'A', 0, 0, ?, 'Artist', 'Album', ?, 200, 'flac', 1)", (n, f"A/0{n}.flac", f"Song {n}", n))  # fmt: skip
        c.commit()
        database.rebuild_search_index()
        self.sam = profiles.add("Sam the second", None, False)
        self.dev = Device("http://192.0.2.7/d.xml", "uuid:living", "The living room", "Maker", "Model", MEDIA_RENDERER, {})
        renderers._devices[self.dev.udn] = self.dev
        renderers.save_settings(renderer_udn=self.dev.udn, renderer_location=self.dev.location)
        signin._save(
            "google-signin.json", {**test_signin.CLIENT, "people": [{"address": a, "profile": p, "mark": "m"} for a, p in ((KIM, "main"), (SAM, self.sam))]}
        )
        now = time.time()
        signin._save(
            "signed-in.json", {"sessions": {signin._hash(k): {"address": a, "mark": "m", "made": now, "used": now} for k, a in (("kim", KIM), ("sam", SAM))}}
        )

    def out(self, who, method, path, body=None, client="", **h):
        h["Cookie"] = f"{door.SESSION}={who}"
        if client:
            h["X_Wax_Client"] = client
        if body is not None:
            h["Content_Type"] = "application/json"
        status, headers, said = self.ask(self.door, method, path, json.dumps(body) if body is not None else None, **h)
        return status, json.loads(said) if headers.get("Content-Type", "").startswith("application/json") else said

    GETS = """/ /api/hello /api/status /api/setup /api/profiles /api/albums /api/albums/1 /api/tracks /api/catalog /api/search?q=song /api/tags /api/labels
        /api/liked/tracks
        /api/history /api/stats /api/stats/library /api/stats/listening /api/playing /api/renderers /api/player /api/player/queue
        /api/playlists /api/podcasts /auth/me""".split()

    def test_one_person_has_so_many_browsers(self):
        mine = [f"browser-of-sam-{n:02d}" for n in range(player.EACH_BROWSERS + 1)]
        with mock.patch.object(player, "_syncs", return_value=True):  # all have their page open
            for c in mine[:-1]:
                self.assertEqual(self.out("sam", "GET", "/api/player", client=c)[0], 200)
            status, said = self.out("sam", "GET", "/api/player", client=mine[-1])
            self.assertGreaterEqual(status, 400)
            self.assertIn("too many of your browsers", said["error"])
            self.assertEqual(self.out("kim", "GET", "/api/player", client=C1)[0], 200, "there is room for another person")
        self.assertEqual(self.out("sam", "GET", "/api/player", client=mine[-1])[0], 200, "one that is closed makes room")

    def test_what_it_can_do_is_said_to_who_is_in(self):
        self.assertEqual(json.loads(self.ask(self.door, "GET", "/api/hello")[2]), {"app": "wax-player", "api": hello.API}, "a stranger")
        self.assertEqual(self.out("sam", "GET", "/api/hello")[1]["can"], list(hello.CAN))
        at_home = json.loads(self.ask(self.home, "GET", "/api/hello")[2])["can"]
        self.assertEqual(at_home, list(hello.CAN))

    def test_the_page_is_the_same_packed(self):
        cookie = f"{door.SESSION}=sam"
        status, plain, page = self.ask(self.door, "GET", "/", Cookie=cookie)
        self.assertEqual((status, plain.get("Content-Encoding")), (200, None))
        status, headers, packed = self.ask(self.door, "GET", "/", Cookie=cookie, Accept_Encoding="gzip")
        self.assertEqual((status, headers["Content-Encoding"]), (200, "gzip"))
        self.assertIn("Accept-Encoding", headers["Vary"])
        self.assertEqual(gzip.decompress(packed), page)
        self.assertLess(len(packed), len(page))

    def test_nothing_of_the_house_in_any_answer(self):
        self.podcasts_on()
        with profiles.use(self.sam):
            userdata.set_like("album", 1, True)
        history.open_listen(1, 0, self.dev.name)  # at home
        scan = {**__import__("server.scanner", fromlist=["x"]).state(), "error": "/volume9/secret-music is away"}
        scan["arriving"] = {**scan["arriving"], "folders": 3}
        album = database.get_album
        in_two = {"paths": ["/volume9/secret-music/A", "/volume9/secret-music/B"], "set_hint": {"folder": "/volume9/secret-music"}}
        with (
            mock.patch("server.scanner.state", lambda: scan),
            mock.patch.object(database, "get_album", lambda *a, **k: {**album(*a, **k), **in_two}),
            mock.patch.object(player, "now_playing", lambda: {"devices": [{"name": "The living room"}]}),
        ):
            self.assertEqual(self.out("kim", "GET", "/api/status")[1]["scan"]["arriving"]["folders"], 0)
            for path in self.GETS:
                status, said = self.out("kim", "GET", path, client=C1)
                self.assertEqual(status, 200, path)
                said = said.decode() if isinstance(said, bytes) else json.dumps(said)
                for word in ("secret-music", str(self.root), "living", "192.0.2.7", "Sam the second", self.sam, f"{C1}@"):
                    self.assertNotIn(word, said, path)
        self.assertEqual(self.out("kim", "GET", "/api/status")[1]["admin"], {"pin": True, "device": False, "may": False})
        self.assertEqual([i["track_id"] for i in self.out("kim", "GET", "/api/history")[1]["items"]], [1], "their own, all the same")
        self.assertIn("The living room", str(self.ask(self.home, "GET", "/api/history")[2]))
        self.assertIn("secret-music", str(json.loads(self.ask(self.home, "GET", "/api/albums/1")[2])), "at home it is there")
        with mock.patch.object(database, "list_albums", side_effect=OSError(2, "gone", "/volume9/secret-music")):
            self.assertEqual(self.out("kim", "GET", "/api/albums"), (500, {"error": "server error"}))

    def test_no_answer_is_kept_on_the_way(self):
        """Each is for one person, and says so once."""
        ask = [("GET", p, {}) for p in (*self.GETS, "/media/1", "/media/1.flac", "/api/files/1", "/media/9", "/static/js/player.js", "/api/nothing")]
        ask += [("GET", "/media/1.flac", {"Range": r}) for r in ("bytes=0-99", "bytes=9000000-")]
        ask += [("GET", p, {}) for p in ("/auth/", "/auth/google", "/art/abc-300.jpg")]
        ask += [("HEAD", "/media/1.flac", {}), ("HEAD", "/api/events", {}), ("PUT", "/", {}), ("POST", "/api/like", {})]
        tag = self.ask(self.door, "GET", "/static/js/player.js", Cookie=f"{door.SESSION}=kim")[1]["ETag"]
        ask.append(("GET", "/static/js/player.js", {"If_None_Match": tag}))
        seen = set()
        for method, path, h in ask:
            for who in ("kim", "nobody"):
                status, headers, _ = self.ask(self.door, method, path, Cookie=f"{door.SESSION}={who}", X_Wax_Client=C1, **h)
                said = headers.get_all("Cache-Control") or []
                self.assertEqual(len(said), 1, (method, path, h, who, status, said))
                self.assertRegex(said[0], r"private|no-store", (method, path, h, who, status))
                seen.add(status)
        self.assertLessEqual({200, 206, 303, 304, 401, 404, 416}, seen)
        self.assertEqual(self.ask(self.door, "GET", "/media/1.flac", Cookie=f"{door.SESSION}=kim", Range="bytes=0-99")[0], 206)
        self.assertNotIn("private", str(self.ask(self.home, "GET", "/media/1.flac")[1]), "at home as before")

    def test_what_a_stranger_sends_along_is_not_waited_for(self):
        with mock.patch.object(door, "REST", 0.3):
            for drip in (False, True):
                with socket.create_connection(self.door, timeout=10) as s:
                    began = time.monotonic()
                    s.sendall(b"POST /api/like HTTP/1.1\r\nContent-Type: application/json\r\nContent-Length: 60000\r\n\r\n{")
                    if drip:
                        threading.Thread(target=self._drip, args=(s,), daemon=True).start()
                    self.assertIn(b" 401 ", self._end(s), "answered all the same")
                    self.assertLess(time.monotonic() - began, 2)
        self.assertEqual(self.ask(self.door, "POST", "/api/like", "x" * 60_000, Content_Type="application/json")[0], 401, "a whole one is taken")

    def test_the_players_own_error_names_no_folder(self):
        self.sync("kim", C1)
        with mock.patch.object(player.Path, "write_text", side_effect=OSError(28, "No space left on device", "/volume9/secret-music/x")):
            self.out("kim", "POST", "/api/player/play", {"album_id": 1}, client=C1)
            pl = player.existing_zone(browser.udn_of(C1, KIM))
            pl._save_queue()
            self.assertEqual(self.out("kim", "GET", "/api/player", client=C1)[1]["error"], "could not save the queue: No space left on device")

    def test_what_is_not_there(self):
        """Every address the handler names, but for a list that is written out here too: something new is closed until it is added to both."""
        there = {("GET", p.partition("?")[0]) for p in self.GETS} | {
            ("GET", "/index.html"),
            ("GET", "/api/events"),
            ("GET", "/media/1"),
            ("GET", "/api/files/1"),
        }
        there |= {("POST", f"/api/{p}") for p in ("like", "outbox", "playlists", "browser/sync", "browser/select", "browser/bye")}
        asked = [(m, p) for p in sorted(test_door.routes()) for m in ("GET", "POST") if (m, p) not in there]
        asked += [
            ("GET", p)
            for p in (
                "/static/lab/",
                "/static/lab/index.html",
                "/static/%6cab/index.html",
                "/static/x/../lab/index.html",
                "/static/./lab/index.html",
                "/static//lab/index.html",
            )
        ]
        asked += [
            ("GET", p)
            for p in (
                "/static/LAB/index.html",
                "/static/js/..%2flab/index.html",
                "/api/player/art",
                "/api/albums/1/covers",
                "/api/albums/1/details",
                "/api/albums/01x",
            )
        ]
        asked += [
            ("GET", p)
            for p in (
                "/api/tracks/1234567890123/waveform",
                "/api/backup/download/x.zip",
                "/api/log",
                "/api/log/file",
                "/calibration/clicks.wav",
                "/api/outside",
                "/api/settings",
            )
        ]
        asked += [
            ("POST", p) for p in ("/api/albums/1/cover", "/api/albums/1/cover/upload", "/api/albums/1/details", "/api/renderers/select", "/api/player/wake")
        ]
        asked += [
            ("POST", p) for p in ("/api/settings/theme", "/api/admin/unlock", "/api/scan", "/api/library/trash/empty", "/api/profiles", "/api/history/limit")
        ]
        for method, path in asked:
            by_name = ("GET", path) if path in ("/static/", "/static/...", "/api/files/1.1", "/media/1.1", "/art/1-1.jpg") else None
            if (method, path.rstrip("/")) in there or (method, path) == by_name:  # music, pictures and the page's files: these are there
                continue
            status, said = self.out("kim", method, path, {} if method == "POST" else None, client=C1)
            if (method, path) in self.COMMANDS or (method, path) == ("POST", "/api/podcasts/bookmark"):
                self.assertNotEqual(status, 403, path)
            else:
                self.assertEqual((status, said), (403, {"error": "this is only there at home"}), f"{method} {path}")

    COMMANDS = {
        ("POST", f"/api/player/{c}")
        for c in """play pause resume stop next previous seek volume repeat shuffle sleep queue/add queue/remove queue/move
        queue/jump queue/clear""".split()
    } | {("POST", "/api/albums/1/tags"), ("POST", "/api/history/1/play"), ("GET", "/api/tracks/1/waveform"), ("GET", "/api/tracks/1/meters")}

    def test_each_as_themselves(self):
        self.assertEqual(self.out("kim", "POST", "/api/like", {"kind": "album", "id": 1, "liked": True}, X_Wax_Profile=self.sam)[0], 200)
        liked = lambda who, **h: self.out(who, "GET", "/api/albums?profile=main", **h)[1][0]["liked"]  # noqa: E731
        self.assertEqual((bool(liked("kim")), bool(liked("sam")), bool(liked("sam", X_Wax_Profile="main"))), (True, False, False))
        self.assertEqual([p["name"] for p in self.out("sam", "GET", "/api/profiles")[1]["profiles"]], ["Sam the second"])
        self.assertEqual(self.out("sam", "GET", "/api/status?profile=main")[1]["profile"], self.sam)
        now = time.time()
        line = lambda i, who: {"id": f"a-line-of-a-client-{i}", "what": "like", "at": now, "profile": who, "kind": "track", "key": "A/01.flac", "on": True}  # noqa: E731
        body = {"server": database.server_id(), "now": now, "before": None, "lines": [line(1, "main"), line(2, self.sam)]}
        said = self.out("sam", "POST", "/api/outbox", body)[1]
        self.assertEqual([(a["is"], a.get("why")) for a in said["lines"]], [("refused", "profile"), ("taken", None)])
        listen = lambda who: history.open_listen(1, 0, "x", who)  # noqa: E731
        with profiles.use("main"):
            n = listen("main")
        self.assertEqual(self.out("sam", "GET", "/api/history")[1].get("items", self.out("sam", "GET", "/api/history")[1].get("listens")), [])
        self.assertNotEqual(self.out("sam", "POST", f"/api/history/{n}/play", {}, client=C2)[0], 200, "somebody else's listen")

    def test_an_admin_is_a_listener_here(self):
        """Whichever profile it is (the first one may be none), and with the PIN typed at home."""
        profiles.change(self.sam, {"admin": True})
        profiles.change("main", {"admin": False})
        with profiles.use(self.sam):
            token = admins.set_pin("4821", "1357")
        for who in ("kim", "sam"):
            for h in ({}, {"X_Wax_Admin": token, "X_Wax_Profile": self.sam}):
                with self.subTest(who=who, h=bool(h)):
                    said = self.out(who, "GET", "/api/profiles", **h)[1]
                    self.assertEqual([p["admin"] for p in said["profiles"]], [False])
                    self.assertEqual((said["admin"], self.out(who, "GET", "/api/status", **h)[1]["admin"]), (door.NOBODY, door.NOBODY))
                    for method, path, body in (("GET", "/api/outside", None), ("POST", "/api/outside/people", {"address": SAM, "profile": "main"}),
                                               ("POST", "/api/profiles/main", {"admin": True}), ("POST", "/api/admin/unlock", {"pin": "4821"})):  # fmt: skip
                        self.assertEqual(self.out(who, method, path, body, **h)[0], 403, path)
        self.assertEqual((profiles.is_admin("main"), profiles.is_admin(self.sam)), (False, True))

    # ── playing ──

    def sync(self, who, client, path="sync", **more):
        return self.out(who, "POST", f"/api/browser/{path}", {"client": client, "tab": "t", "name": "Kim's browser", **more}, client=client)

    def test_plays_in_their_own_browser_and_nowhere_else(self):
        living = player.zone(self.dev.udn)
        with mock.patch.object(Device, "call", side_effect=AssertionError("a device of the house was spoken to")):
            self.assertEqual(self.sync("kim", C1)[0], 200)
            status, state = self.sync("kim", C1, "select")
            self.assertEqual((status, state["zone"], state["renderer"]["name"]), (200, f"browser:{C1}", "Kim's browser"))
            # whatever device is named
            for zone in ("", self.dev.udn, f"browser:{C2}", f"browser:{C3}"):
                status, state = self.out("kim", "POST", "/api/player/play", {"album_id": 1}, client=C1, X_Wax_Zone=zone)
                self.assertEqual((status, state["zone"], state["track"]["id"]), (200, f"browser:{C1}", 1), zone)
                self.assertEqual(self.out("kim", "GET", f"/api/player?zone={zone}", client=C1, X_Wax_Zone=zone)[1]["zone"], f"browser:{C1}")
            [mine] = self.out("kim", "GET", "/api/renderers", client=C1)[1]["renderers"]
            self.assertEqual(mine["udn"], f"browser:{C1}")
        self.assertEqual((living.queue, renderers.load_settings()["renderer_udn"]), ([], self.dev.udn), "home is as it was")
        self.assertIn("/media/1", self.sync("kim", C1)[1]["uri"])
        self.assertEqual(self.out("kim", "GET", "/api/player")[0], 503, "a client that does not say which it is gets no other's")

    def at_home(self, path, body, client):
        status, _, said = self.ask(
            self.home, "POST", path, json.dumps(body), X_Wax_Client=client, X_Wax_Zone=f"browser:{client}", Content_Type="application/json"
        )
        return status, json.loads(said)

    def sync_at_home(self, client):
        self.assertEqual(self.at_home("/api/browser/sync", {"client": client, "tab": "h", "name": "Phone", "report": {}}, client)[0], 200)

    def test_the_same_client_at_home_and_outside(self):
        """It goes out of the house, and comes back: each place has its own music, and says nothing of the other. So has another person."""
        for mode in ("device", "shared"):
            renderers.save_settings(queue_mode=mode)
            here = {"client": C1, "tab": "h", "name": "Phone", "report": {}}
            self.assertEqual(self.at_home("/api/browser/select", here, C1)[0], 200)
            self.assertEqual(self.at_home("/api/player/play", {"track_ids": [1, 2, 1]}, C1)[1]["queue_length"], 3)
            for who, track in (("kim", 1), ("sam", 2)):  # while it still plays at home, as far as is known there
                self.assertEqual(self.out(who, "GET", "/api/player", client=C1)[1]["queue_length"], 0, who)
                status, state = self.sync(who, C1, "select")
                self.assertEqual((status, state["queue_length"], state["zone"], state["renderer"]["udn"]), (200, 0, f"browser:{C1}", f"browser:{C1}"))
                status, state = self.out(who, "POST", "/api/player/play", {"track_ids": [track]}, client=C1)
                self.assertEqual((status, state["track"]["id"]), (200, track))
                self.assertIn(f"/media/{track}", self.sync(who, C1)[1]["uri"])
                [mine] = self.out(who, "GET", "/api/renderers", client=C1)[1]["renderers"]
                self.assertEqual((mine["udn"], mine["selected"]), (f"browser:{C1}", True))
            status, headers, said = self.ask(self.home, "GET", "/api/player", X_Wax_Client=C1, X_Wax_Zone=f"browser:{C1}")
            self.assertEqual((status, json.loads(said)["queue_length"]), (200, 3), "home is as it was")
            self.assertEqual(self.at_home("/api/browser/sync", here, C1)[0], 200)
            self.assertEqual(self.sync("kim", C1, "bye")[0], 200)
            self.assertTrue(renderers.get(browser.udn_of(C1)).seen, "gone outside, not at home")
            self.assertTrue(renderers.get(browser.udn_of(C1, SAM)).seen, "nor for the other")
            for who, theirs in (("kim", 1), ("sam", 1)):
                self.assertEqual(self.out(who, "GET", "/api/player", client=C1)[1]["queue_length"], theirs)
            for u in (browser.udn_of(C1), browser.udn_of(C1, KIM), browser.udn_of(C1, SAM)):
                player.end_browser(player._zones[u])
            for f in (self.root / "queues").glob("*.json"):
                f.unlink()

    def test_no_request_names_a_device_outside(self):
        """Not at home either, also where one queue is for all."""
        self.sync("kim", C1)
        self.sync("kim", C1, "select")
        self.out("kim", "POST", "/api/player/play", {"track_ids": [1]}, client=C1)
        inside = browser.udn_of(C1, KIM)
        theirs, was = player.existing_zone(inside), renderers.load_settings()
        version = theirs.version
        for mode in ("device", "shared"):
            renderers.save_settings(queue_mode=mode)
            for client in (C1, C3, inside.partition(":")[2]):
                for h in ({"X_Wax_Client": client}, {"X_Wax_Client": client, "X_Wax_Zone": inside}):
                    self.assertNotEqual(json.loads(self.ask(self.home, "GET", "/api/player", **h)[2])["queue_length"], 1, h)
                    for what, more in (("select", {}), ("power", {"on": False}), ("max_volume", {"max_volume": 5}), ("idle_sleep", {"minutes": 10}),
                                       ("levelling", {"on": True}), ("meters", {"delay_ms": 5}), ("volume_again", {})):  # fmt: skip
                        body = json.dumps({"udn": inside, **more})
                        self.assertEqual(
                            self.ask(self.home, "POST", f"/api/renderers/{what}", body, Content_Type="application/json", **h)[0], 404, (mode, what)
                        )
            with self.assertRaises(player.UpnpError):
                player.choose(C1, player.zone(self.dev.udn), inside)
            self.assertNotIn("@", str(self.ask(self.home, "GET", "/api/renderers", X_Wax_Client=C1)[2]))
        self.assertEqual((renderers.load_settings(), theirs.version), ({**was, "queue_mode": "shared"}, version))
        self.at_home("/api/browser/bye", {"client": inside.partition(":")[2], "tab": "t"}, C1)
        self.assertTrue(renderers.get(inside).seen, "it was not said to have gone")

    def test_what_was_set_for_a_client_at_home_holds_outside(self):
        for what, body in (("max_volume", {"max_volume": 40}), ("levelling", {"on": True}), ("meters", {"delay_ms": 70}), ("idle_sleep", {"minutes": 10})):
            self.sync_at_home(C1)
            self.assertEqual(self.at_home(f"/api/renderers/{what}", {"udn": f"browser:{C1}", **body}, C1)[0], 200, what)
        self.sync("kim", C1)
        state = self.sync("kim", C1, "select")[1]
        self.assertEqual((state["max_volume"], state["meters"]["delay_ms"]), (40, 70))
        [mine] = self.out("kim", "GET", "/api/renderers", client=C1)[1]["renderers"]
        self.assertEqual((mine["max_volume"], mine["levelling"], mine["meters"]["delay_ms"], mine["idle_sleep"]), (40, False, 70, 10), "not levelled twice")
        self.assertEqual((levelling.enabled(browser.udn_of(C1)), levelling.enabled(browser.udn_of(C1, KIM))), (True, False))
        self.out("kim", "POST", "/api/player/volume", {"volume": 90}, client=C1)
        self.assertEqual(renderers.get(browser.udn_of(C1, KIM)).volume, 40)

    def test_another_profile_from_the_owner(self):
        """What is in the queue already is the new one's, also when nothing is pressed."""
        self.sync("kim", C1)
        self.sync("kim", C1, "select")
        self.out("kim", "POST", "/api/player/play", {"album_id": 1}, client=C1)
        pl = player.existing_zone(browser.udn_of(C1, KIM))
        self.assertEqual({e.by for e in pl.queue}, {"main"})
        was = pl.version
        self.sync("kim", C1)
        self.assertEqual(pl.version, was, "nothing changes as long as nothing changed")
        signin.put_person(KIM, self.sam)
        self.sync("kim", C1)
        self.assertEqual({e.by for e in pl.queue}, {self.sam})
        self.assertNotIn("main", str(self.out("kim", "GET", "/api/player/queue", client=C1)[1]))

    def test_a_queue_is_theirs_also_after_a_restart(self):
        self.sync("kim", C1)
        self.sync("kim", C1, "select")
        self.out("kim", "POST", "/api/player/play", {"album_id": 1}, client=C1)
        pl = player._zones[browser.udn_of(C1, KIM)]
        pl._save_queue()
        self.assertEqual(json.loads(pl.queue_file.read_text())["udn"], f"browser:{C1}", "as versions before wrote it")
        player.end_browser(pl)
        for who, address, theirs in (("sam", SAM, 0), ("kim", KIM, 2)):
            self.sync(who, C1)
            self.sync(who, C1, "select")
            self.assertEqual(len(player._zones[browser.udn_of(C1, address)].queue), theirs, who)
        self.assertEqual(player.zone(f"browser:{C1}").queue, [], "nor a browser at home that says it is this one")

    def test_only_the_last_queues_are_kept(self):
        queues = self.root / "queues"
        queues.mkdir(exist_ok=True)
        for n in range(6):
            for whose in ("kim@example.com", "sam@example.com", ""):
                f = player._queue_file(f"browser:{n}", whose)
                f.write_text("{}")
                os.utime(f, (1000 + n, 1000 + n))
        with mock.patch.object(player, "QUEUES_KEPT", 2):
            self.sync("kim", C1)
        old = player._queue_file(f"browser:{C2}", "sam@example.com")
        old.write_text("{}")
        os.utime(old, (1, 1))
        with mock.patch.object(player, "QUEUES_KEPT", 6):
            self.sync("sam", C2)
        self.assertTrue(old.exists(), "the one that comes back just now")
        there = lambda whose: [n for n in range(6) if player._queue_file(f"browser:{n}", whose).exists()]  # noqa: E731
        self.assertEqual((there("kim@example.com"), there("sam@example.com"), there("")), ([4, 5], [*range(6)], [*range(6)]))

    def test_a_playlist_plays_for_its_own_person_only(self):
        ours = playlists.create({"name": "Kim's", "track_ids": [2, 1]})["id"]
        with profiles.use(self.sam):
            theirs = playlists.create({"name": "Sam's", "track_ids": [1]})["id"]
        self.sync("kim", C1)
        self.sync("kim", C1, "select")
        for path in ("/api/player/play", "/api/player/queue/add"):
            status, state = self.out("kim", "POST", path, {"playlist": ours}, client=C1)
            self.assertEqual((status, state["track"]["id"]), (200, 2))
            for h in ({}, {"X_Wax_Profile": self.sam}):  # whatever the request says of who it is
                self.assertEqual(self.out("kim", "POST", path, {"playlist": theirs}, client=C1, **h), (404, {"error": "not found"}))
            self.assertEqual(self.out("kim", "POST", path, {"playlist": "z" * 32}, client=C1), (404, {"error": "not found"}))

    ONE = "one-made-by-chance-1"
    CHANGES = (("add", {"track_ids": [1]}), ("remove", {"items": [1]}), ("put_back", {"items": [1]}), ("move", {"items": [2], "after": 0}),
               ("rename", {"name": "Mine now"}), ("delete", {}), ("restore", {}), ("purge", {}))  # fmt: skip

    def every_way(self, playlist):
        """Each address of a playlist, and the two that play it."""
        yield "GET", f"/api/playlists/{playlist}", None
        for what, body in self.CHANGES:
            yield "POST", f"/api/playlists/{playlist}/{what}", body
        for path in ("/api/player/play", "/api/player/queue/add"):
            yield "POST", path, {"playlist": playlist}

    def as_device(self, method, path, body, key="k", profile=None):
        who = {"session": "s", "device": "d1", "address": "", "profile": profile or self.sam}
        with (
            mock.patch.object(door.invitation, "by_key", lambda k: who if k == key else None),
            mock.patch.object(door.invitation, "by_session", lambda _: who),
            mock.patch.object(door.invitation, "used"),
        ):
            data = None if body is None else json.dumps(body)
            status, _, said = self.ask(self.door, method, path, data, Content_Type="application/json", X_Wax_Key="k", X_Wax_Client="a-device-of-sam-1")
            return status, json.loads(said)

    def test_all_changes_are_tried(self):
        self.assertEqual(tuple(w for w, _ in self.CHANGES), playlists.CHANGES)

    def podcasts_on(self):
        p = mock.patch.object(podcasts, "ready", lambda: True)
        p.start()
        self.addCleanup(p.stop)

    def test_podcasts_of_ones_own(self):
        """What makes the server fetch something is for home; a feed's address may hold a key and is not told."""
        there = mock.Mock(at="", status=200, headers={}), test_podcastfeed.feed(test_podcastfeed.item(1))
        self.assertEqual(self.out("kim", "GET", "/api/podcasts")[0], 404, "off at first")
        self.assertEqual(self.out("kim", "POST", "/api/settings/podcasts", {"on": True})[0], 403, "turned on at home only")
        self.podcasts_on()
        with mock.patch.object(podcasts, "_read", return_value=there), mock.patch.object(config, "METADATA_ONLINE", True):
            podcasts.add(podcasts.look("https://files.example/feed?key=secret")["found"])
            for what in ("look", "add", "check"):
                self.assertEqual(self.out("kim", "POST", f"/api/podcasts/{what}", {"link": "https://files.example/feed"})[0], 403)
        one = self.out("kim", "GET", "/api/podcasts/1")[1]
        self.assertNotIn("secret", json.dumps(one))
        n = one["items"][0]["id"]
        asked = (
            ("GET", "/api/podcasts/1", None),
            ("GET", f"/api/podcasts/episodes/{n}", None),
            ("POST", f"/api/podcasts/episodes/{n}", {"played": True}),
        )
        asked += (("POST", "/api/podcasts/1/remove", {}), ("POST", "/api/podcasts/1/restore", {}))
        for method, path, body in asked:
            self.assertEqual(self.out("sam", method, path, body), (404, {"error": "not found"}), path)
            self.assertEqual(self.out("kim", method, path, body)[0], 200, path)
        self.assertEqual(self.out("sam", "GET", "/api/podcasts")[1], {"podcasts": [], "go_on": None})
        for who, status, likes in (("sam", 404, []), ("kim", 200, [n])):
            self.assertEqual(self.out(who, "POST", "/api/like", {"kind": "episode", "id": n, "liked": True})[0], status)
            self.assertEqual([e["id"] for e in self.out(who, "GET", "/api/podcasts/liked")[1]["items"]], likes)
        mark = {"id": "a" * 32, "episode": n, "position": 5, "comment": "mine"}
        for who, status in (("sam", 404), ("kim", 200), ("sam", 404)):
            self.assertEqual(self.out(who, "POST", "/api/podcasts/bookmark", mark)[0], status)
        self.assertEqual(self.out("sam", "POST", "/api/podcasts/bookmark", {"id": "a" * 32, "gone": True})[0], 200, "only their own number is written down")
        self.assertEqual([m["comment"] for m in self.out("kim", "GET", f"/api/podcasts/episodes/{n}")[1]["marks"]], ["mine"])
        self.assertEqual(self.out("kim", "POST", f"/api/podcasts/episodes/{n}", {"played": "yes"})[0], 400)

    def test_playlists_of_ones_own(self):
        """All that home can do with them, as somebody who signed in and as a device that was let in."""
        self.sync("kim", C1)
        for who, ask in (("kim", lambda *a: self.out("kim", *a, client=C1)), ("device", self.as_device)):
            name = f"list-of-{who}-0123456789"
            status, made = ask("POST", "/api/playlists", {"name": "Sunday", "id": name, "track_ids": [1, 2]})
            self.assertEqual((status, made["tracks"], made["added"]), (200, 2, [1, 2]), who)
            self.assertEqual([p["id"] for p in ask("GET", "/api/playlists", None)[1]["playlists"]], [name])
            for what, body in self.CHANGES:
                if what == "restore":
                    self.assertEqual(ask("GET", f"/api/playlists/{name}", None), (404, {"error": "not found"}), "deleted")
                    self.assertEqual([p["id"] for p in ask("GET", "/api/playlists?deleted=1", None)[1]["playlists"]], [name])
                if what == "purge":
                    self.assertEqual([i["item"] for i in ask("GET", f"/api/playlists/{name}", None)[1]["items"]], [2, 1, 3])
                    ask("POST", f"/api/playlists/{name}/delete", {})
                self.assertEqual(ask("POST", f"/api/playlists/{name}/{what}", body)[0], 200, (who, what))
            self.assertEqual(ask("GET", "/api/playlists", None)[1], {"playlists": [], "deleted": 0})

    def test_a_playlist_of_somebody_else_is_not_there(self):
        """To the letter the same as one that never was, whoever asks and whatever they say of who they are; and nothing happens to it."""
        for c, who in ((C1, "kim"), (C2, "sam")):
            self.sync(who, c)
        ours = playlists.create({"name": "Kim's", "track_ids": [1, 2]})["id"]
        gone = playlists.create({"name": "Gone", "track_ids": [1, 2]})["id"]
        playlists.change(gone, "delete", {})
        before = playlists.get(ours), playlists.listing(deleted=True)
        asks = (
            lambda *a: self.out("sam", *a, client=C2),
            lambda *a: self.out("sam", *a, client=C2, X_Wax_Profile="main", X_Wax_Admin=self.token),
            self.as_device,
        )
        for ask in asks:
            for theirs in (ours, gone, "never-made-by-anybody"):
                for method, path, body in self.every_way(theirs):
                    self.assertEqual(ask(method, path, body), (404, {"error": "not found"}), (method, path))
            self.assertEqual(ask("GET", "/api/playlists?track=1", None)[1], {"playlists": [], "deleted": 0})
            self.assertEqual(ask("GET", "/api/playlists?deleted=1", None)[1], {"playlists": [], "deleted": 0})
            for theirs in (ours, gone):
                self.assertEqual(ask("POST", "/api/playlists", {"name": "x", "id": theirs}), (409, {"error": "choose another id"}))
        for method, path, body in self.every_way(ours):  # nor is a page of one's own from before a way to it
            status, headers, said = self.ask(self.door, method, path, body and json.dumps(body), Cookie=f"{door.SESSION}=sam", If_None_Match="*",
                                             Content_Type="application/json", X_Wax_Client=C2)  # fmt: skip
            self.assertEqual((status, said, headers.get("ETag")), (404, b'{"error": "not found"}', None), path)
        self.assertEqual((playlists.get(ours), playlists.listing(deleted=True)), before)

    def test_playlists_are_shut_for_strangers_and_other_websites(self):
        ours = playlists.create({"name": "Kim's", "track_ids": [1, 2]})["id"]
        before = playlists.get(ours)
        every = [("GET", "/api/playlists", None), ("GET", "/api/playlists?deleted=1", None), ("POST", "/api/playlists", {"name": "x"}),
                 *self.every_way(ours), *self.every_way("never-made-by-anybody")]  # fmt: skip
        with mock.patch.object(playlists, "_mine", side_effect=AssertionError("asked for a stranger")):
            for method, path, body in every:
                data = body if body is None else json.dumps(body)
                for h in ({}, {"X_Wax_Profile": "main", "X_Wax_Admin": self.token}, {"Cookie": f"{door.SESSION}=nobody"}):
                    status, _, said = self.ask(self.door, method, path, data, Content_Type="application/json", **h)
                    self.assertEqual((status, json.loads(said)), (401, {"error": "sign in first", "sign_in": True}), path)
                if method == "POST":
                    status, said = self.out("kim", method, path, body, client=C1, Origin="https://elsewhere.example")
                    self.assertEqual((status, said), (403, {"error": "this did not come from Wax Player's own page"}), path)
        self.assertEqual(self.out("kim", "GET", f"/api/playlists/{ours}")[1], before)
        self.addCleanup(signin._ended.clear)
        self.assertEqual(self.out("kim", "POST", "/auth/out", {})[0], 200)
        for method, path, body in every:
            self.assertEqual(self.out("kim", method, path, body)[0], 401, "signed out")
        self.assertEqual(playlists.get(ours), before)

    def test_no_other_word_of_a_playlist_answers(self):
        for method, tail in (("POST", "/share"), ("POST", "/add/x"), ("POST", ""), ("GET", "/add"), ("GET", "/x"), ("DELETE", "")):
            self.assertEqual(self.out("kim", method, f"/api/playlists/{self.ONE}{tail}", None if method == "GET" else {})[0], 403, (method, tail))
        for bad in ("short", "x" * 65, "..%2f..%2fdata%2fuser", self.ONE + "%0a"):
            self.assertEqual(self.out("kim", "GET", f"/api/playlists/{bad}")[0], 403, bad)

    def test_a_playlist_says_nothing_of_the_house(self):
        ours = self.out("kim", "POST", "/api/playlists", {"name": "Sunday", "track_ids": [1, 2]})[1]["id"]
        c = database.conn()
        c.execute("DELETE FROM tracks WHERE id = 2")
        c.commit()
        with mock.patch("builtins.print") as told:
            said = [self.out("kim", "GET", p)[1] for p in (f"/api/playlists/{ours}", "/api/playlists", "/api/playlists?track=1")]
            said += [self.out("kim", "POST", f"/api/playlists/{ours}/{what}", body)[1] for what, body in self.CHANGES[:5]]
        self.assertEqual([i["id"] for i in said[0]["items"]], [1, None])
        self.assertEqual(set(said[0]["items"][1]), {"item", "id", "title", "artist", "album", "album_id", "art_hash", "duration", "liked"})
        for no in ("secret-music", "volume9", ".flac", "A/0"):
            self.assertNotIn(no, json.dumps(said))
        lines = [str(call.args[0]) for call in told.call_args_list]
        self.assertTrue(any("/api/playlists/.../rename" in x for x in lines), lines)
        self.assertFalse([x for x in lines if ours in x])
        headers = self.ask(self.door, "GET", "/api/playlists", Cookie=f"{door.SESSION}=kim")[1]
        self.assertIn("private", headers["Cache-Control"])
        self.assertIn("Cookie", headers["Vary"])

    def test_a_change_of_a_playlist_has_its_size_and_its_turn(self):
        ours = playlists.create({"name": "Sunday", "track_ids": [1, 2]})["id"]

        def body(size):  # of many tracks that are not there, and one that is
            return json.dumps({"track_ids": [1]}).ljust(size)

        def ask(where, size):
            h = {"Cookie": f"{door.SESSION}=kim"} if where == self.door else {}
            status, _, said = self.ask(where, "POST", f"/api/playlists/{ours}/add", body(size), Content_Type="application/json", **h)
            return status, json.loads(said).get("error")

        self.assertEqual(ask(self.door, 64 * 1024), (200, None))
        for size in (64 * 1024 + 1, 900_000):
            self.assertEqual(ask(self.door, size), (413, "the request is too big"))
            self.assertEqual(ask(self.home, size), (200, None))
        self.sync("kim", C1)
        before = playlists.get(ours)
        busy = [("GET", "/api/playlists", None), ("POST", "/api/playlists", {"name": "x"}), *self.every_way(ours)]
        with mock.patch.object(door, "HEAVY_WAIT", 0.02), door._reading:
            for method, path, what in busy:
                status, said = self.out("kim", method, path, what, client=C1)
                self.assertEqual((status, said["error"]), (409 if "player" in path else 503, door.BUSY), path)
        self.settles(lambda: (door._reading._value, dict(door._heavy._now)), (1, {}), "every turn given back")
        self.assertEqual(playlists.get(ours), before)
        with mock.patch.object(door, "MOST_HEAVY", 0), mock.patch.object(door, "_heavy", door.Each(0)):
            self.assertEqual({self.out("kim", m, p, b, client=C1)[1]["error"] for m, p, b in busy}, {door.BUSY})

    def test_a_long_playlist_is_not_read_to_be_refused(self):
        self.sync("kim", C1)
        ours = playlists.create({"name": "Long", "track_ids": [1, 2, 1, 2]})["id"]
        for path in ("/api/player/play", "/api/player/queue/add"):
            with mock.patch.object(player, "MOST_OUTSIDE", 3), mock.patch.object(playlists, "get", side_effect=AssertionError("read")):
                status, said = self.out("kim", "POST", path, {"playlist": ours}, client=C1)
            self.assertEqual((status, said["error"]), (409, "from outside, a queue holds 3 tracks at most"))
        self.settles(lambda: door._reading._value, 1, "the turn given back")

    def test_what_counts_to_play_and_for_how_long(self):
        """What can be played, not what was taken out or is gone; and nobody waits for the player."""
        self.sync("kim", C1)
        self.sync("kim", C1, "select")
        c = database.conn()
        c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, codec, album_id)"
                  " VALUES (3, 'A/03.flac', 'A', 0, 0, 'Song 3', 'Artist', 'Album', 3, 200, 'flac', 1)")  # fmt: skip
        ours = playlists.create({"name": "Mixed", "track_ids": [1, 2, 1, 2, 3]})["id"]
        playlists.change(ours, "remove", {"items": [4]})
        c.execute("DELETE FROM tracks WHERE id = 3")
        c.commit()
        turns, play = [], player.Player.play_tracks

        def played(pl, *a):
            turns.append(door._reading._value)
            return play(pl, *a)

        with mock.patch.object(player, "MOST_OUTSIDE", 3), mock.patch.object(player.Player, "play_tracks", played):
            status, state = self.out("kim", "POST", "/api/player/play", {"playlist": ours}, client=C1)
        self.assertEqual((status, state["queue_length"], turns), (200, 3, [1]))

    def test_a_queue_has_an_end(self):
        self.sync("kim", C1)
        self.sync("kim", C1, "select")
        with mock.patch.object(player, "MOST_OUTSIDE", 3):
            self.assertEqual(self.out("kim", "POST", "/api/player/play", {"track_ids": [1, 2, 1, 2]}, client=C1)[0], 409)
            self.assertEqual(self.out("kim", "POST", "/api/player/play", {"track_ids": [1, 2]}, client=C1)[0], 200)
            self.assertEqual(self.out("kim", "POST", "/api/player/queue/add", {"track_ids": [1, 2]}, client=C1)[0], 409)
            self.assertEqual(self.out("kim", "POST", "/api/player/queue/add", {"track_ids": [1]}, client=C1)[0], 200)
            player.zone(self.dev.udn)._room_for(4)  # home has no such end

    def test_the_queue_mode_of_the_house_is_not_theirs(self):
        renderers.save_settings(queue_mode="shared")
        self.sync("kim", C1)
        self.sync("kim", C1, "select")
        self.assertEqual(self.out("kim", "POST", "/api/player/play", {"album_id": 1}, client=C1)[1]["zone"], f"browser:{C1}")
        self.assertEqual(player.zone(self.dev.udn).queue, [])
        self.assertEqual(renderers.load_settings()["renderer_udn"], self.dev.udn)

    def test_a_seek_of_a_device_at_home_does_not_move_their_music(self):
        with mock.patch.object(seektime, "take_hint", side_effect=AssertionError("taken from the device it is for")):
            status, said = self.out("kim", "GET", "/media/1", Range="bytes=599000-")
        self.assertEqual((status, len(said)), (206, 1000))

    # ── nobody uses up the server ──

    def settles(self, look, to, said):
        """The answer is here a moment before its place is free: so the first good one counts, another at once could find it taken."""
        until = time.monotonic() + 5
        while (now := look()) != to and time.monotonic() < until:
            time.sleep(0.01)
        self.assertEqual(now, to, said)

    def test_browsers_for_each(self):
        for n in range(player.EACH_BROWSERS):
            self.assertEqual(self.sync("kim", f"browser-of-kim-{n}")[0], 200)
        self.assertEqual(self.sync("kim", "one-more-browser")[0], 503)
        self.assertEqual(self.sync("sam", C2)[0], 200)
        self.sync("kim", "browser-of-kim-0", "bye")
        self.assertEqual(self.sync("kim", "one-more-browser")[0], 200, "in the place of one that closed")

    def test_answers_music_and_listening_for_each(self):
        for share, path, most in (
            (door._answers, "/api/hello", door.MOST_EACH),
            (door._files, "/media/1", door.MOST_FILES),
            (door._listening, "/api/events", door.MOST_LISTENING),
            (door._drawing, "/api/tracks/1/waveform", door.MOST_DRAWN),
            (door._drawing, "/api/tracks/1/meters", door.MOST_DRAWN),
        ):
            for _ in range(most):
                self.assertTrue(share.enter(KIM))
            self.assertEqual(self.out("kim", "GET", path, client=C1)[0], 503, path)
            if path != "/api/events":
                self.assertNotEqual(self.out("sam", "GET", path)[0], 503, path)
            for _ in range(most):
                share.leave(KIM)
            self.settles(lambda s=share: dict(s._now), {}, "all given back")
        self.assertEqual(self.out("kim", "GET", "/media/1")[0], 200)

    def test_what_plays_is_told_to_nobody_under_an_old_profile(self):
        """Another profile for a person, or for a device of its own: its open connection says nothing more, and ends. The others' go on."""
        key = secrets.token_urlsafe(32)
        device = {"id": "d1", "name": "Tablet", "profile": "main", "made": time.time(), "used": time.time(), "late": False}
        signin._save("devices.json", {"devices": {signin._hash(key): device}, "waiting": {}})
        said = {"n": 0}

        def listen(**headers):
            c = http.client.HTTPConnection(*self.door, timeout=5)
            self.addCleanup(c.close)
            c.request("GET", "/api/events", headers={"X-Wax-Client": C1, **headers})
            r = c.getresponse()
            self.assertEqual(r.status, 200)
            return r

        def event(r):
            line = r.readline()
            return line and r.readline() == b"\n" and json.loads(line.removeprefix(b"data: "))

        for changes, mine in (
            (lambda: signin.put_person(KIM, self.sam), {"Cookie": f"{door.SESSION}=kim"}),
            (lambda: invitation.change("d1", self.sam), {"X-Wax-Key": key}),
        ):
            with (
                mock.patch.object(door, "LOOK_AGAIN", 0.05),
                mock.patch.object(events, "LOOK", 0.01),
                mock.patch.object(handler.Handler, "_glance", lambda h: {"n": said["n"], "who": profiles.current()}),
            ):
                one, other = listen(**mine), listen(Cookie=f"{door.SESSION}=sam")
                self.assertEqual((event(one)["who"], event(other)["who"]), ("main", self.sam))
                time.sleep(0.1)
                changes()
                said["n"] += 1
                self.assertEqual(event(other)["n"], said["n"])
                self.assertFalse(event(one), "not one word more")
                again = listen(**mine)
                self.assertEqual(event(again)["who"], self.sam, "it comes back as the new one")
                for r in (other, again):
                    r.close()

    def test_heavy_answers_take_turns(self):
        """Home reads the library through the same door: one at a time, whoever asks and however often."""
        now, most, lock, hold = [], [], threading.Lock(), threading.Event()
        albums = database.list_albums

        def slow(*a, **k):
            with lock:
                now.append(1)
                most.append(len(now))
            hold.wait(5)
            with lock:
                now.pop()
            return albums(*a, **k)

        got = []
        ask = lambda who: got.append(self.out(who, "GET", "/api/albums")[0])  # noqa: E731
        with mock.patch.object(database, "list_albums", slow):
            asking = [threading.Thread(target=ask, args=(who,)) for who in ["kim"] * (door.MOST_HEAVY + 3) + ["sam"] * 2]
            for t in asking:
                t.start()
            self.settles(lambda: got, [503] * 3, "more of them do not even wait")
            time.sleep(0.2)
            self.assertEqual(got, [503] * 3, "and the others do")
            self.assertEqual(self.out("kim", "GET", "/api/hello")[0], 200, "what is light goes on")
            hold.set()
            for t in asking:
                t.join(10)
        self.assertEqual((max(most), got.count(200)), (1, door.MOST_HEAVY + 2))
        with mock.patch.object(door, "HEAVY_WAIT", 0.05), door._reading:
            self.assertEqual(self.out("kim", "GET", "/api/albums")[0], 503)
            self.assertEqual(self.out("kim", "POST", "/api/outbox", {})[0], 503, "names are looked for in the whole library")
        self.assertEqual(self.out("kim", "POST", "/api/outbox", {})[0], 400)
        with mock.patch.object(database, "list_albums", side_effect=ValueError):
            for _ in range(3):
                self.out("kim", "GET", "/api/albums")
        self.settles(lambda: (door._reading._value, dict(door._heavy._now)), (1, {}), "every turn given back")

    def test_a_reader_that_dawdles_holds_no_turn(self):
        h = door.DoorHandler.__new__(door.DoorHandler)
        door._reading.acquire()
        h._reads = True
        h._read()
        h._read()
        self.assertEqual(door._reading._value, 1)

    def test_only_their_own_browsers_make_room(self):
        self.sync("sam", C2)
        self.sync("sam", C2, "bye")
        for n in range(player.EACH_BROWSERS):
            self.sync("kim", f"browser-of-kim-{n}")
        self.assertEqual(self.sync("kim", "one-more-browser")[0], 503)
        self.assertIsNotNone(player.existing_zone(browser.udn_of(C2, SAM)))

    def test_a_copy_is_asked_for_by_name(self):
        with mock.patch.object(smaller, "get", side_effect=TimeoutError) as get, mock.patch.object(smaller, "size", return_value=1000):
            self.out("kim", "GET", "/api/files/1?small=1")
        self.assertEqual(get.call_args.args[-2:], (True, KIM))

    def test_the_outline_of_a_file_is_made_as_for_outside(self):
        with (
            mock.patch.object(waveform, "soon") as soon,
            mock.patch.object(smaller, "get", side_effect=TimeoutError),
            mock.patch.object(smaller, "size", return_value=1),
        ):
            for path in ("/api/files/1", "/api/files/2?small=1"):
                self.out("kim", "GET", path)
        self.assertEqual([(c.args[0].name, c.args[2]) for c in soon.call_args_list], [("01.flac", True), ("02.flac", True)])

    def test_music_made_smaller_while_it_plays(self):
        """Two people hear one track of one copy; whoever is taken off the list hears no more of it, the other goes on."""
        c = database.conn()
        for n in (1, 2):  # as a scan would have it
            c.execute("UPDATE tracks SET size = 600000, mtime = ? WHERE id = ?", ((config.MUSIC_DIR / f"A/0{n}.flac").stat().st_mtime, n))
        c.commit()
        go, made = threading.Event(), []
        self.addCleanup(go.set)

        def make(job):
            made.append(job.outside)
            with job.copy.path.open("wb", buffering=0) as f:
                streamed._write(job, f, b"m" * 1000)
                go.wait(10)
                streamed._write(job, f, b"m" * (job.copy.size - 1000))
            return ""

        def listen(who):
            c = http.client.HTTPConnection(*self.door, timeout=10)
            self.addCleanup(c.close)
            c.request("GET", "/api/files/1.mp3?stream=1", headers={"Cookie": f"{door.SESSION}={who}"})
            r = c.getresponse()
            self.assertEqual((r.status, r.headers["Cache-Control"]), (200, "private, no-store"))
            self.assertEqual(r.read(1000), b"m" * 1000)
            return r

        with (
            mock.patch.object(smaller, "DIR", self.root / "smaller"),
            mock.patch.object(smaller, "size", return_value=1000),
            mock.patch.object(smaller, "_sweep_later"),
            mock.patch.object(waveform, "soon"),
            mock.patch.object(streamed, "encoder", return_value="abcdef01"),
            mock.patch.object(streamed, "_make", make),
            mock.patch.object(door, "LOOK_AGAIN", 0.1),
        ):
            self.assertEqual(self.out("kim", "GET", "/api/files/1.mp3?stream=1")[0], 410, "off, as it is at first")
            self.assertEqual(self.out("kim", "POST", "/api/settings/small_stream", {"on": True})[0], 403, "turned on at home only")
            self.assertNotIn("compressed", self.sync("kim", C1)[1])
            renderers.save_settings(small_stream=True)
            self.assertTrue(self.sync("kim", C1)[1]["compressed"], "the page is told")
            here = {"client": C1, "tab": "h", "name": "Phone", "report": {}}
            self.assertNotIn("compressed", self.at_home("/api/browser/sync", here, C1)[1], "not at home")
            kim, sam = listen("kim"), listen("sam")
            self.assertEqual(made, [True], "one copy, in the place for outside")
            signin.remove_person(SAM)
            began = time.monotonic()
            with self.assertRaises((http.client.IncompleteRead, ConnectionError)):
                sam.read()
            self.assertLess(time.monotonic() - began, 4, "while they wait, not when the next byte comes")
            go.set()
            self.assertEqual(len(kim.read()) + 1000, int(kim.headers["Content-Length"]))
            self.settles(lambda: dict(streamed._jobs), {}, "made")
            self.settles(lambda: dict(door._files._now), {}, "all given back")

    def test_smaller_copies_for_each(self):
        for n in range(smaller.MOST_EACH):
            smaller._away[f"copy-{n}"] = KIM
        self.addCleanup(smaller._away.clear)
        with self.assertRaises(TimeoutError):
            smaller.get(config.MUSIC_DIR / "A/01.flac", "v", None, True, KIM)
        with mock.patch.object(smaller, "_work", lambda job, *a: job.set_result(None)):
            self.assertIsNone(smaller.get(config.MUSIC_DIR / "A/01.flac", "v", None, True, SAM))

    def test_strangers_do_not_stay_and_do_not_fill_it(self):
        with mock.patch.object(door, "COMING", 0.6), mock.patch.object(door, "MOST_COMING", 3), mock.patch.object(door, "room", lambda: 8):
            where = self.serve(door.DoorHandler, door.DoorServer)
            slow = [socket.create_connection(where, timeout=10) for _ in range(3)]
            for s in slow:
                self.addCleanup(s.close)
                s.sendall(b"GET /api/hello HTTP/1.1\r\nX: ")
            time.sleep(0.1)
            began = time.monotonic()
            one_more = socket.create_connection(where, timeout=10)
            self.addCleanup(one_more.close)
            self.assertEqual(self._end(one_more), b"", "no room for more of them")
            self.assertLess(time.monotonic() - began, 0.4, "at once")
            drip = threading.Thread(target=self._drip, args=(slow[0],), daemon=True)
            drip.start()
            for s in slow:
                self._end(s)
            self.assertLess(time.monotonic() - began, 5, "also the one that sends a letter now and then")
            self.settles(lambda: self._status(where), 200, "room again, a moment after they were cut")

    def _status(self, where):
        try:
            return self.ask(where, "GET", "/auth/")[0]
        except OSError:
            return 0

    @staticmethod
    def _end(s):
        try:
            return s.recv(100)
        except OSError:
            return b""

    @staticmethod
    def _drip(s):
        try:
            for _ in range(100):
                s.sendall(b"a")
                time.sleep(0.05)
        except OSError:
            pass

    def test_the_port_has_an_end_of_its_own(self):
        with mock.patch.object(door, "MOST_COMING", 100), mock.patch.object(door, "room", lambda: 4):
            where = self.serve(door.DoorHandler, door.DoorServer)
            began = threading.Semaphore(0)
            go = threading.Event()
            self.addCleanup(go.set)
            with mock.patch.object(Handler, "_get", lambda h: (began.release(), go.wait(5), h.send_json({}))):
                for who in ("kim", "kim", "sam", "sam"):
                    threading.Thread(target=self.ask, args=(where, "GET", "/api/hello"), kwargs={"Cookie": f"{door.SESSION}={who}"}, daemon=True).start()
                    self.assertTrue(began.acquire(timeout=5))
                since = time.monotonic()
                with socket.create_connection(where, timeout=4) as s:
                    self.assertEqual(self._end(s), b"", "all taken")
                self.assertLess(time.monotonic() - since, 2, "at once")
                go.set()

    def test_one_person_never_fills_it(self):
        with mock.patch.object(door, "room", lambda: 8):
            where = self.serve(door.DoorHandler, door.DoorServer)
        for _ in range(4):
            door._answers.enter(KIM)
        try:
            self.assertEqual(self.ask(where, "GET", "/api/hello", Cookie=f"{door.SESSION}=kim")[0], 503)
            self.assertEqual(self.ask(where, "GET", "/api/hello", Cookie=f"{door.SESSION}=sam")[0], 200)
        finally:
            for _ in range(4):
                door._answers.leave(KIM)

    def test_what_they_send_has_its_time_too(self):
        with mock.patch.object(door, "COMING", 0.5):
            where = self.serve(door.DoorHandler, door.DoorServer)
            with socket.create_connection(where, timeout=10) as s:
                s.sendall(f"POST /api/like HTTP/1.1\r\nCookie: {door.SESSION}=kim\r\nContent-Type: application/json\r\nContent-Length: 5000\r\n\r\n{{".encode())
                threading.Thread(target=self._drip, args=(s,), daemon=True).start()
                began = time.monotonic()
                self._end(s)
                self.assertLess(time.monotonic() - began, 3)

    def test_somebody_who_is_in_stays(self):
        with mock.patch.object(door, "COMING", 0.3):
            where = self.serve(door.DoorHandler, door.DoorServer)
            with mock.patch.object(Handler, "_get", lambda h: (time.sleep(1.2), h.send_json({"ok": True}))):
                self.assertEqual(self.ask(where, "GET", "/api/hello", Cookie=f"{door.SESSION}=kim")[0], 200)

    def test_room_is_left_for_home(self):
        import resource

        for there, most in ((256, 64), (16, 8), (1_000_000, door.MOST_OPEN), (resource.RLIM_INFINITY, door.MOST_OPEN)):
            with mock.patch.object(resource, "getrlimit", lambda _, there=there: (there, there)):
                self.assertEqual(door.room(), most)

    # ── the page ──

    def test_incognito_is_a_setting_of_the_house(self):
        """It ends the profile's listen on every device: from outside it is not there."""
        self.assertEqual(self.out("kim", "POST", "/api/player/incognito", {"on": True}, client=C1)[0], 403)

    def test_no_page_goes_out_without_saying_what_may_run_in_it(self):
        cookie = f"{door.SESSION}=kim"
        for path in ("/static/index.html", "/static/sign-in.html", "/static/INDEX.HTML", "/static/js/../index.html"):
            self.assertIn(self.ask(self.home, "GET", path)[0], (403, 404), path)
            self.assertIn(self.ask(self.door, "GET", path, Cookie=cookie)[0], (400, 403, 404), path)
        for path in ("/", "/index.html", "/nothing", "/static/nothing.html", "/static/lab/index.html"):
            for as_whom in ({"Cookie": cookie}, {}):
                _, headers, _ = self.ask(self.door, "GET", path, **as_whom)
                if "text/html" in (headers["Content-Type"] or ""):
                    self.assertIn("base-uri 'none'", headers["Content-Security-Policy"] or "", (path, as_whom))
        self.assertEqual(self.ask(self.home, "GET", "/static/lab/index.html")[0], 200, "the component lab, at home")

    def test_a_script_comes_from_the_page_s_folder_only(self):
        """'self' in the header holds as long as nothing else that is served here can pass for one."""
        for path in sorted((config.STATIC_DIR.parent / "server").glob("*.py")):
            says = [
                line
                for line in path.read_text(encoding="utf-8").splitlines()
                if re.search(r"(java|ecma)script", line, re.I) and not line.lstrip().startswith("#")
            ]
            of_guests = (  # the one script of a jam's guests, the same for all: the whole line
                'JAM_FILES = {"/jam": ("page.html", "text/html"), "/jam/page.js": ("page.js", "text/javascript"), "/jam/page.css": ("page.css", "text/css")}'
            )
            known = [line for line in says if line.startswith("_TEXT = ") or line == of_guests]  # the first: which files are packed
            self.assertEqual(says, known, f"{path.name}: nothing more")
        for path in ("/api/status", "/"):
            self.assertEqual(self.ask(self.home, "GET", path)[1]["X-Content-Type-Options"], "nosniff", path)

    def test_the_page_knows_that_it_is_outside(self):
        status, page = self.out("kim", "GET", "/")
        self.assertEqual(status, 200)
        self.assertIn(b'<html data-outside="', page)
        self.assertNotIn(b"kim", page)
        self.assertNotEqual(page, self.out("sam", "GET", "/")[1], "another person, another mark: another queue in this browser")
        self.assertNotIn(b"<html data-outside", self.ask(self.home, "GET", "/")[2])
        headers = self.ask(self.door, "GET", "/", Cookie=f"{door.SESSION}=kim")[1]
        self.assertEqual(headers["Cache-Control"], "no-store, no-transform")
        home = self.ask(self.home, "GET", "/")[1]
        again = self.ask(self.home, "GET", "/", If_None_Match=home["ETag"])
        self.assertEqual(again[0], 304)
        for sent, outside in (headers, True), (home, False), (again[1], False):
            self.assertEqual(sent["Content-Security-Policy"], pagefiles.may(outside)["Content-Security-Policy"], "only our own scripts run")
        self.assertNotIn("public", self.ask(self.door, "GET", "/static/vendor/tailwind-3.4.17.js", Cookie=f"{door.SESSION}=kim")[1]["Cache-Control"])
        script = re.search(rb'src="(/static/js/player\.js\?v=[0-9a-f]{12})"', page)[1].decode()
        kept = self.ask(self.door, "GET", script, Cookie=f"{door.SESSION}=kim")
        self.assertEqual((kept[0], kept[1]["Cache-Control"].split(",")[0]), (200, "private"), "kept by this browser only")
        self.assertIn("immutable", kept[1]["Cache-Control"])
        self.assertNotIn("Cache-Control: private, max-age=31536000", str(self.ask(self.door, "GET", script)[1]), "a stranger gets no file")


if __name__ == "__main__":
    unittest.main()
