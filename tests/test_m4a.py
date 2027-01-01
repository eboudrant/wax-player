"""Music in .m4a files: AAC is in the library and goes to the players as it is; Apple Lossless, which many cannot play, is left out and counted."""

import contextlib
import shutil
import subprocess
import tempfile
import time
import unittest
from pathlib import Path
from unittest import mock

from server import capabilities, config, database, duplicates, libstats, media, player, renderers, scanner, smaller, tags


def made(path: Path, codec: str, album="Night Ferry", no=1, seconds=2, **tag):
    path.parent.mkdir(parents=True, exist_ok=True)
    words = {
        "title": f"Song {no}",
        "artist": "Mara Lindqvist",
        "album_artist": "Mara Lindqvist",
        "album": album,
        "track": f"{no}/9",
        "disc": "1/2",
        "date": "2004",
        **tag,
    }
    said = [x for k, v in words.items() for x in ("-metadata", f"{k}={v}")]
    how = {"aac": ["-c:a", "aac", "-b:a", "128k"], "alac": ["-c:a", "alac"], "flac": ["-c:a", "flac"]}[codec]
    sine = ["-f", "lavfi", "-i", f"sine=frequency=440:duration={seconds}:sample_rate=44100"]
    subprocess.run([config.FFMPEG, "-v", "error", "-y", *sine, *how, *said, str(path)], check=True)


@unittest.skipUnless(shutil.which(config.FFMPEG), "needs ffmpeg")
class M4aTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = Path(tmp.name)
        self.music = root / "music"
        self.music.mkdir()
        self.addCleanup(self.clear)
        for target, name, value in (
            (config, "MUSIC_DIR", self.music),
            (config, "MUSIC_DIR_DISPLAY", str(self.music)),
            (config, "ART_DIR", root / "art"),
            (config, "METADATA_ONLINE", False),
            (renderers, "SETTINGS_FILE", root / "settings.json"),
            (scanner, "_albums_complete", mock.Mock()),
        ):
            p = mock.patch.object(target, name, value)
            p.start()
            self.addCleanup(p.stop)
        config.ART_DIR.mkdir()
        database.connect(root / "library.db", root / "user.db")
        self.clear()

    @staticmethod
    def clear():
        for kept in (scanner._seen, scanner._arriving, scanner._dirs, scanner._damaged, scanner._tries, scanner._lost, media._unplayed):
            kept.clear()

    def test_aac_is_in_the_library_and_alac_is_counted(self):
        made(self.music / "Ferry" / "1.m4a", "aac")
        made(self.music / "Ferry" / "2.M4A", "aac", no=2)
        made(self.music / "Lossless" / "1.m4a", "alac", album="Other")
        changes = scanner.scan()
        self.assertEqual(changes["left_out"], {"ALAC": 1})
        self.assertNotIn("damaged", changes)
        self.assertEqual(scanner.state()["error"], "", "nothing is wrong with it")
        (album,) = database.list_albums()
        self.assertEqual(
            (album["title"], album["artist"], album["year"], album["track_count"], album["format"]), ("Night Ferry", "Mara Lindqvist", 2004, 2, "AAC")
        )
        t = database.get_track(database.get_album(album["id"])["tracks"][0]["id"])
        self.assertEqual((t["title"], t["track_no"], t["disc_no"], t["codec"]), ("Song 1", 1, 1, "aac"))
        self.assertAlmostEqual(t["duration"], 2, delta=0.1)
        self.assertEqual(self.read(), 0, "the one left out is not read at each scan")
        stats = libstats.library_stats()
        self.assertEqual([f["label"] for f in stats["formats"]], ["AAC"])
        self.assertEqual([q["label"] for q in stats["quality"]], ["Lossy"])
        self.assertEqual(stats["resolutions"], [], "those are of lossless music")

    def read(self, **at):
        """How many files are asked what they are, in one scan."""
        with mock.patch.object(media, "about", side_effect=media.about) as about:
            self.assertEqual(scanner.scan().get("left_out"), at.get("left_out", {"ALAC": 1}))
        return about.call_count

    def test_what_is_left_out_is_read_once(self):
        """Nothing about it is a fault that passes: neither a start of the server nor the time of the tries has it read again."""
        f = self.music / "Lossless" / "1.m4a"
        made(f, "alac")
        self.assertEqual(self.read(), 1)
        self.clear()  # the server started anew
        self.assertEqual(self.read(), 0)
        later = time.time() + 7 * 3600
        with mock.patch.object(time, "time", lambda: later):
            self.assertEqual(self.read(), 0)
        made(f, "alac", seconds=3)
        self.assertEqual(self.read(), 1, "it changed")
        with mock.patch.object(media, "AAC", frozenset({"aac", "alac"})):
            self.assertEqual(self.read(left_out=None), 1, "its kind is played now")
        self.assertEqual(len(database.query("SELECT 1 FROM tracks")), 1)
        made(f, "alac", seconds=4)
        self.assertEqual(self.read(), 1, "and no more")
        self.assertEqual(database.query("SELECT 1 FROM tracks"), [])
        f.unlink()
        self.read(left_out=None)
        self.assertEqual(database.query("SELECT 1 FROM left_out"), [])

    def test_a_scan_that_was_cut_short_leaves_nothing_behind(self):
        """Between the word that it is left out and its going: the next scan ends it."""
        f = self.music / "1.m4a"
        made(f, "aac")
        made(self.music / "2.m4a", "aac", no=2)
        scanner.scan()
        made(f, "alac")
        with mock.patch.object(scanner.moved, "remember", side_effect=OSError("the disk is full")), contextlib.suppress(OSError):
            scanner.scan()
        self.clear()
        self.assertEqual(self.read(), 0)
        self.assertEqual([r["path"] for r in database.query("SELECT path FROM tracks")], ["2.m4a"])

    def test_a_folder_that_is_away_keeps_what_was_found_out(self):
        made(self.music / "Lossless" / "1.m4a", "alac")
        made(self.music / "1.m4a", "aac")
        self.read()
        away = self.music.rename(self.music.with_name("away"))
        with self.assertRaises(FileNotFoundError):
            scanner.scan()
        away.rename(self.music)
        self.assertEqual(self.read(), 0)

    def test_one_that_is_damaged_is_told_as_such(self):
        (self.music / "1.m4a").write_bytes(b"x")
        changes = scanner.scan()
        self.assertEqual((changes.get("left_out"), changes["damaged"]), (None, 1))

    def test_the_better_copy_is_kept(self):
        """It has lost something, as an MP3: a FLAC of the same album wins, whatever its numbers say."""
        made(self.music / "A" / "1.m4a", "aac")
        made(self.music / "B" / "1.flac", "flac")
        made(self.music / "A" / "2.m4a", "aac", no=2)
        made(self.music / "B" / "2.flac", "flac", no=2)
        scanner.scan()
        ranked = sorted(duplicates._albums(), key=duplicates._rank)
        self.assertEqual([(a["format"].split()[0], a["lossy"]) for a in ranked], [("FLAC", 0), ("AAC", 1)])

    def test_it_is_sent_as_it_is(self):
        self.assertEqual(player.MIME[".m4a"], "audio/mp4")
        self.assertEqual(smaller.size("aac", 200, 8_000_000), 0, "small already: no copy, no MP3 of it")
        dev = mock.Mock(**{"has.return_value": True, "call.return_value": {"Sink": "http-get:*:audio/flac:*,http-get:*:audio/mp4:*"}})
        self.assertEqual(capabilities._formats(dev), ["flac", "aac"])

    def test_other_files_are_asked_as_before(self):
        """A kind that is not looked for in an .m4a only: whatever ffprobe says of a .wav is taken as it was."""
        said = b'{"streams": [{"codec_type": "audio", "codec_name": "ac3"}], "format": {"duration": "1"}}'
        with mock.patch.object(media, "_run", return_value=mock.Mock(returncode=0, stdout=said)):
            self.assertIsNotNone(media.about(Path("x.wav")))
            self.assertIsNone(media.about(Path("x.m4a")))
            self.assertEqual(media.unplayed(Path("x.m4a")), "AC3")
            self.assertEqual(tags.parse_probe(media.about(Path("x.wav")))["codec"], "ac3")
