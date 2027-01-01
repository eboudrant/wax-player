"""The server inside another Python program (server/start.py): without ssl, without OpenSSL's sums, without a port, and where no program can be started."""

import json
import os
import re
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from server import start

ROOT = Path(__file__).parent.parent

# what such a Python lacks, and what it must not do; it runs in a process of its own, as the server is read anew there
PROGRAM = r"""
import json, os, socket, sys, threading

class Without:
    def find_spec(self, name, path=None, target=None):
        if name in ("ssl", "_ssl", "_hashlib", "resource", "fcntl"):
            raise ImportError(name)

sys.meta_path.insert(0, Without())
os.environ.update(DATA_DIR=sys.argv[1], MUSIC_DIR="", METADATA_ONLINE="0", BONJOUR="0", FFMPEG="/nowhere/ffmpeg", FFPROBE="/nowhere/ffprobe")
did = []

def told(event, args):
    if event in ("subprocess.Popen", "os.exec", "os.posix_spawn", "os.fork", "socket.bind", "socket.connect", "signal.signal"):
        did.append(event)

sys.addaudithook(told)
import http.client, pkgutil, server
for m in pkgutil.walk_packages(server.__path__, "server."):
    __import__(m.name)
from server import admins, backup, config, outsidecheck, outward, signin, start

start.data(own=False)
start.begin(["podcasts"])
lines = []

def ask(method, path, body=None):
    mine, theirs = socket.socketpair()
    lines.append(threading.Thread(target=start.answer, args=(theirs,)))
    lines[-1].start()
    c = http.client.HTTPConnection("wax")
    c.sock = mine
    c.request(method, path, body and json.dumps(body), {"Content-Type": "application/json"} if body else {})
    r = c.getresponse()
    got = r.status, json.loads(r.read())
    c.close()
    return got

said = {"hello": ask("GET", "/api/hello"), "status": ask("GET", "/api/status")[0], "pin": ask("POST", "/api/admin/pin", {"pin": "2846"})}
outward._look_up = lambda host: ["93.184.216.34"]
try:
    outward.fetch("https://pod.example/", outward.FEED)
except outward.Refused as e:
    said["feed"] = e.why
try:
    outsidecheck.look("wax.example")
except outsidecheck.Busy as e:
    said["check"] = str(e)
(config.DATA_DIR / "admin.json").write_text(json.dumps({"salt": "00", "pin": "00", "devices": {admins._token_hash("t"): 1}}))
said["kept"] = [ask("POST", "/api/admin/unlock", {"pin": "2846"})[0], ask("POST", "/api/renderers/settings", {"x": 1})[0]]
said["kept"] += [admins.may({"Cookie": admins.cookie("t")}), admins.locked()]
said["prove"] = ask("POST", "/api/outside/prove", {"device": "d", "random": "A" * 43, "at": "192.168.1.5:8780"})[0]
said["waveform"] = config.WAVEFORM
try:
    backup.restore(config.DATA_DIR / "wax.zip")
except backup.BackupError as e:
    said["restore"] = e.status
said["outside"] = [config.OUTSIDE_NEVER, signin.is_on({"on": True, "by": signin.BY[True]})]
for line in lines:
    line.join(5)
said |= {"over": not any(line.is_alive() for line in lines), "did": did, "may_restart": backup.may_restart, "ssl": "ssl" in sys.modules}
start.end()
print("SAID" + json.dumps(said))
"""


class Inside(unittest.TestCase):
    def test_in_a_program_that_has_little(self):
        with tempfile.TemporaryDirectory() as data:
            ran = subprocess.run([sys.executable, "-c", PROGRAM, data], cwd=ROOT, capture_output=True, text=True, timeout=60)
            self.assertIn("SAID", ran.stdout, ran.stderr)
            said = json.loads(ran.stdout.split("SAID")[1])
            self.assertTrue(Path(data, "user.db").exists())
        self.assertEqual((said["hello"][0], said["hello"][1]["app"], said["status"]), (200, "wax-player", 200))
        self.assertEqual(said["pin"][0], 409, said["pin"])  # said, and no error of ours
        self.assertIn("OpenSSL", said["pin"][1]["error"])
        self.assertEqual(said["kept"], [409, 403, False, True])  # a PIN that came with the data: what is an admin's stays shut
        self.assertEqual(said["outside"], [True, False])
        self.assertLess(said["prove"], 500)  # a socket pair has no address
        self.assertEqual((said["waveform"], said["restore"]), (False, 409))
        self.assertEqual(said["feed"], "nothing")
        self.assertIn("no https", said["check"])
        self.assertEqual((said["did"], said["ssl"], said["may_restart"], said["over"]), ([], False, False, True))


MUSIC = r"""
import json, os, socket, sys, threading, wave
data, music = sys.argv[1:]
os.environ.update(DATA_DIR=data, MUSIC_DIR=music, FFMPEG="/nowhere/ffmpeg", FFPROBE="/nowhere/ffprobe")
with wave.open(os.path.join(music, "Mara - Two rooms", "01 - One.wav"), "wb") as w:
    w.setnchannels(2); w.setsampwidth(2); w.setframerate(8000); w.writeframes(bytes(8000 * 4 * 3))
import http.client
from server import config, database, episodewave, media, scanner, start

class Own:
    kinds = frozenset({"aac", "alac"})
    def sound(self, path, seconds, parts):
        return media.Sound([-20.0] * parts, [(-20.0,) * 4] * int(seconds * 20), -18.0)

media.by(Own())
start.data(own=False)
scanner.scan()
def ask(path):
    mine, theirs = socket.socketpair()
    threading.Thread(target=start.answer, args=(theirs,)).start()
    c = http.client.HTTPConnection("wax")
    c.sock = mine
    c.request("GET", path)
    return json.loads(c.getresponse().read())
album = ask("/api/albums")[0]
track = ask(f"/api/albums/{album['id']}")["tracks"][0]
said = {"album": album["title"], "track": track["title"], "duration": track["duration"], "m4a": ".m4a" in config.AUDIO_EXTENSIONS}
one = f"/api/tracks/{track['id']}"
said |= {"points": len(ask(f"{one}/waveform")["points"]), "frames": ask(f"{one}/meters")["frames"], "episodes": episodewave.can}
print("SAID" + json.dumps(said))
"""


class WithMusic(unittest.TestCase):
    def test_a_folder_is_read_and_measured_without_ffmpeg(self):
        with tempfile.TemporaryDirectory() as data, tempfile.TemporaryDirectory() as music:
            Path(music, "Mara - Two rooms").mkdir()
            ran = subprocess.run([sys.executable, "-c", MUSIC, data, music], cwd=ROOT, capture_output=True, text=True, timeout=60)
            self.assertIn("SAID", ran.stdout, ran.stderr)
            said = json.loads(ran.stdout.split("SAID")[1])
        self.assertEqual(said, {"album": "Two rooms", "track": "One", "duration": 3.0, "m4a": True, "points": 1000, "frames": 60, "episodes": False})


class Parts(unittest.TestCase):
    def test_all_of_them_in_their_order_or_the_named_ones(self):
        ran = []
        with mock.patch.dict(start.PARTS, {name: (lambda name=name: ran.append(name)) for name in start.PARTS}):
            start.begin()
            self.assertEqual(ran, list(start.PARTS))
            order = "debug backup copies page smaller metadata labels discogs loudness scanner updates autoupdate podcasts devices player episodeahead"
            self.assertEqual(ran, order.split())
            ran.clear()
            start.begin(["player", "backup"])
            self.assertEqual(ran, ["backup", "player"])
            ran.clear()
            with self.assertRaises(ValueError):
                start.begin(["player", "plaier"])
            self.assertEqual(ran, [])

    def test_only_a_server_of_its_own_starts_again(self):
        with mock.patch.multiple(start.backup, apply_pending=lambda: True, _env_file=lambda: os.urandom(4), _restart=mock.DEFAULT) as put:
            with mock.patch.object(start.backup, "may_restart", False):
                start.backup.at_start()
            put["_restart"].assert_not_called()
            start.backup.at_start()
            put["_restart"].assert_called_once()

    def test_at_the_end_places_are_kept(self):
        did = mock.Mock()
        with (
            mock.patch.object(start, "last_answers", did.answers),
            mock.patch.object(start.player, "keep_places", did.places),
            mock.patch.object(start.episodeahead, "stop", did.ahead),
        ):
            start.end()
        self.assertEqual([c[0] for c in did.mock_calls], ["answers", "places", "ahead"])

    def test_whatever_begins_by_itself_is_a_part(self):
        text = (ROOT / "server" / "start.py").read_text()
        for f in (ROOT / "server").glob("*.py"):
            if re.search(r"^def start_background\(", f.read_text(), re.M):
                self.assertIn(f"{f.stem}.start_background", text, f.name)

    def test_the_program_of_its_own_starts_all(self):
        text = (ROOT / "server.py").read_text()
        self.assertLess(text.index("start.data()"), text.index("start.begin()"))
        self.assertLess(text.index("start.begin()"), text.index("Server(("))


class TheData(unittest.TestCase):
    """What start.data changes and opens, with all of it mocked."""

    def setUp(self):
        for name in ("backup", "appearance", "setup", "database", "datafolder"):
            self.patch(start, name)
        self.patch(start.episodewave, "can", True)
        self.config = {"WAVEFORM": True, "OUTSIDE_NEVER": False, "AUDIO_EXTENSIONS": frozenset({".m4a", ".flac"}), "OTHER_AUDIO": frozenset()}
        for name, value in self.config.items():
            self.patch(start.config, name, value)
        self.which = self.patch(start.shutil, "which", return_value="/bin/ffmpeg")
        self.given = self.patch(start.media, "given", return_value=False)
        self.kinds = self.patch(start.media, "kinds", return_value=frozenset({"aac"}))

    def patch(self, what, name, *args, **kw):
        p = mock.patch.object(what, name, *args, **kw)
        made = p.start()
        self.addCleanup(p.stop)
        return made

    def now(self):
        c = start.config
        return start.episodewave.can, c.WAVEFORM, c.OUTSIDE_NEVER, set(c.AUDIO_EXTENSIONS), set(c.OTHER_AUDIO)

    def test_a_server_of_its_own_keeps_all_it_can_do(self):
        start.data()
        self.assertEqual(self.now(), (True, True, False, {".m4a", ".flac"}, set()))
        self.assertTrue(start.backup.may_restart)

    def test_inside_another_program_without_ffmpeg(self):
        self.which.return_value = None
        for given, outline in ((False, False), (True, True)):
            self.given.return_value = given
            start.config.WAVEFORM = True
            start.data(own=False)
            self.assertEqual(self.now(), (False, outline, True, {".m4a", ".flac"}, set()), given)
        self.assertFalse(start.backup.may_restart)

    def test_inside_another_program_with_ffmpeg_the_outlines_stay(self):
        start.data(own=False)
        self.assertEqual(self.now()[:3], (True, True, True))

    def test_a_decoder_that_plays_neither_leaves_m4a_out(self):
        self.kinds.return_value = frozenset()
        start.data()
        self.assertEqual(self.now()[3:], ({".flac"}, {".m4a"}))

    def test_a_disk_too_full_to_open_is_waited_for(self):
        start.database.connect.side_effect = [sqlite3.OperationalError("disk full"), None]
        start.datafolder.refused.return_value = True
        start.data()
        start.datafolder.wait.assert_called_once_with(start.config.DATA_DIR, opened=False)
        self.assertEqual(start.database.connect.call_count, 2)
        start.setup.apply_saved.assert_called_once_with()

    def test_any_other_failure_to_open_is_not_waited_for(self):
        for own, refused in ((True, False), (False, True)):
            start.database.connect.side_effect = sqlite3.OperationalError("broken")
            start.datafolder.refused.return_value = refused
            with self.subTest(own=own, refused=refused), self.assertRaises(sqlite3.OperationalError):
                start.data(own=own)
            start.datafolder.wait.assert_not_called()

    def test_what_the_parts_of_podcasts_and_devices_begin(self):
        did = mock.Mock()
        with (
            mock.patch.object(start.episodewave, "clean", did.clean),
            mock.patch.object(start.podcasts, "start_background", did.podcasts),
            mock.patch.object(start.renderers, "keep_settings_copy", did.copy),
            mock.patch.object(start.renderers, "start", did.renderers),
        ):
            start.begin(["podcasts", "devices"])
        self.assertEqual([c[0] for c in did.mock_calls], ["clean", "podcasts", "copy", "renderers"])


if __name__ == "__main__":
    unittest.main()
