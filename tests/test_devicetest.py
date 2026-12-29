"""The device test (server/devicetest.py) on a simulated device that plays in (fast) time: a good one, ones that fail in one way
each, a wrong answer, a test stopped or left, and the music and the volume given back."""

import http.server
import json
import shutil
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.request
import wave
from pathlib import Path
from unittest import mock

from test_player_logic import ScriptedRenderer

from server import capabilities, config, database, devicetest, player, renderers, sonos, streammagic, testsounds
from server.handler import Handler
from server.upnp.device import UpnpError, hms, seconds

FAST = 20.0  # the simulated device's seconds go by this much faster


class FastRenderer(ScriptedRenderer):
    """Plays at FAST speed: its position runs, a track ends, the next one follows. `faults` changes one thing."""

    def __init__(self, udn, *faults):
        super().__init__(udn=udn)
        self.faults, self.level = faults, 40
        self.at, self.since, self.length, self.next_uri = 0.0, 0.0, 0.0, ""
        self.levels = []
        self.guard = threading.RLock()

    def _length(self, uri):
        name = uri.rsplit("/", 1)[-1]
        if name.startswith("steady-1"):
            return testsounds.CUT
        if name.startswith("steady-2"):
            return testsounds.STEADY - testsounds.CUT
        if name.startswith("seek"):
            return testsounds.SEEK_LENGTH
        return 200.0 if "/media/" in uri else testsounds.beeps_length(int(name.split("-")[1]))

    def _run(self):
        """Where it is now."""
        if self.transport != "PLAYING":
            return
        pos = self.at + (time.time() - self.since) * FAST
        if pos >= self.length:
            if self.next_uri and "stops" not in self.faults:
                self.uri, self.next_uri = self.next_uri, ""
                self.at, self.since, self.length = 0.0, time.time(), self._length(self.uri)
            else:
                self.transport, self.at = "STOPPED", 0.0
        else:
            self.at, self.since = pos, time.time()

    def call(self, service_type, action, **args):
        with self.guard:
            self.calls.append(action)
            self._run()
            if action == "SetAVTransportURI":
                if "no-aiff" in self.faults and args["CurrentURI"].endswith(".aiff"):
                    raise UpnpError("SetAVTransportURI failed: Illegal MIME-type 714", "714")
                self.uri, self.at, self.transport, self.next_uri = args["CurrentURI"], 0.0, "STOPPED", ""
                self.length = self._length(self.uri)
            elif action == "SetNextAVTransportURI":
                self.next_uri = args["NextURI"]
            elif action == "Play":
                self.transport, self.since = "PLAYING", time.time()
            elif action == "Pause" and "no-pause" not in self.faults:
                self.transport = "PAUSED_PLAYBACK"
            elif action == "Stop":
                self.transport = "STOPPED"
            elif action == "Seek" and "no-seek" not in self.faults:
                self.at, self.since = seconds(args["Target"]), time.time()
            elif action == "SetVolume":
                self.levels.append(args["DesiredVolume"])
                self.level = args["DesiredVolume"]
            elif action == "GetVolume":
                return {"CurrentVolume": str(self.level)}
            elif action == "GetTransportInfo":
                return {"CurrentTransportState": self.transport}
            elif action == "GetPositionInfo":
                return {"TrackURI": self.uri, "RelTime": hms(self.at), "TrackDuration": hms(self.length)}
            return {}


class SoundsTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        patch = mock.patch.object(config, "DATA_DIR", Path(self.tmp.name))
        patch.start()
        self.addCleanup(patch.stop)

    def samples(self, f):
        with wave.open(str(f)) as w:
            data = w.readframes(w.getnframes())
        return [int.from_bytes(data[i : i + 2], "little", signed=True) for i in range(0, len(data), 4)]

    def test_the_first_part_leaves_time_to_load_the_second(self):
        self.assertGreaterEqual(testsounds.CUT, 15, "the Evo asks for the next track 10 seconds before the end")

    def test_as_many_beeps_as_asked_and_all_quiet(self):
        for n in testsounds.BEEPS:
            s = self.samples(testsounds.beeps("wav", n))
            self.assertLessEqual(max(map(abs, s)), 32767 * testsounds.LEVEL)
            loud = [any(abs(v) > 1000 for v in s[i : i + 441]) for i in range(0, len(s), 441)]  # 10 ms each
            self.assertEqual(sum(1 for a, b in zip([False, *loud], loud, strict=False) if b and not a), n)

    @unittest.skipUnless(shutil.which("ffmpeg"), "needs ffmpeg")
    def test_every_format_is_made_once_and_only_those_are_served(self):
        made = [testsounds.beeps(f, 2) for f in testsounds.FORMATS] + [testsounds.seek_tone(), *testsounds.steady()]
        for f in made:
            self.assertEqual(testsounds.served(f.name), f)
            self.assertGreater(f.stat().st_size, 1000)
        self.assertEqual(sorted(p.name for p in testsounds.folder().iterdir()), sorted(f.name for f in made), "nothing left behind")
        (testsounds.folder() / "other.wav").write_bytes(b"x")
        for name in ("other.wav", "../library.db", "flac-9-1.flac", ""):
            self.assertIsNone(testsounds.served(name))


class VerdictTest(unittest.TestCase):
    GOOD = {s: "ok" for s in devicetest.STEPS}
    CAN = {"formats": ["flac", "mp3", "wav", "aiff"]}

    def of(self, can=None, **changes):
        return devicetest.verdict({**self.GOOD, **changes}, can or self.CAN)

    def test_verdicts(self):
        self.assertEqual(self.of(), "pass")
        self.assertEqual(self.of(gapless="gap", volume="off", standby="no", screen="no"), "pass", "written down, not a failure")
        self.assertEqual(self.of(standby="skipped", gapless="no"), "pass")
        self.assertEqual(self.of(aiff="failed"), "limits", "it says it plays AIFF")
        self.assertEqual(self.of({"formats": ["flac", "mp3", "wav"]}, aiff="failed"), "pass", "it never said so")
        self.assertEqual(self.of(wav="failed"), "limits")
        self.assertEqual(self.of(seek="failed"), "limits")
        self.assertEqual(self.of(volume="failed"), "limits")
        self.assertEqual(self.of(pause="untested"), "limits")
        for bad in ("flac", "mp3", "stop"):
            self.assertEqual(self.of(**{bad: "failed"}), "problems")
        self.assertEqual(self.of(flac="untested", mp3="untested"), "problems")


@unittest.skipUnless(shutil.which("ffmpeg"), "needs ffmpeg")
class RunTest(unittest.TestCase):
    apart = True  # each run plays in real time: dealt out to several processes

    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(cls.tmp.cleanup)
        root = Path(cls.tmp.name)
        for target, name, value in (
            (config, "DATA_DIR", root),
            (config, "PUBLIC_HOST", "127.0.0.1"),
            (renderers, "SETTINGS_FILE", root / "settings.json"),
            (player, "POLL_ZONES", False),
            (player, "player", None),
            (devicetest, "TICK", 0.02),
            (devicetest, "PAUSED", 0.1),
            (devicetest, "STARTS", 0.6),
        ):
            patch = mock.patch.object(target, name, value)
            patch.start()
            cls.addClassCleanup(patch.stop)
        database.connect(root / "library.db", root / "user.db")
        c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (1, 'A\x1fa', 'Album', 'Artist', 'A')")
        c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)"
                  " VALUES (1, 'A/01.flac', 'A', 0, 0, 'Song 1', 'Artist', 'Album', 1, 200, 1)")  # fmt: skip
        c.commit()

    def device(self, *faults):
        dev = FastRenderer(f"uuid:test-{self._testMethodName}", *faults)
        streammagic._known[dev.udn] = False
        with renderers._lock:
            renderers._devices[dev.udn] = dev
        capabilities._look_at[dev.udn] = float("inf")
        capabilities._facts[dev.udn] = {"volume": True, "gapless": "no-next" not in faults, "seek": True, "formats": ["flac", "mp3", "wav", "aiff"]}

        def gone():
            with renderers._lock:
                renderers._devices.pop(dev.udn, None)
            player._zones.pop(dev.udn, None)
            devicetest._runs.pop(dev.udn, None)
            capabilities._facts.pop(dev.udn, None)
            capabilities._look_at.pop(dev.udn, None)
            streammagic._known.pop(dev.udn, None)

        self.addCleanup(gone)
        self.addCleanup(capabilities.try_volume_again, dev.udn)
        return dev

    def listen(self, dev, step="", **says):
        """The person: hears what the device really plays. `says` answers a kind of question otherwise (a list: one after another)."""
        res = devicetest.start(dev.udn, step)
        self.kinds, self.sounds = [], []
        end = time.time() + 30
        while res["state"] == "running" and time.time() < end:
            ask = res["ask"]
            self.sounds.append((ask["kind"] if ask else res["step"], res["sound"]))
            if ask:
                kind = ask["kind"]
                if not self.kinds or self.kinds[-1] != (kind, ask["id"]):
                    self.kinds.append((kind, ask["id"]))
                beeps = (dev.uri.rsplit("/", 1)[-1] + "-").split("-")[1]
                right = {
                    "beeps": beeps,
                    "again": beeps,
                    "ready": "play",
                    "paused": "yes",
                    "pitch": "high",
                    "steady": "steady",
                    "quieter": "yes",
                    "screen": "yes",
                    "standby": "yes",
                }[kind]
                said = says.get(kind, right)
                res = devicetest.answer(dev.udn, res["token"], ask["id"], said.pop(0) if isinstance(said, list) else said)
            time.sleep(0.01)
            res = devicetest.status(dev.udn, res["token"])
        return res

    def test_a_good_device_passes_and_the_music_comes_back(self):
        dev = self.device()
        pl = player.zone(dev.udn)
        pl.select(dev.udn)
        pl.play_tracks([1], 0)
        dev.at = 37
        pl._poll()
        res = self.listen(dev)
        self.assertEqual((res["state"], res["verdict"]), ("done", "pass"), res)
        self.assertEqual({s: r for s, r in res["results"].items() if r != "ok"}, {"standby": "no"})
        self.assertIn("/media/1.flac", dev.uri)
        self.assertEqual(dev.transport, "PLAYING")
        self.assertEqual((dev.level, max(dev.levels), min(dev.levels)), (40, 40, 28), "lowered, then back, never above")
        self.assertFalse(pl.calibrating or pl.testing)
        self.assertFalse(devicetest.left_volume(dev.udn))
        kept = devicetest.last(dev.udn)
        self.assertEqual((kept["model"], kept["verdict"], kept["counts"]), ("Renderer", "pass", "seconds"))
        self.assertNotIn(dev.udn, json.dumps(kept))
        self.assertNotIn(dev.name, json.dumps({k: v for k, v in kept.items() if k != "maker"}))

    def test_one_wrong_count_is_asked_again_two_fail(self):
        dev = self.device("no-aiff")
        res = self.listen(dev, beeps="1")  # every first count is wrong, the second right
        self.assertEqual((res["results"]["flac"], res["results"]["aiff"], res["verdict"]), ("ok", "failed", "limits"))
        res = self.listen(dev, beeps="1", again="1")
        self.assertEqual((res["results"]["flac"], res["verdict"]), ("failed", "problems"))

    def test_what_fails_is_named(self):
        for fault, step in (("no-pause", "pause"), ("no-seek", "seek")):
            with self.subTest(fault):
                res = self.listen(self.device(fault))
                self.assertEqual((res["results"][step], res["verdict"]), ("failed", "limits"))

    def test_a_device_that_does_not_take_the_next_track_is_given_it(self):
        res = self.listen(self.device("no-next"))
        self.assertEqual((res["results"]["next"], res["results"]["gapless"], res["verdict"]), ("ok", "no", "pass"))

    def test_a_next_track_that_is_forgotten(self):
        res = self.listen(self.device("stops"))
        self.assertEqual((res["results"]["next"], res["results"]["gapless"], res["verdict"]), ("ok", "failed", "limits"))

    def test_the_pause_is_heard_too(self):
        res = self.listen(self.device(), paused=["replay", "yes"])
        self.assertEqual([k for k, _ in self.kinds].count("paused"), 2)
        self.assertEqual(res["results"]["pause"], "ok")
        self.assertTrue([s for _, s in self.sounds if s and s["kind"] == "pause" and s["paused"]], "the page can show it")
        self.assertEqual(self.listen(self.device(), paused="no")["results"]["pause"], "failed", "whatever the device says")

    def test_a_long_answer_does_not_turn_the_tone_high_by_itself(self):
        dev = self.device()
        self.listen(dev)
        run = devicetest.Run(player.zone(dev.udn), dev, {})
        dev.call("", "SetAVTransportURI", CurrentURI=run._url(testsounds.seek_tone()))
        dev.at = testsounds.SEEK_TO + 5
        dev.call("", "Play")
        dev.calls.clear()
        with mock.patch.object(run, "question", lambda kind: "high"):
            self.assertEqual(run.seek(), "ok")
        self.assertLess(dev.calls.index("SetAVTransportURI"), dev.calls.index("Seek"), "from its beginning, then the jump")

    def test_a_gap_is_written_down(self):
        res = self.listen(self.device(), steady="gap")
        self.assertEqual((res["results"]["gapless"], res["verdict"]), ("gap", "pass"))

    def test_the_gap_is_explained_first_and_heard_again(self):
        dev = self.device()
        res = self.listen(dev, steady=["replay", "steady"])
        kinds = [k for k, _ in self.kinds]
        self.assertEqual(kinds[kinds.index("ready") :][:3], ["ready", "steady", "steady"])
        self.assertEqual((res["results"]["next"], res["results"]["gapless"]), ("ok", "ok"))

    def test_what_plays_can_be_drawn_and_tells_no_answer(self):
        dev = self.device()
        res = self.listen(dev, steady=["replay", "steady"])
        seen = {kind: s for kind, s in self.sounds if s}
        self.assertEqual({k: s["kind"] for k, s in seen.items() if k in ("beeps", "pitch", "steady", "quieter")},
                         {"beeps": "beeps", "pitch": "jump", "steady": "gap", "quieter": "quieter"})  # fmt: skip
        self.assertEqual({tuple(s) for _, s in self.sounds if s and s["kind"] == "beeps"}, {("kind", "over")}, "no length: it would tell how many")
        self.assertEqual((seen["steady"]["cut"], seen["steady"]["length"]), (testsounds.CUT, testsounds.STEADY))
        self.assertGreater(seen["pitch"]["cut"], testsounds.SEEK_TO)
        self.assertGreater(seen["quieter"]["cut"], 0)
        self.assertFalse({"ready", "screen", "standby"} & set(seen), "nothing to draw there")
        self.assertIsNone(res["sound"])

    def test_a_position_in_whole_seconds_places_the_tone_by_its_earliest_start(self):
        run = devicetest.Run(None, self.device(), {})
        with mock.patch.object(run, "_url", lambda f: f), mock.patch.object(devicetest.time, "monotonic") as clock:

            def see(now, state, at, uri="tone"):
                clock.return_value = now
                run._see(state, at, uri)
                return run.json()["sound"]

            run.follow("gap", "tone", 14.0, 8.0)
            self.assertIsNone(see(100.5, "PLAYING", 0.0))
            see(101.9, "PLAYING", 1.0)  # started at 100: rounded down
            see(103.05, "PLAYING", 3.0)
            see(104.8, "PLAYING", 4.0)
            self.assertEqual(see(109.05, "PLAYING", 0.9, "second"), {"kind": "gap", "at": 9.0, "cut": 8.0, "length": 14.0, "paused": False})
            self.assertEqual(see(130, "STOPPED", 0.0)["at"], 14.0)
            run.follow("pause", "tone", 12.0)
            see(202.0, "PLAYING", 2.0)
            self.assertEqual(
                [see(t, "PAUSED_PLAYBACK", 3.0) for t in (204, 209)], [{"kind": "pause", "at": 3.0, "cut": None, "length": 12.0, "paused": True}] * 2
            )
            self.assertEqual(see(210.0, "PLAYING", 3.0)["at"], 3.0, "the pause is not counted")
            run.follow("beeps", "tone", 4.0)
            self.assertEqual([see(t, "PLAYING", at)["over"] for t, at in ((301.0, 1.0), (305.0, 4.0))], [False, True])

    def test_one_check_again_takes_the_place_of_its_answer(self):
        dev = self.device()
        with self.assertRaisesRegex(UpnpError, "whole test first"):
            devicetest.start(dev.udn, "seek")
        self.listen(dev, steady="gap", pitch="low")
        devicetest.reported(dev.udn)
        self.assertEqual(devicetest.last(dev.udn)["verdict"], "limits")
        for step, asked in (("gapless", ["ready", "steady"]), ("seek", ["pitch"])):
            res = self.listen(dev, step)
            self.assertEqual((res["state"], res["only"], [k for k, _ in self.kinds]), ("done", step, asked))
        kept = devicetest.last(dev.udn)
        self.assertEqual((kept["verdict"], kept["steps"]["gapless"], kept["steps"]["seek"], kept["steps"]["flac"]), ("pass", "ok", "ok", "ok"))
        self.assertNotIn("reported", kept, "another result than the one sent")
        for step in ("flac", "pause", "stop", "volume", "screen"):  # each on its own
            self.assertEqual(self.listen(dev, step)["results"][step], "ok", step)
        with self.assertRaises(UpnpError):
            devicetest.start(dev.udn, "nothing")

    def test_a_check_again_is_not_made_in_the_music_and_gives_it_back(self):
        dev = self.device()
        self.listen(dev)
        pl = player.zone(dev.udn)
        pl.select(dev.udn)
        pl.play_tracks([1], 0)
        dev.at = 5
        pl._poll()
        res = devicetest.start(dev.udn, "seek")
        end = time.time() + 5
        while not res["ask"] and time.time() < end:
            time.sleep(0.01)
            res = devicetest.status(dev.udn, res["token"])
        self.assertIn("/devicetest/seek", dev.uri, "the tone, not the music")
        self.assertEqual(devicetest.stop(dev.udn, res["token"])["state"], "stopped")
        self.assertIn("/media/1.flac", dev.uri)
        self.assertEqual(devicetest.last(dev.udn)["steps"]["seek"], "ok", "stopped: what was found before stays")

    def test_a_check_again_is_about_the_versions_of_its_test(self):
        dev = self.device()
        self.listen(dev)
        with mock.patch.object(config, "VERSION", "99.0.0"), self.assertRaisesRegex(UpnpError, "Wax Player was updated"):
            devicetest.start(dev.udn, "seek")
        with mock.patch.object(streammagic, "firmware", return_value="v2"), self.assertRaisesRegex(UpnpError, f"{dev.name} was updated"):
            devicetest.start(dev.udn, "seek")
        self.assertFalse(player.zone(dev.udn).testing)

    def asked(self, dev):
        res = devicetest.start(dev.udn)
        end = time.time() + 5
        while not res["ask"] and time.time() < end:
            time.sleep(0.01)
            res = devicetest.status(dev.udn, res["token"])
        return res

    def test_stopped_by_the_person(self):
        dev = self.device()
        res = self.asked(dev)
        pl = player.zone(dev.udn)
        with self.assertRaisesRegex(UpnpError, "another page"):
            devicetest.start(dev.udn)
        with self.assertRaisesRegex(UpnpError, "test is running"):
            Handler._player_command(None, pl, "stop", {})
        with self.assertRaisesRegex(UpnpError, "test is running"):
            player.choose("", pl, dev.udn)
        res = devicetest.stop(dev.udn, res["token"])
        self.assertEqual((res["state"], res["verdict"], dev.transport), ("stopped", "", "STOPPED"))
        self.assertFalse(pl.testing or pl.calibrating)
        self.assertIsNone(devicetest.last(dev.udn))

    def test_a_page_that_is_gone_ends_it(self):
        dev = self.device()
        self.asked(dev)
        run = devicetest._runs[dev.udn]
        run.seen -= devicetest.GONE + 1
        self.assertTrue(run.ended.wait(5))
        self.assertEqual(run.state, "stopped")

    def test_a_test_left_by_its_page_makes_room_for_a_new_one(self):
        dev = self.device()
        first = devicetest.start(dev.udn)
        with self.assertRaisesRegex(UpnpError, "another page"):
            devicetest.start(dev.udn)
        old = devicetest._runs[dev.udn]
        old.seen -= devicetest.LEFT + 1  # reloaded: nobody asks any more
        second = devicetest.start(dev.udn)
        self.assertEqual((old.state, second["state"]), ("stopped", "running"))
        self.assertNotEqual(first["token"], second["token"])
        self.assertTrue(player.zone(dev.udn).testing)
        devicetest.stop(dev.udn, second["token"])
        self.assertFalse(player.zone(dev.udn).testing)

    def test_another_source_is_left_alone(self):
        dev = self.device()
        dev.uri, dev.length, dev.transport, dev.since = "http://10.0.0.9/radio", 200.0, "PLAYING", time.time()
        with mock.patch.object(dev, "_length", return_value=200.0), self.assertRaisesRegex(UpnpError, "another source"):
            devicetest.start(dev.udn)
        self.assertNotIn("Stop", dev.calls)

    def test_a_group_of_rooms_is_not_tested(self):
        dev = self.device()
        with mock.patch.object(sonos, "room_names", return_value=["Kitchen", "Patio"]), self.assertRaisesRegex(UpnpError, "one room only"):
            devicetest.start(dev.udn)
        self.assertEqual(dev.calls, [])

    def test_a_restart_in_the_middle_gives_the_volume_back(self):
        dev = self.device()
        renderers.save_settings(devicetest_volume={dev.udn: 40})
        dev.level = 28
        pl = player.zone(dev.udn)
        pl.select(dev.udn)
        pl._step()
        self.assertEqual(dev.level, 40)
        self.assertFalse(devicetest.left_volume(dev.udn))

    def test_over_http_at_home_only(self):
        httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=httpd.serve_forever, daemon=True).start()
        self.addCleanup(httpd.server_close)
        self.addCleanup(httpd.shutdown)
        base = f"http://127.0.0.1:{httpd.server_address[1]}"

        def post(cmd, body, **headers):
            req = urllib.request.Request(f"{base}/api/devicetest/{cmd}", json.dumps(body).encode(), {"Content-Type": "application/json", **headers})
            try:
                with urllib.request.urlopen(req, timeout=10) as r:
                    return r.status, json.loads(r.read())
            except urllib.error.HTTPError as e:
                with e:
                    return e.code, json.loads(e.read())

        dev = self.device()
        self.assertEqual(post("start", {"udn": dev.udn}, **{"CF-Connecting-IP": "203.0.113.9"})[0], 403)
        self.assertEqual(post("start", {"udn": "uuid:none"})[0], 409)
        code, res = post("start", {"udn": dev.udn})
        self.assertEqual((code, res["state"], res["step"]), (200, "running", "flac"))
        self.assertEqual(post("stop", {"udn": dev.udn, "token": "no"})[0], 400)
        self.assertEqual(post("stop", {"udn": dev.udn, "token": res["token"]})[1]["state"], "stopped")
        f = testsounds.beeps("flac", 3)
        with urllib.request.urlopen(f"{base}/devicetest/{f.name}", timeout=5) as r:
            self.assertEqual((r.headers["Content-Type"], len(r.read())), ("audio/flac", f.stat().st_size))


if __name__ == "__main__":
    unittest.main()
