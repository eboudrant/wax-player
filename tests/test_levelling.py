"""Volume levelling between albums: album loudness (ReplayGain tags or EBU R128 with ffmpeg, kept in user.db) and the
device's volume set to the listener's volume plus the album's gain, within the max volume (server/loudness.py,
server/levelling.py)."""

import shutil
import subprocess
import tempfile
import threading
import time
import unittest
from pathlib import Path
from unittest import mock

from test_player_logic import ScriptedRenderer

from server import config, database, levelling, loudness, player, renderers, scanner, streammagic

FFMPEG = shutil.which("ffmpeg")


class MathTest(unittest.TestCase):
    def test_gain(self):
        self.assertEqual(loudness.gain_for(-10.0), -4.0, "loud: turned down")
        self.assertEqual(loudness.gain_for(-17.0), 3.0)
        self.assertEqual(loudness.gain_for(-30.0), loudness.MAX_BOOST, "quiet: up, but not more than MAX_BOOST")
        self.assertIsNone(loudness.gain_for(None))

    def test_album_loudness_is_the_energy_mean(self):
        self.assertEqual(loudness.album_lufs([(-10.0, 100), (-10.0, 300)]), -10.0)
        self.assertAlmostEqual(loudness.album_lufs([(-10.0, 100), (-20.0, 100)]), -12.6, delta=0.05, msg="loud parts weigh more")
        self.assertIsNone(loudness.album_lufs([(None, 100)]))

    def test_parse_ffmpeg_summary(self):
        text = "[Parsed_ebur128_0 @ 0x1] Summary:\n\n  Integrated loudness:\n    I:         -14.2 LUFS\n    Threshold: -24.5 LUFS\n"
        self.assertEqual(loudness.parse_integrated(text), -14.2)
        self.assertIsNone(loudness.parse_integrated("Integrated loudness:\n    I:   -inf LUFS"))
        self.assertIsNone(loudness.parse_integrated(""))


@unittest.skipIf(FFMPEG is None, "ffmpeg needed to make test files")
class MeasureTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        root = Path(cls.tmp.name)
        cls.saved = (config.MUSIC_DIR, config.ART_DIR, config.DATA_DIR, renderers.SETTINGS_FILE)
        config.MUSIC_DIR, config.ART_DIR, config.DATA_DIR = root / "music", root / "art", root
        config.ART_DIR.mkdir()
        renderers.SETTINGS_FILE = root / "settings.json"
        loud, tagged = config.MUSIC_DIR / "Loud - Album", config.MUSIC_DIR / "Tagged - Album"
        loud.mkdir(parents=True)
        tagged.mkdir(parents=True)
        for n in (1, 2):  # a 1 kHz sine at 1/8 of full scale (-18 dBFS), made stereo by ffmpeg: about -21 LUFS
            subprocess.run([FFMPEG, "-v", "error", "-f", "lavfi", "-i", "sine=frequency=1000:duration=4", "-ac", "2",
                            "-metadata", f"title=Loud {n}", "-metadata", "album=Loud", str(loud / f"0{n}.flac")], check=True)  # fmt: skip
            subprocess.run([FFMPEG, "-v", "error", "-f", "lavfi", "-i", "sine=frequency=1000:duration=2",
                            "-metadata", f"title=Tagged {n}", "-metadata", "album=Tagged", "-metadata", "REPLAYGAIN_ALBUM_GAIN=-3.50 dB",
                            str(tagged / f"0{n}.flac")], check=True)  # fmt: skip
        database.connect(root / "library.db", root / "user.db")
        scanner.scan(config.MUSIC_DIR)
        cls.keys = {r["title"]: r["key"] for r in database.query("SELECT key, title FROM albums")}

    @classmethod
    def tearDownClass(cls):
        config.MUSIC_DIR, config.ART_DIR, config.DATA_DIR, renderers.SETTINGS_FILE = cls.saved
        cls.tmp.cleanup()

    def test_measured_with_ebur128_and_kept(self):
        res = loudness.measure_album(self.keys["Loud"])
        self.assertEqual(res["source"], "r128")
        self.assertAlmostEqual(res["lufs"], -21.0, delta=1.0)
        self.assertEqual(loudness.album_gain(self.keys["Loud"]), (loudness.gain_for(res["lufs"]), "ready"))
        key = self.keys["Loud"]
        self.assertEqual(loudness.stored(key)["lufs"], res["lufs"], "kept in user.db")

    def test_replaygain_tags_are_read(self):
        res = loudness.measure_album(self.keys["Tagged"])
        self.assertEqual((res["source"], res["lufs"]), ("tags", loudness.RG_REFERENCE + 3.5))

    def test_a_failed_measure_is_not_kept(self):
        key = self.keys["Loud"]
        loudness.forget({key})
        with mock.patch.object(loudness, "measure_track", return_value=None) as tried:
            self.assertIsNone(loudness.measure_album(key))
            self.assertEqual(loudness.album_gain(key), (None, "unknown"), "not asked for again and again")
            self.assertNotIn(key, loudness._todo())
            self.assertEqual(tried.call_count, 2)
        loudness._not_measured.clear()  # the server starts again
        with database.lock():  # as an older version kept it
            database.conn().execute("INSERT INTO u.album_loudness VALUES (?, NULL, 'none', 2, 0)", (key,))
            database.conn().commit()
        self.assertIn(key, loudness._todo())
        self.assertEqual(loudness.measure_album(key)["source"], "r128")

    def test_other_files_in_the_same_places_are_measured_again(self):
        key, f = self.keys["Loud"], config.MUSIC_DIR / "Loud - Album" / "01.flac"
        loudness.measure_album(key)
        for title, seconds, kept in (("Loud 1 again", 4, True), ("Loud 1", 3, False)):
            subprocess.run([FFMPEG, "-v", "error", "-y", "-f", "lavfi", "-i", f"sine=frequency=1000:duration={seconds}", "-ac", "2",
                            "-metadata", f"title={title}", "-metadata", "album=Loud", str(f)], check=True)  # fmt: skip
            scanner.scan(config.MUSIC_DIR)
            self.assertEqual(loudness.stored(key) is not None, kept, title)

    def test_unknown_album_is_asked_for(self):
        with database.lock():
            database.conn().execute("DELETE FROM u.album_loudness")
            database.conn().commit()
        self.assertEqual(loudness.album_gain(self.keys["Loud"]), (None, "measuring"))
        self.assertIn(self.keys["Loud"], loudness._wanted)
        loudness._wanted.clear()


A1, A2 = "A1\x1fa", "A2\x1fa"  # the album keys


class VolumeRenderer(ScriptedRenderer):
    """A renderer with a volume: SetVolume moves it, and its dB are 1 dB a step (step 50 is -20 dB)."""

    def __init__(self, udn):
        super().__init__(udn=udn)
        self.step = 30

    def call(self, service_type, action, **args):
        if action == "SetVolume":
            self.step = int(args["DesiredVolume"])
        return super().call(service_type, action, **args)

    def db(self):
        return self.step - 70.0


class HeldTimer(threading.Timer):
    """A timer whose time comes when the test says so."""

    def start(self):
        pass

    def ends(self):
        self.interval = 0
        super().start()
        self.join(10)


class LevellerTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        root = Path(self.tmp.name)
        self.saved = (renderers.SETTINGS_FILE, player.POLL_SECONDS, config.PUBLIC_HOST, levelling.SETTLE)
        renderers.SETTINGS_FILE, player.POLL_SECONDS, config.PUBLIC_HOST = root / "settings.json", 3600, "127.0.0.1"
        database.connect(root / "library.db", root / "user.db")
        c = database.conn()
        for a in (1, 2):
            c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (?, ?, ?, 'Artist', ?)", (a, f"A{a}\x1fa", f"Album {a}", f"A{a}"))
            c.execute(
                "INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)"
                " VALUES (?, ?, ?, 0, 0, ?, 'Artist', ?, 1, 200, ?)",
                (a, f"A{a}/01.flac", f"A{a}", f"Song {a}", f"Album {a}", a),
            )
            c.execute(
                "INSERT INTO u.album_loudness (album_key, lufs, source, tracks, measured_at) VALUES (?, ?, 'r128', 1, 0)",
                (f"A{a}\x1fa", -10.0 if a == 1 else -25.0),  # album 1 loud (-4 dB), album 2 quiet (+6 dB at most)
            )
        c.commit()
        self.dev = VolumeRenderer("uuid:lev")
        streammagic._known[self.dev.udn] = False
        player._action_cache[self.dev.udn] = {"SetAVTransportURI", "Play"}
        with renderers._lock:
            renderers._devices[self.dev.udn] = self.dev
        renderers.set_max_volume(self.dev.udn, 50)
        for step in (10, 20, 30, 40, 50):
            renderers.learn_volume(self.dev.udn, step, step - 70.0)
        levelling.set_enabled(self.dev.udn, True)
        self.pl = player.Player(poll=False, udn=self.dev.udn)
        self.pl.select(self.dev.udn)
        self.lev = self.pl.lev
        self.lev.observe(self.dev.step, self.dev.db(), None, 0)  # the listener's volume: step 30, -40 dB

    def tearDown(self):
        self.lev.cancel()
        with renderers._lock:
            renderers._devices.pop(self.dev.udn, None)
        renderers.SETTINGS_FILE, player.POLL_SECONDS, config.PUBLIC_HOST, levelling.SETTLE = self.saved
        self.tmp.cleanup()

    def test_album_start_sets_the_volume_before_play(self):
        self.pl.play_tracks([1], 0)
        self.assertEqual(self.dev.step, 26, "-40 dB - 4 dB: step 26")
        self.assertEqual(self.pl.state()["levelling"], {"on": True, "gain_db": -4.0, "status": "ready"})
        self.lev.set_at = 0  # later: the knob
        self.dev.step = 20
        self.lev.observe(self.dev.step, self.dev.db(), A1, 30.0)
        self.assertEqual(self.lev.base, -46.0, "the listener's volume is the knob's less the album's gain")
        self.pl.play_tracks([2], 0)
        self.assertEqual(self.dev.step, 30, "-46 dB + 6 dB")

    def test_discs_made_one_while_they_play_leave_the_volume(self):
        self.pl.play_tracks([1], 0)
        entry = self.pl.queue[0].entry
        self.lev.observe(self.dev.step, self.dev.db(), A1, 30.0, entry)
        self.lev.set_at = 0
        self.lev.schedule(entry + 1, A2, time.time() + 60)
        self.lev.observe(self.dev.step, self.dev.db(), "a set", 31.0, entry)  # the same track, in another album now
        self.assertEqual((self.dev.step, self.lev.album_key, self.lev.gain), (26, "a set", -4.0))
        self.assertIsNone(self.lev._timer, "the next disc is of the same album now: nothing to wait for")
        with mock.patch.object(player.Player, "_album_of", return_value="a set"), mock.patch.object(loudness, "album_gain", return_value=(-1.0, "ready")):
            self.pl.play_tracks([1], 0)  # started anew: the level of what it is now
        self.assertEqual((self.dev.step, self.lev.carried), (29, False))
        self.lev.observe(self.dev.step, self.dev.db(), A2, 0.0, entry + 1)  # another track: its own level
        self.assertEqual((self.dev.step, self.lev.album_key), (36, A2))

    def test_never_above_the_max_volume(self):
        self.dev.step = 48
        self.lev.set_at = 0
        self.lev.observe(48, self.dev.db(), None, 0)
        self.pl.play_tracks([2], 0)
        self.assertEqual(self.dev.step, 50, "+6 dB wanted, the max volume is 50")

    def test_the_gain_really_applied_is_read_back(self):
        self.pl.play_tracks([1], 0)  # step 26, expected -44 dB
        self.lev.observe(26, -45.0, A1, 1.0)  # the device says -45 (its curve differs from the estimate)
        self.assertEqual((self.lev.base, self.lev.gain), (-40.0, -5.0))

    def test_turned_off_gives_the_volume_back(self):
        self.pl.play_tracks([1], 0)
        levelling.set_enabled(self.dev.udn, False)
        self.lev.turned_off()
        self.assertEqual(self.dev.step, 30)
        self.assertEqual(self.pl.state()["levelling"]["status"], "off")

    def playing_before_album_2(self) -> int:
        """Album 1 plays (step 26), album 2 comes next: its queue entry."""
        self.pl.play_tracks([1, 2], 0)
        self.pl.transport = "PLAYING"
        self.assertEqual(self.dev.step, 26)
        return self.pl.queue[1].entry

    def held(self, entry: int, at: float) -> "HeldTimer":
        """What `schedule` set for the end of the album, which comes when the test says so."""
        with mock.patch.object(threading, "Timer", HeldTimer):
            self.lev.schedule(entry, A2, at=at)
        return self.lev._timer

    def test_a_gapless_change_is_timed(self):
        """With a real timer; the others hold it, so that a slow machine changes nothing."""
        entry = self.playing_before_album_2()
        self.lev.schedule(entry, A2, at=time.time() + 0.05)
        until = time.monotonic() + 10
        while self.dev.step != 36 and time.monotonic() < until:
            time.sleep(0.01)
        self.assertEqual(self.dev.step, 36, "-40 dB + 6 dB at the end of the previous album")

    def test_an_end_is_timed_once(self):
        entry, at = self.playing_before_album_2(), time.time() + 20
        first = self.held(entry, at)
        self.assertAlmostEqual(first.interval, 20, delta=10)
        self.assertIs(self.held(entry, at), first, "once per entry")
        first.ends()
        self.assertEqual(self.dev.step, 36)
        self.assertIsNone(self.held(entry, at), "done already")

    def test_an_end_that_moved_is_timed_again(self):
        """The listener went back in the album's last track: the volume of the next album waits for the new end."""
        entry, now = self.playing_before_album_2(), time.time()
        first, second = self.held(entry, now + 20), self.held(entry, now + 80)
        self.assertTrue(first.finished.is_set(), "called off")
        first.function(*first.args)  # it had begun just then
        self.assertEqual(self.dev.step, 26, "not at the time that was planned first")
        third = self.held(entry, now + 20)  # and forward again
        second.ends()
        self.assertEqual(self.dev.step, 26)
        third.ends()
        self.assertEqual(self.dev.step, 36)

    def test_the_volume_of_another_source_is_left_alone(self):
        timer = self.held(self.playing_before_album_2(), time.time() + 20)
        self.pl.external = True  # the radio, meanwhile
        timer.ends()
        self.assertEqual(self.dev.step, 26)
        self.assertIsNone(self.lev.timer_for)

    def test_an_album_taken_out_of_the_queue_is_not_levelled_for(self):
        timer = self.held(self.playing_before_album_2(), time.time() + 20)
        self.pl.clear_upcoming()
        timer.ends()
        self.assertEqual(self.dev.step, 26)

    def test_a_restart_keeps_the_gain_of_the_album_playing(self):
        self.pl.play_tracks([1], 0)  # step 26: -4 dB kept in settings
        again = levelling.Leveller(self.pl)
        again.observe(26, self.dev.db(), A1, 60.0)  # the first reading after a restart, mid-album
        self.assertEqual((again.base, again.gain, again.album_key), (-40.0, -4.0, A1))

    def test_a_restart_during_another_album_starts_from_the_gain_set_last(self):
        self.pl.play_tracks([2], 0)  # step 36: +6 dB kept in settings
        again = levelling.Leveller(self.pl)
        again.observe(36, self.dev.db(), A1, 60.0)  # after a restart the device plays album 1 (set elsewhere)
        self.assertEqual(again.base, -40.0, "the listener's volume, not the boosted one")
        self.assertEqual(self.dev.step, 26, "album 1 from the listener's volume: -40 - 4 dB, not +6 - 4")

    def test_a_pause_before_the_end_of_an_album_waits(self):
        self.pl.transport = "PAUSED_PLAYBACK"
        self.held(7, time.time() + 20).ends()
        self.assertEqual(self.dev.step, 30, "paused: the volume does not move")
        self.assertIsNone(self.lev.timer_for, "after Play the next poll times it again")

    def test_a_bad_reading_or_saved_gain_never_drops_the_volume(self):
        """A device reported about 21 million dB once: it became the saved gain and every album start went to step 1."""
        self.lev.observe(30, 21474836.47, None, 0)  # a placeholder, not a volume: ignored
        self.assertEqual((self.lev.base, self.lev.gain), (-40.0, 0.0))
        self.pl.play_tracks([1], 0)
        self.lev.observe(26, 21474836.47, A1, 1.0)  # right after our change, the same placeholder
        self.assertEqual(self.lev.gain, -4.0, "the gain applied stays what it was")
        renderers.save_settings(levelling_applied={self.dev.udn: {"album_key": "A1\x1fa", "gain": 21474695.5}})
        again = levelling.Leveller(self.pl)
        again.observe(26, self.dev.db(), None, 60.0)  # a restart with that bad gain saved
        self.assertEqual((again.base, again.gain), (-44.0, 0.0), "the bad saved gain ignored: the volume as it is")
        self.lev.gain, self.lev.base = 21474728.5, -21474768.5  # a bad number already in memory (before this fix)
        self.lev.set_at = 0
        self.lev.observe(26, self.dev.db(), A1, 61.0)
        self.assertEqual((self.lev.base, self.lev.gain), (-44.0, 0.0), "started again from the reading")
        self.pl.play_tracks([2], 0)
        self.assertEqual(self.dev.step, 32, "the next album from the volume as it is: -44 dB + 6 dB, not step 1")

    def test_an_unavailable_folder_is_not_marked_unmeasurable(self):
        c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (3, 'A3\x1fa', 'Album 3', 'Artist', 'A3')")
        c.execute(
            "INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)"
            " VALUES (3, 'A3/01.flac', 'A3', 0, 0, 'Song 3', 'Artist', 'Album 3', 1, 200, 3)"
        )
        c.commit()
        self.assertIsNone(loudness.measure_album("A3\x1fa"), "the file is not there")
        self.assertIsNone(loudness.stored("A3\x1fa"), "measured when the folder is back")


if __name__ == "__main__":
    unittest.main()
