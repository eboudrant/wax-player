"""Tag parsing and fallbacks for untagged rips (no ffmpeg needed)."""

import contextlib
import io
import shutil
import subprocess
import tempfile
import time
import unicodedata
import unittest
from pathlib import Path
from unittest import mock

from server import config, database, media, tags
from server.scanner import album_folder, album_group, strip_disc


def _probe_json(fmt_tags=None, codec="flac", bits="16", art=False):
    streams = [{"codec_type": "audio", "codec_name": codec, "sample_rate": "44100", "bits_per_raw_sample": bits, "channels": 2}]
    if art:
        streams.append({"codec_type": "video", "codec_name": "mjpeg", "disposition": {"attached_pic": 1}})
    return {"format": {"duration": "264.22", "tags": fmt_tags or {}}, "streams": streams}


EMPTY = tags.parse_probe(_probe_json())


class ParseProbeTest(unittest.TestCase):
    def test_flac_uppercase_keys(self):
        raw = {"TITLE": "Hi Scores", "ARTIST": "Boards of Canada", "ALBUM": "Hi Scores", "track": "6/12", "disc": "1", "DATE": "1996-10-21"}
        t = tags.parse_probe(_probe_json(raw))
        self.assertEqual((t["title"], t["artist"], t["album"]), ("Hi Scores", "Boards of Canada", "Hi Scores"))
        self.assertEqual((t["track_no"], t["disc_no"], t["year"]), (6, 1, 1996))
        self.assertEqual((t["codec"], t["sample_rate"], t["bits"]), ("flac", 44100, 16))
        self.assertAlmostEqual(t["duration"], 264.22)

    def test_aiff_id3_album_artist_and_art(self):
        raw = {"title": "PREY", "artist": "SZARY", "album_artist": "Modeselektor", "track": "1"}
        t = tags.parse_probe(_probe_json(raw, codec="pcm_s24be", bits="24", art=True))
        self.assertEqual(t["album_artist"], "Modeselektor")
        self.assertTrue(t["has_art"])
        self.assertEqual(t["bits"], 24)

    @unittest.skipUnless(shutil.which(config.FFPROBE) and shutil.which(config.FFMPEG), "needs ffmpeg")
    def test_the_disc_of_an_old_mp3(self):
        """ID3v2.2, three letters for a name: ffprobe has words of its own for all of them but the disc."""

        def frame(name, text):
            return name + (len(text) + 1).to_bytes(3) + b"\0" + text

        tag = b"".join(frame(*f) for f in ((b"TT2", b"One"), (b"TAL", b"Two discs"), (b"TRK", b"3/9"), (b"TPA", b"2/3")))
        size = bytes(len(tag) >> n & 127 for n in (21, 14, 7, 0))
        sound = [config.FFMPEG, "-v", "error", "-f", "lavfi", "-i", "sine=duration=1", "-write_xing", "0", "-id3v2_version", "0", "-f", "mp3", "-"]
        with tempfile.TemporaryDirectory() as d:
            old = Path(d) / "old.mp3"
            old.write_bytes(b"ID3\2\0\0" + size + tag + subprocess.run(sound, check=True, capture_output=True).stdout)
            t = tags.parse_probe(media.about(old))
        self.assertEqual((t["title"], t["album"], t["track_no"], t["disc_no"]), ("One", "Two discs", 3, 2))

    def test_untagged(self):
        self.assertEqual((EMPTY["title"], EMPTY["artist"], EMPTY["track_no"], EMPTY["has_art"]), ("", "", 0, False))


class FallbackTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.folder = Path(self.tmp.name) / "Ken Ishii - Mix-Up, Volume 3"
        self.folder.mkdir()

    def tearDown(self):
        self.tmp.cleanup()

    def _cue(self, text):
        (self.folder / "Mix-Up, Volume 3.cue").write_text(text, encoding="utf-8")
        return tags.read_cue(self.folder)

    def test_cue_sheet(self):
        cue = self._cue(
            'REM DATE 1996\nPERFORMER "Ken Ishii"\nTITLE "Mix-Up, Volume 3"\nFILE "01 - Ken Ishii - Kala.wav" WAVE\n'
            '  TRACK 01 AUDIO\n    TITLE "Kala"\n    PERFORMER "Ken Ishii"\n'
        )
        t = tags.fill_fallbacks(self.folder / "01 - Ken Ishii - Kala.wav", EMPTY, cue)
        self.assertEqual(
            (t["title"], t["artist"], t["album"], t["album_artist"], t["track_no"], t["year"]), ("Kala", "Ken Ishii", "Mix-Up, Volume 3", "Ken Ishii", 1, 1996)
        )

    def test_one_file_for_many_songs(self):
        cue = self._cue('TITLE "Orbits"\nPERFORMER "Ada"\nFILE "album.wav" WAVE\n  TRACK 01 AUDIO\n    TITLE "Dawn"\n  TRACK 02 AUDIO\n    TITLE "Glass"\n')
        t = tags.fill_fallbacks(self.folder / "album.wav", EMPTY, cue)
        self.assertEqual((t["title"], t["album"], t["artist"]), ("album", "Orbits", "Ada"), "not the name of its last song")

    def test_a_song_whose_gap_is_in_the_file_before(self):
        """Its names stand above the FILE line of its own: they were given to the file before."""
        album = 'PERFORMER "Ada"\nTITLE "Orbits"\n'
        gaps = (
            'FILE "01 a.wav" WAVE\n  TRACK 01 AUDIO\n    TITLE "Dawn"\n    INDEX 01 00:00:00\n  TRACK 02 AUDIO\n    TITLE "Glass"\n    INDEX 00 03:00:00\n'
            'FILE "02 b.wav" WAVE\n    INDEX 01 00:00:00\n  TRACK 03 AUDIO\n    TITLE "Moon"\n    INDEX 00 03:00:00\n'
            'FILE "03 c.wav" WAVE\n    INDEX 01 00:00:00\n'
        )
        plain = "".join(
            f'FILE "{f}" WAVE\n  TRACK 0{n} AUDIO\n    TITLE "{t}"\n    INDEX 00 00:00:00\n    INDEX 01 00:02:00\n'
            for n, (f, t) in enumerate((("01 a.wav", "Dawn"), ("02 b.wav", "Glass"), ("03 c.wav", "Moon")), 1)
        )
        for text in (gaps, plain, plain.replace("    INDEX 00 00:00:00\n    INDEX 01 00:02:00\n", "")):
            about, per_file = self._cue(album + text)
            self.assertEqual(about, {"album_artist": "Ada", "album": "Orbits"})
            self.assertEqual({f: t["title"] for f, t in per_file.items()}, {"01 a.wav": "Dawn", "02 b.wav": "Glass", "03 c.wav": "Moon"})

    def test_a_long_run_of_accents_holds_nothing_up(self):
        """Made for it, in a tag or a sheet of a downloaded album: the whole server stood still for minutes."""
        run = "a" + "\u0301\u0316" * 300_000
        since = time.monotonic()
        t = tags.parse_probe(_probe_json({"TITLE": "Dawn", "LYRICS": run, "COMMENT": run}))
        self.assertEqual(t["title"], "Dawn")
        t = tags.parse_probe(_probe_json({k: run for k in ("TITLE", "ARTIST", "ALBUM", "ALBUM_ARTIST", "GENRE")}))
        for k in ("title", "artist", "album", "album_artist", "genre"):
            self.assertLessEqual(len(t[k]), tags.LONGEST, k)
            database.name_order(t[k])
        about, per_file = self._cue(f'TITLE "Orbits"\nREM COMMENT "{run[:400_000]}"\nFILE "a.wav" WAVE\n  TITLE "Dawn"\n')
        self.assertEqual((about["album"], per_file["a.wav"]["title"]), ("Orbits", "Dawn"))
        with contextlib.redirect_stdout(io.StringIO()) as said:
            self.assertEqual(self._cue('TITLE "Orbits"\n' + "x\n" * tags.LARGEST_CUE), ({}, {}))
        self.assertIn("too large", said.getvalue())
        self.assertLess(time.monotonic() - since, 5)

    def test_a_cue_sheet_knows_more_however_the_accents_were_kept(self):
        """The library of an earlier version has the names of files as the disk spells them."""
        folder = self.folder / unicodedata.normalize("NFD", "Été")
        kept = {**EMPTY, "title": unicodedata.normalize("NFD", "Forêt"), "album": folder.name}
        path = folder / unicodedata.normalize("NFD", "01 - Forêt.wav")
        self.assertTrue(tags.cue_knows_more(path, kept, ({"album": "Orbits"}, {})))
        self.assertTrue(tags.cue_knows_more(path, kept, ({}, {unicodedata.normalize("NFC", path.name): {"title": "Forêt, live"}})))
        self.assertFalse(tags.cue_knows_more(path, kept, ({"album": "Été"}, {})), "the same names: nothing to read again")

    def test_cue_placeholder_loses_to_file_name(self):
        """EAC writes '....' for names it cannot encode; the file name has the real one."""
        cue = self._cue(
            'PERFORMER "Ken Ishii"\nTITLE "Mix-Up, Volume 3"\nFILE "15 - .... - Riot in Lagos.wav" WAVE\n'
            '  TRACK 15 AUDIO\n    TITLE "Riot in Lagos"\n    PERFORMER "...."\n'
        )
        name = unicodedata.normalize("NFD", "15 - 坂本龍一 - Riot in Lagos.wav")  # SMB can return NFD names
        t = tags.fill_fallbacks(self.folder / name, EMPTY, cue)
        self.assertEqual((t["title"], t["artist"], t["track_no"]), ("Riot in Lagos", "坂本龍一", 15))

    def test_file_and_folder_names(self):
        t = tags.fill_fallbacks(self.folder / "03. Some Title.flac", EMPTY, ({}, {}))
        self.assertEqual((t["title"], t["track_no"], t["album"]), ("Some Title", 3, "Mix-Up, Volume 3"))

    def test_tags_win_over_fallbacks(self):
        t = dict(EMPTY, title="Real", artist="Tagged", album="Tagged Album", track_no=7)
        t = tags.fill_fallbacks(self.folder / "01 - Other - Name.flac", t, ({"album": "Cue Album"}, {}))
        self.assertEqual((t["title"], t["artist"], t["album"], t["track_no"]), ("Real", "Tagged", "Tagged Album", 7))


class AlbumFolderTest(unittest.TestCase):
    def test_disc_subfolders(self):
        self.assertEqual(album_folder("Aphex Twin - Drukqs/CD2"), ("Aphex Twin - Drukqs", 2))
        self.assertEqual(album_folder("X/Disc 1"), ("X", 1))
        self.assertEqual(album_folder("Artist - Album"), ("Artist - Album", 0))
        self.assertEqual(album_folder("CD1"), ("CD1", 0))  # a top-level folder is an album, not a disc

    def test_a_number_the_database_cannot_hold(self):
        """A recording named after its date and time, a barcode as the track number: it stopped the whole scan."""
        t = tags.parse_probe(_probe_json({"track": "12345678901234567890"}))
        self.assertEqual(t["track_no"], 0)
        t = tags.fill_fallbacks(Path("/m/A/20260101123059123456 Rain.flac"), {**EMPTY, "track_no": 0}, ({}, {}))
        self.assertEqual((t["track_no"], t["title"]), (0, "Rain"))

    def test_disc_markers_in_names(self):
        self.assertEqual(strip_disc("Live in London Disc 2"), ("Live in London", 2))
        self.assertEqual(strip_disc("Their Law (CD1)"), ("Their Law", 1))
        self.assertEqual(strip_disc("We Are Skint [Disc 1]"), ("We Are Skint", 1))
        self.assertEqual(strip_disc("Beastie Boys - Alive - CD2"), ("Beastie Boys - Alive", 2))
        self.assertEqual(strip_disc("Logical Progression, Level 1 (2 of 2)"), ("Logical Progression, Level 1", 2))
        self.assertEqual(strip_disc("Sounds Of The Universe (Disc 1"), ("Sounds Of The Universe", 1))
        # not discs: volumes are releases of their own, catalog numbers, a name that is only a marker
        self.assertEqual(strip_disc("Jazz Brakes, Volume 4"), ("Jazz Brakes, Volume 4", 0))
        self.assertEqual(strip_disc("Ninja Tune XX - Xxclusives 1 ZENCD160E"), ("Ninja Tune XX - Xxclusives 1 ZENCD160E", 0))
        self.assertEqual(strip_disc("Modeselektion Vol.01 #1"), ("Modeselektion Vol.01 #1", 0))
        self.assertEqual(strip_disc("CD2"), ("CD2", 0))

    def test_album_group(self):
        self.assertEqual(album_group("Cd collection/Beastie Boys - Alive - CD1", "Alive"), ("Cd collection", "Alive", 1, True))
        self.assertEqual(album_group("BB/Anthology", "Anthology [CD2]"), ("BB", "Anthology", 2, True))
        self.assertEqual(album_group("H/Headz Part A Disc 2/Headz Part A Disc 2", "Headz Part A Disc 2"), ("H/Headz Part A", "Headz Part A", 2, True))
        self.assertEqual(album_group("CB/Singles (Virgin)/Singles (CD2 - Virgin, 50999)", "Singles 93-03"), ("CB/Singles (Virgin)", "Singles 93-03", 2, True))
        self.assertEqual(album_group("P/Their Law (XLCD 190X)", "Their Law"), ("P/Their Law (XLCD 190X)", "Their Law", 0, False))
        self.assertEqual(album_group("Aphex Twin - Drukqs/CD2", "Drukqs"), ("Aphex Twin - Drukqs", "Drukqs", 2, False))
        self.assertEqual(album_group("Artist - Album", "Album"), ("Artist - Album", "Album", 0, False))
        self.assertEqual(
            album_group("Compilations/Ninja Tune XX - Xxclusives 1 ZENCD160E", "Xxclusives"),
            ("Compilations/Ninja Tune XX - Xxclusives 1 ZENCD160E", "Xxclusives", 0, False),
        )


class CueFaultsTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.folder = Path(tmp.name)

    def test_a_file_that_says_nothing_has_empty_fields(self):
        for data in ({}, {"format": None, "streams": None}, {"streams": [{"codec_type": "video"}]}):
            got = tags.parse_probe(data)
            self.assertEqual((got["codec"], got["has_art"], got["title"], got["bits"]), ("", False, "", 0), data)

    def test_a_picture_is_a_cover_only_when_it_is_attached(self):
        def art(*streams):
            return tags.parse_probe({"streams": list(streams)})["has_art"]

        self.assertFalse(art({"codec_type": "video", "disposition": None}, {"codec_type": "video", "disposition": {"attached_pic": 0}}))
        self.assertFalse(art({"codec_type": "audio", "disposition": {"attached_pic": 1}}))
        self.assertTrue(art({"codec_type": "audio"}, {"codec_type": "video", "disposition": {"attached_pic": 1}}))

    def test_the_other_names_of_a_tag(self):
        for name, field, want in (
            ("album_artist", "album_artist", "7"), ("albumartist", "album_artist", "7"), ("album artist", "album_artist", "7"),
            ("disc", "disc_no", 7), ("discnumber", "disc_no", 7), ("tpa", "disc_no", 7),
        ):  # fmt: skip
            self.assertEqual(tags.parse_probe({"format": {"tags": {name: "7"}}})[field], want, name)

    def test_a_folder_called_like_a_sheet_is_none_and_a_track_line_before_any_file_says_nothing(self):
        (self.folder / "dir.cue").mkdir()
        (self.folder / "a.cue").write_text('TRACK 01 AUDIO\nTITLE "A"\nFILE "01.wav" WAVE\n')
        self.assertEqual(tags.read_cue(self.folder), ({"album": "A"}, {}))

    def test_the_sheet_fills_only_what_is_missing_and_no_name_that_is_none(self):
        empty = {"title": "", "artist": "", "album": "", "album_artist": "", "track_no": 0, "year": 0}
        path = self.folder / "Bo - Tides" / "07.flac"
        dots = ({"album_artist": "...."}, {"07.flac": {"title": "???", "artist": ". ."}})
        got = tags.fill_fallbacks(path, empty, dots)
        self.assertEqual((got["title"], got["artist"], got["album_artist"]), ("07", "", ""))
        has = {**empty, "title": "T", "artist": "R", "album_artist": "AA", "track_no": 3}
        cue = ({"album_artist": "X"}, {"07.flac": {"title": "Y", "artist": "Z"}})
        got = tags.fill_fallbacks(path, has, cue)
        self.assertEqual((got["title"], got["artist"], got["album_artist"], got["track_no"]), ("T", "R", "AA", 3))
        got = tags.fill_fallbacks(self.folder / "x" / "09 - Bo - Reef.flac", has, ({}, {}))
        self.assertEqual((got["title"], got["artist"], got["track_no"]), ("T", "R", 3), "nor does the file's name")
        self.assertEqual(tags.fill_fallbacks(self.folder / "x" / "09 Reef.flac", has, ({}, {}))["track_no"], 3)

    def test_a_duration_that_is_no_number_is_none(self):
        self.assertEqual(tags.parse_probe({"format": {"duration": "N/A"}})["duration"], 0.0)

    def test_a_sheet_that_cannot_be_read_is_named(self):
        (self.folder / "a.cue").write_text('TITLE "A"')
        unread = []
        with mock.patch.object(Path, "read_bytes", side_effect=PermissionError):
            self.assertEqual(tags.read_cue(self.folder, unread), ({}, {}))
            self.assertEqual(unread, ["a.cue"])
            self.assertEqual(tags.read_cue(self.folder), ({}, {}))

    def test_a_sheet_in_an_old_encoding_is_read(self):
        (self.folder / "a.cue").write_bytes('TITLE "Caf\u00e9"\nFILE "01.wav" WAVE\n  TITLE "D\u00e9j\u00e0"\n'.encode("latin-1"))
        album, files = tags.read_cue(self.folder)
        self.assertEqual((album, files), ({"album": "Caf\u00e9"}, {"01.wav": {"title": "D\u00e9j\u00e0"}}))


if __name__ == "__main__":
    unittest.main()
