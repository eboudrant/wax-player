"""The music of another wax-player on the same device (server/otherserver.py): shown in full, led by its owner."""

import http.server
import json
import tempfile
import threading
import unittest
from pathlib import Path
from unittest import mock

from test_player_logic import ScriptedRenderer

from server import config, database, otherserver, player, renderers, streammagic, userdata
from server.upnp.device import UpnpError

JPEG = b"\xff\xd8\xff\xe0" + b"\0" * 40
HASH = "0123456789abcdef"


class Theirs(http.server.BaseHTTPRequestHandler):
    """The other server."""

    def log_message(self, *args):
        pass

    def answer(self, data, status=200):
        body = data if isinstance(data, bytes) else json.dumps(data).encode()
        self.send_response(status)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.path == "/api/player" and self.server.raw:
            self.wfile.write(self.server.raw)
            return
        self.server.asked.append((self.path, self.headers.get("X-Wax-Zone"), self.headers.get("X-Wax-Relay")))
        found = self.server.answers.get(self.path)
        self.answer(found if found is not None else {"error": "not found"}, 200 if found is not None else 404)

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        self.server.told.append((self.path, self.headers["X-Wax-Zone"], body))
        self.answer({"error": self.server.refuses} if self.server.refuses else {}, 409 if self.server.refuses else 200)


def track(number, title, **more):
    return {"id": number, "title": title, "artist": "Artist", "album": "Album", "album_id": 7, "art_hash": HASH, "duration": 200, **more}


class OtherServerTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        root = Path(self.tmp.name)
        self.saved = (config.PUBLIC_HOST, renderers.SETTINGS_FILE, config.DATA_DIR)
        config.PUBLIC_HOST, renderers.SETTINGS_FILE, config.DATA_DIR = "10.0.0.1", root / "settings.json", root
        database.connect(root / "library.db", root / "user.db")
        c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder, art_hash) VALUES (1, 'A\x1fa', 'Album', 'Artist', 'A', 'aaaaaaaaaaaaaaaa')")
        for n in (1, 2):
            c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)"
                      " VALUES (?, ?, 'A', 0, 0, ?, 'Artist', 'Album', ?, 200, 1)", (n, f"A/0{n}.flac", f"Song {n}", n))  # fmt: skip
        c.commit()
        self.dev = ScriptedRenderer(udn="uuid:shared")
        streammagic._known[self.dev.udn] = False
        with renderers._lock:
            renderers._devices[self.dev.udn] = self.dev
        player._action_cache[self.dev.udn] = {"SetAVTransportURI", "Play"}
        self.pl = player.Player(poll=False)
        self.pl.select(self.dev.udn)

        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Theirs)
        self.server.asked, self.server.told, self.server.refuses, self.server.raw = [], [], "", b""
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.base = f"http://127.0.0.1:{self.server.server_port}"
        self.server.answers = {"/api/hello": {"app": "wax-player", "api": 1}}
        for known in (otherserver._servers, otherserver._seen, otherserver._covers):
            known.clear()
        home = mock.patch.object(otherserver, "_home", lambda host: host)
        home.start()
        self.addCleanup(home.stop)

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        with renderers._lock:
            renderers._devices.pop(self.dev.udn, None)
        config.PUBLIC_HOST, renderers.SETTINGS_FILE, config.DATA_DIR = self.saved
        self.tmp.cleanup()

    def plays(self, t, **state):
        """The other server plays this on the device."""
        self.dev.uri, self.dev.transport, self.dev.rel = f"{self.base}/media/{t['id']}.flac?e=5", "PLAYING", 60
        self.server.answers["/api/player"] = {
            "zone": self.dev.udn, "external": False, "playing": True, "track": t, "index": 3, "queue_length": 9, "queue_version": 4,
            "has_next": True, "has_previous": True, "repeat": "all", "shuffle": False, "sleep": None, **state,
        }  # fmt: skip
        self.pl._poll()
        return self.pl.state()

    def test_an_answer_that_cannot_be_read_is_none(self):
        """The device is followed all the same."""
        for raw in (
            b"what?\r\n\r\n",
            b"HTTP/1.0 200 OK\r\nContent-Length: 900\r\n\r\n{",
            b"HTTP/1.0 200 OK\r\n\r\n" + b"[" * 100_000,
            b"HTTP/1.0 500 No\r\n\r\n",
        ):
            with self.subTest(raw=raw[:40]):
                self.server.raw = b""
                self.assertEqual(self.plays(track(12, "Elsewhere"))["track"]["title"], "Elsewhere")
                self.server.raw = raw
                self.dev.rel = 75
                self.pl._poll()
                self.assertEqual(self.pl.position, 75)
                with self.assertRaises(otherserver.Away):
                    otherserver._ask(self.base, "/api/player")
                otherserver._seen.clear()

    def test_brackets_without_end(self):
        """How many it takes depends on the Python."""
        with mock.patch.object(otherserver.json, "loads", side_effect=RecursionError), self.assertRaises(otherserver.Away):
            otherserver._ask(self.base, "/api/hello")

    def test_a_track_we_have_is_shown_as_ours(self):
        userdata.set_like("track", 2, True)
        s = self.plays(track(894, "Song 2"))
        self.assertEqual((s["track"]["id"], s["track"]["album_id"], s["track"]["art_hash"], s["track"]["liked"]), (2, 1, "aaaaaaaaaaaaaaaa", True))
        self.assertEqual((s["external"], s["playing"], s["now"], s["position"]), (False, True, None, 60))
        self.assertEqual((s["index"], s["queue_length"], s["repeat"], s["has_next"]), (3, 9, "all", True), "the queue is theirs")
        self.assertIsNotNone(s["clock"], "the needles know where the music is")
        self.assertIn(("/api/player", self.dev.udn, "1"), self.server.asked)

    def test_one_we_do_not_have_brings_its_waveform_its_levels_and_its_cover(self):
        s = self.plays(track(12, "Elsewhere"))
        number = s["track"]["id"]
        self.assertGreaterEqual(number, otherserver.FOREIGN)
        self.assertEqual((s["track"]["title"], s["track"]["art_hash"], s["external"]), ("Elsewhere", HASH, False))
        self.server.answers |= {
            "/api/tracks/12/waveform": {"duration": 200, "points": [1, 2, 3], "more": "x"},
            "/api/tracks/12/meters": {"rate": 20, "duration": 200, "frames": 1, "levels": "AAAA"},
            f"/art/{HASH}-300.jpg": JPEG,
            f"/art/{HASH}-800.jpg": b"<svg onload=alert(1)>",
        }
        self.assertEqual(otherserver.waveform(number), {"duration": 200.0, "points": [1, 2, 3]})
        self.assertEqual(otherserver.levels(number)["levels"], "AAAA")
        self.assertEqual(otherserver.cover(f"{HASH}-300.jpg"), JPEG)
        self.assertIsNone(otherserver.cover(f"{HASH}-800.jpg"), "not a picture")
        self.assertIsNone(otherserver.cover("aaaaaaaaaaaaaaaa-300.jpg"), "nobody has it")
        self.assertIsNone(otherserver.waveform(otherserver.FOREIGN * 9 + 1), "no such server")

    def test_the_buttons_go_to_its_owner(self):
        self.plays(track(894, "Song 2"))
        self.dev.calls.clear()
        line = otherserver.FOREIGN + 7  # as we show it
        for command, body in (("next", {}), ("pause", {"x": 1}), ("queue/jump", {"pos": 2, "entry": line}), ("queue/jump", {"pos": 2})):
            self.pl.tell_other(command, body)
        s = self.pl.tell_other("seek", {"position": 90})
        self.assertEqual(
            self.server.told,
            [
                (f"/api/player/{c}", self.dev.udn, b)
                for c, b in (("next", {}), ("pause", {}), ("queue/jump", {"pos": 2, "entry": 7}), ("queue/jump", {"pos": 2}), ("seek", {"position": 90}))
            ],
        )
        self.assertFalse({"Next", "Pause", "Seek", "Play", "Stop"} & set(self.dev.calls), "the device hears it from its owner only")
        self.assertEqual(round(s["position"]), 90, "where it goes, not where the device still is")
        self.assertIsNone(self.pl.tell_other("volume", {"volume": 3}), "the volume is the device's")
        with self.assertRaisesRegex(UpnpError, "a queue of its own"):
            self.pl.tell_other("queue/add", {"track_ids": [1]})
        self.server.refuses = "end of the queue"
        with self.assertRaisesRegex(UpnpError, "end of the queue"):
            self.pl.tell_other("next", {})

    def test_a_jump_is_a_seek_there(self):
        self.plays(track(894, "Song 2"))
        self.server.told.clear()
        at = self.pl.position
        for by in (30, 30, -10):
            self.pl.tell_other("jump", {"seconds": by})
        self.assertEqual([p for p, _, _ in self.server.told], ["/api/player/seek"] * 3, "a server from before has no jump")
        for (_, _, body), there in zip(self.server.told, (30, 60, 50), strict=True):
            self.assertAlmostEqual(body["position"], at + there, delta=1.5)

    def test_a_jump_in_their_next_track(self):
        self.plays(track(894, "Song 2"))
        self.pl.tell_other("seek", {"position": 190})
        self.plays(track(895, "Song 3"))
        self.server.told.clear()
        self.pl.tell_other("jump", {"seconds": 30})
        self.assertLess(self.server.told[0][2]["position"], 60 + self.dev.rel, "not from the place in the one before")

    def test_its_listens_are_not_counted_here(self):
        self.plays(track(894, "Song 2"))
        self.pl._last_poll -= 3
        self.pl._poll()
        self.assertEqual(database.query("SELECT * FROM u.listens /* every profile */"), [])

    def test_the_queue_is_theirs(self):
        self.plays(track(894, "Song 2"))
        self.server.answers["/api/player/queue"] = {
            "index": 1, "version": 4,
            "items": [{"pos": 0, "entry": 5, "current": False, **track(12, "Elsewhere")}, {"pos": 1, "entry": 6, "current": True, **track(894, "Song 2")}],
        }  # fmt: skip
        q = self.pl.queue_view()
        self.assertEqual(
            [(i["entry"], i["title"], i["current"]) for i in q["items"]],
            [(otherserver.FOREIGN + 5, "Elsewhere", False), (otherserver.FOREIGN + 6, "Song 2", True)],
        )
        self.assertEqual((q["items"][1]["id"], q["version"]), (2, self.pl.state()["queue_version"]))
        self.assertGreaterEqual(q["items"][0]["id"], otherserver.FOREIGN)
        self.assertEqual(self.pl.queue_view(own=True)["items"], [], "another server asks for ours")

    def test_a_line_of_one_queue_is_never_taken_for_one_of_the_other(self):
        """Both servers count their lines from 1. The music changed hands between the look and the tap."""
        self.plays(track(894, "Song 2"))
        self.server.answers["/api/player/queue"] = {"index": 0, "version": 4, "items": [{"pos": 1, "entry": 0, "current": False, **track(12, "Elsewhere")}]}
        self.assertEqual(self.pl.queue_view()["items"][0]["entry"], 0, "an older one that gives no number")
        with mock.patch.object(self.pl, "_base_url", lambda: "http://10.0.0.1:8780"):
            self.pl.play_tracks([1, 2], 0)
        ours = self.pl.queue[1].entry
        with self.assertRaisesRegex(UpnpError, "no longer in the queue"):
            self.pl.remove(1, otherserver.FOREIGN + ours)
        self.assertEqual(len(self.pl.queue), 2, "theirs was tapped, our music plays")
        self.plays(track(894, "Song 2"))
        self.server.told.clear()
        for line in (ours, otherserver.FOREIGN * 2 + ours):
            with self.assertRaisesRegex(UpnpError, "no longer in the queue"):
                self.pl.tell_other("queue/remove", {"pos": 1, "entry": line})
        self.assertEqual(self.server.told, [], "ours was tapped, or a third one's: theirs plays")

    def test_our_own_music_takes_the_device(self):
        self.plays(track(894, "Song 2"))
        self.assertIsNone(self.pl.tell_other("play", {"track_ids": [1]}))
        with mock.patch.object(self.pl, "_base_url", lambda: "http://10.0.0.1:8780"):
            s = self.pl.play_tracks([1], 0)
        self.assertEqual((s["track"]["id"], s["queue_length"], s["external"]), (1, 1, False))
        self.assertIsNone(self.pl.tell_other("next", {}))

    def test_between_two_tracks_and_when_it_is_gone(self):
        self.plays(track(894, "Song 2"))
        self.dev.uri = f"{self.base}/media/895.flac"
        self.pl._poll()
        self.assertEqual(self.pl.state()["track"]["id"], 2, "the other server is not at the next track yet")
        self.pl.other.at -= otherserver.KEEP + 1
        self.pl._poll()
        s = self.pl.state()
        self.assertEqual((s["external"], s["track"]), (True, None), "another source, as before")
        self.plays(track(894, "Song 2"))
        self.dev.transport = "STOPPED"
        self.pl._poll()
        self.assertEqual((self.pl.state()["external"], self.pl.state()["track"]), (False, None))

    def test_only_a_wax_player_that_says_it_plays_this_here(self):
        for wrong in ({"zone": "uuid:another"}, {"external": True}, {"track": None}):
            self.pl.other = None
            self.assertIsNone(self.plays(track(894, "Song 2"), **wrong)["track"], wrong)
        otherserver._seen.clear()
        self.server.answers["/api/hello"] = {"app": "something else", "api": 1}
        self.server.asked.clear()
        self.assertIsNone(self.plays(track(894, "Song 2"))["track"])
        self.assertEqual([a[0] for a in self.server.asked], ["/api/hello"], "nothing more is asked of it")

    def test_words_of_another_kind_do_no_harm(self):
        s = self.plays(track(12, ["x"], artist=None, art_hash="../../etc", duration="long"), repeat=5, sleep="x", index="a")
        self.assertEqual((s["track"]["title"], s["track"]["art_hash"], s["track"]["duration"]), ("", "", 0))
        self.assertEqual((s["repeat"], s["sleep"], s["index"]), ("off", None, 0))


class AddressTest(unittest.TestCase):
    def test_only_computers_of_the_home_network(self):
        for host in ("127.0.0.1", "8.8.8.8", "169.254.169.254", "0.0.0.0", "::1"):
            self.assertIsNone(otherserver._home(host), host)
        self.assertEqual(otherserver._home("192.168.1.20"), "192.168.1.20")

    def test_only_a_file_of_a_wax_player(self):
        self.assertEqual(otherserver._read("http://192.168.1.20:8780/media/894.flac?e=15"), ("192.168.1.20", 8780, 894))
        for uri in ("", "https://a/media/1.flac", "http://a:x/media/1.flac", "http://a/media/x.flac", "http://u@a/media/1.flac", "http://a/other/1.flac"):
            self.assertIsNone(otherserver._read(uri), uri)
