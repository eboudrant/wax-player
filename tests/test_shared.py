"""What clients count on (shared/api.json), asked of the real server: tests/shared.test.js asks the same of the demo's fake API."""

import http.client
import http.server
import json
import tempfile
import threading
import time
import unittest
from pathlib import Path
from unittest import mock

from server import calibrate, config, database, devicetest, hello, history, labels, libraries, metadata, meters, podcasts, renderers, versions, waveform
from server.handler import Handler

SHARED = Path(__file__).parent.parent / "shared"
API = json.loads((SHARED / "api.json").read_text(encoding="utf-8"))
KINDS = {"string": str, "number": (int, float), "boolean": bool}


def wrong(value, shape, at: str) -> list[str]:
    """What is wrong with a value, against a shape of api.json: [] when nothing is."""
    if isinstance(shape, list):
        return [w for i, v in enumerate(value) for w in wrong(v, shape[0], f"{at}[{i}]")] if isinstance(value, list) else [f"{at} is not a list"]
    if shape.endswith("?"):
        return [] if value is None else wrong(value, shape[:-1], at)
    if shape == "any":
        return []
    if shape in KINDS:
        good = isinstance(value, KINDS[shape]) and (shape == "boolean" or not isinstance(value, bool))
        return [] if good else [f"{at} is {value!r}, not a {shape}"]
    if not isinstance(value, dict):
        return [f"{at} is not a {shape}"]
    fields = [*API["types"][shape].items(), *((k, s) for k, s in API["sometimes"].get(shape, {}).items() if k in value)]
    return [w for k, s in fields for w in (wrong(value[k], s, f"{at}.{k}") if k in value else [f"{at}.{k} is missing"])]


class VersionsTest(unittest.TestCase):
    def test_versions_are_said_as_the_apps_say_them(self):
        for number, said in json.loads((SHARED / "cases/versions.json").read_text(encoding="utf-8"))["names"].items():
            self.assertEqual(versions.name(number), said)


class SharedTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        root = Path(cls.tmp.name)
        (root / "music").mkdir()
        cls.saved = (config.DATA_DIR, config.MUSIC_DIR, config.METADATA_ONLINE, renderers.SETTINGS_FILE)
        config.DATA_DIR, config.MUSIC_DIR, config.METADATA_ONLINE, renderers.SETTINGS_FILE = root, root / "music", False, root / "settings.json"
        shows = mock.patch.object(podcasts, "ready", lambda: True)  # an experiment, off at first
        shows.start()
        cls.addClassCleanup(shows.stop)
        database.connect(root / "library.db", root / "user.db")
        c = database.conn()
        # an album with all its tags, and one with as few as the scanner leaves
        c.execute(
            "INSERT INTO albums (id, key, title, artist, year, genre, format, folder, track_count)"
            " VALUES (1, 'A\x1fa', 'Album', 'Artist', 1999, 'Jazz', 'FLAC', 'A', 1)"
        )
        c.execute("INSERT INTO albums (id, key, title, artist, folder, track_count) VALUES (10, 'B\x1fb', 'Bare', 'Artist', 'B', 1)")
        for n, folder in ((1, "A"), (10, "B"), (102, "A")):
            c.execute(
                "INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, album_id) VALUES (?, ?, ?, 0, 0, 'The Song', 'Artist', 'Album', ?)",
                (n, f"{folder}/{n}.flac", folder, 1 if folder == "A" else n),
            )
        c.execute(  # a second copy of the first
            "INSERT INTO albums (id, key, title, artist, year, genre, format, folder, track_count)"
            " VALUES (11, 'C\x1fa', 'Album', 'Artist', 1999, 'Jazz', 'FLAC', 'C', 1)"
        )
        c.execute(
            "INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, album_id)"
            " VALUES (11, 'C/1.flac', 'C', 0, 0, 'The Song', 'Artist', 'Album', 11)"
        )
        c.execute("UPDATE tracks SET home_key = (SELECT key FROM albums a WHERE a.id = album_id)")
        c.execute("INSERT INTO tracks_fts(tracks_fts) VALUES ('rebuild')")
        c.commit()
        cls.httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=cls.httpd.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.httpd.shutdown()
        cls.httpd.server_close()
        config.DATA_DIR, config.MUSIC_DIR, config.METADATA_ONLINE, renderers.SETTINGS_FILE = cls.saved
        cls.tmp.cleanup()

    def ask(self, method, path, body=None):
        c = http.client.HTTPConnection(*self.httpd.server_address, timeout=10)
        c.request(method, path, json.dumps(body) if body else None, {"Content-Type": "application/json"} if body else {})
        r = c.getresponse()
        self.assertEqual(r.status, 200, path)
        out = json.loads(r.read())
        c.close()
        return out

    def test_the_server_answers_in_the_shapes_of_api_json(self):
        self.ask("POST", "/api/albums/1/tags", {"tags": ["car"]})
        self.ask("POST", "/api/like", {"kind": "track", "id": 1, "liked": True})
        metadata.store("C\x1fa", {"status": "found", "mbid": "00000001-0000-4000-8000-000000000000"})
        labels._store("C\x1fa", "00000001-0000-4000-8000-000000000000", [{"id": "", "name": "Lopsided Lantern"}], "1999")
        history.open_listen(1, 0, "Living Room")
        ours = {"name": "Sunday", "track_ids": [1, 1, 10], "id": "fake-playlist-0001"}
        self.assertEqual(wrong(self.ask("POST", "/api/playlists", ours), "PlaylistAdded", "a new playlist"), [])
        self.ask("POST", "/api/playlists", {**ours, "id": "fake-playlist-0002"})
        self.ask("POST", "/api/playlists/fake-playlist-0002/delete", {"sure": True})
        c = database.conn()
        c.execute("UPDATE u.playlist_tracks SET track_path = 'gone.flac' WHERE item = 2")
        c.execute("INSERT INTO u.podcasts (id, feed, title) VALUES (1, 'https://radio.example/feed', 'Night Drive')")
        c.execute("INSERT INTO u.podcast_follows (profile, podcast, since) VALUES ('main', 1, 0)")
        c.execute(
            "INSERT INTO u.podcast_episodes (id, podcast, key, url, title, notes, links, published, duration, seen, place)"
            " VALUES (1065, 1, 'a', 'https://radio.example/a.mp3', 'Rain', '', 'https://radio.example/', 1, 1800, 1, 0)"
        )
        c.execute("INSERT INTO u.podcast_places (profile, episode, position, played, changed) VALUES ('main', 1065, 60, 0, 1)")
        c.execute("INSERT INTO u.podcast_likes (profile, episode, liked, since, changed) VALUES ('main', 1065, 1, 1, 1)")
        c.execute("INSERT INTO u.podcast_marks (profile, id, episode, position, color, changed) VALUES ('main', ?, 1065, 60, 'blue', 1)", ("a" * 32,))
        c.commit()
        outline = {"duration": 3.0, "points": [0, 180, 255]}
        levels = {"rate": 20, "duration": 3.0, "frames": 1, "levels": "yMjc3A=="}
        with (  # no music here
            mock.patch.object(libraries, "resolve", return_value=Path("song.flac")),
            mock.patch.object(waveform, "get", return_value=outline),
            mock.patch.object(meters, "get", return_value=levels),
        ):
            for route, about in API["routes"].items():
                answer = self.ask("GET", route)
                self.assertTrue(answer or route == "/api/sets/suggestions", route)  # nothing to group here
                for key in ("tracks", "items"):
                    if isinstance(answer, dict) and key in answer and "queue" not in route:
                        self.assertTrue(answer[key], route)  # an empty list has every shape
                self.assertEqual(wrong(answer, about["answer"], route), [])

    def test_what_a_client_tells_later_is_answered_in_its_shape(self):
        line = {"id": "a-line-of-a-client-1", "what": "like", "at": time.time(), "profile": "main", "kind": "album", "key": "A\x1fa", "on": True}
        answer = self.ask("POST", "/api/outbox", {"server": database.server_id(), "now": time.time(), "before": None, "lines": [line, {**line, "id": "?"}]})
        self.assertEqual(wrong(answer, "OutboxAnswer", "outbox"), [])
        self.assertEqual([a["is"] for a in answer["lines"]], ["taken", "refused"])

    def test_a_device_test_and_a_calibration_answer_in_their_shapes(self):
        run = devicetest.Run(None, None, {})
        self.assertEqual(wrong(run.json(), "TestRun", "test"), [])
        run.ask = {"id": "q", "kind": "beeps"}
        run.tone = {"kind": "beeps", "uri": "", "length": 1.0, "cut": None}
        run.held = 0.5
        self.assertEqual(wrong(run.json(), "TestRun", "test"), [])
        self.assertEqual(wrong(calibrate.Run(None, {}).result(), "ClickRun", "clicks"), [])

    def test_hello_says_who_answers(self):
        self.assertEqual(
            self.ask("GET", "/api/hello"),
            {
                "app": "wax-player",
                "api": hello.API,
                "version": config.VERSION,
                "can": [*hello.CAN, "podcasts", "episode_lines", "episode_likes", "bookmarks", "episodes_in_lists"],
                "library": database.library_id(),
                "server": database.server_id(),
            },
        )


if __name__ == "__main__":
    unittest.main()
