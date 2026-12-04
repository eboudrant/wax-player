"""Player decisions against a scripted renderer (no network, no audio files): stop on the device, end of track,
duration reset, a renderer found again at a new address, a damaged queue file."""

import json
import tempfile
import time
import unittest
from pathlib import Path

from server import config, database, player, renderers
from server.upnp.device import AVT, RC, Device, Service


class ScriptedRenderer(Device):
    """Answers GetTransportInfo / GetPositionInfo from its fields and records every action."""

    def __init__(self, udn="uuid:scripted", host="10.0.0.20"):
        svc = {t: Service(t, f"http://{host}/ctl", f"http://{host}/evt") for t in (AVT, RC)}
        super().__init__(f"http://{host}:8050/desc.xml", udn, "Scripted", "Test", "Renderer", "", svc)
        self.transport, self.uri, self.rel, self.dur = "STOPPED", "", 0, 0
        self.calls: list[str] = []

    def call(self, service_type, action, **args):
        self.calls.append(action)
        if action == "SetAVTransportURI":
            self.uri, self.rel, self.dur = args["CurrentURI"], 0, 0  # a new track: its length is not known yet
        elif action == "Play":
            self.transport = "PLAYING"
        elif action == "Stop":
            self.transport = "STOPPED"
        if action == "GetTransportInfo":
            return {"CurrentTransportState": self.transport}
        if action == "GetPositionInfo":
            return {
                "TrackURI": self.uri,
                "RelTime": f"0:{self.rel // 60:02d}:{self.rel % 60:02d}",
                "TrackDuration": f"0:{self.dur // 60:02d}:{self.dur % 60:02d}",
            }
        if action == "GetVolume":
            return {"CurrentVolume": "30"}
        return {}


class PlayerLogicTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        root = Path(cls.tmp.name)
        cls.saved = (config.PUBLIC_HOST, renderers.SETTINGS_FILE, player.POLL_SECONDS)
        config.PUBLIC_HOST, renderers.SETTINGS_FILE = "127.0.0.1", root / "settings.json"
        player.POLL_SECONDS = 3600  # the tests drive the polls
        database.connect(root / "library.db", root / "user.db")
        c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (1, 'A\x1fa', 'Album', 'Artist', 'A')")
        for n in (1, 2, 3):
            c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)"
                      " VALUES (?, ?, 'A', 0, 0, ?, 'Artist', 'Album', ?, 200, 1)", (n, f"A/0{n}.flac", f"Song {n}", n))  # fmt: skip
        c.commit()

    @classmethod
    def tearDownClass(cls):
        config.PUBLIC_HOST, renderers.SETTINGS_FILE, player.POLL_SECONDS = cls.saved
        cls.tmp.cleanup()

    def setUp(self):
        self.dev = ScriptedRenderer()
        with renderers._lock:
            renderers._devices[self.dev.udn] = self.dev
        player._action_cache[self.dev.udn] = {"SetAVTransportURI", "Play"}  # no SetNext: the server advances
        self.pl = player.Player()
        self.pl.select(self.dev.udn)
        self.pl.play_tracks([1, 2, 3], 0)

    def tearDown(self):
        with renderers._lock:
            renderers._devices.pop(self.dev.udn, None)

    def poll(self, transport, rel, dur=200):
        self.dev.transport, self.dev.rel, self.dev.dur = transport, rel, dur
        self.pl._poll()
        return self.pl.state()

    def test_end_of_track_moves_on(self):
        self.poll("PLAYING", 197)
        s = self.poll("STOPPED", 0)
        self.assertEqual(s["index"], 1)  # the renderer finished Song 1: Song 2 started
        self.assertEqual(self.dev.transport, "PLAYING")

    def test_stop_on_the_device_stays_stopped(self):
        self.poll("PLAYING", 60)
        s = self.poll("STOPPED", 60)
        self.assertEqual(s["index"], 0)  # stopped from the remote mid-track: no next track
        self.assertEqual(self.dev.calls.count("SetAVTransportURI"), 1)
        s = self.poll("STOPPED", 0)
        self.assertEqual(s["index"], 0)  # and still nothing on the next polls

    def test_duration_resets_on_a_new_track(self):
        self.poll("PLAYING", 10, dur=321)
        self.assertEqual(self.pl.state()["track"]["duration"], 321)
        self.pl.next()
        self.assertEqual(self.pl.state()["track"]["duration"], 200)  # Song 2's own length until the renderer reports

    def test_follows_a_renderer_at_a_new_address(self):
        moved = ScriptedRenderer(host="10.0.0.99")
        with renderers._lock:
            renderers._devices[moved.udn] = moved
        self.pl._wake.set()
        end = time.time() + 5
        while self.pl.device is not moved and time.time() < end:
            self.pl._wake.set()
            time.sleep(0.05)
        self.assertIs(self.pl.device, moved)

    def test_damaged_queue_file(self):
        qfile = Path(self.tmp.name) / "queue.json"
        for content in ('{"index": "x", "paths": ["A/01.flac"]}', '{"index": null}', "not json"):
            qfile.write_text(content)
            pl = player.Player(queue_file=qfile)  # must not raise
            self.assertIn(pl.index, (-1, 0))
        qfile.write_text(json.dumps({"index": 1, "paths": ["A/01.flac", "gone.flac", "A/03.flac"]}))
        pl = player.Player(queue_file=qfile)
        self.assertEqual([e.track for e in pl.queue], [1, 3])
        self.assertEqual(pl.index, 1)  # the missing current track: the next one that is still there


if __name__ == "__main__":
    unittest.main()
