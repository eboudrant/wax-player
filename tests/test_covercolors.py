"""One colour for each cover (server/covercolors.py)."""

import shutil
import sqlite3
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from server import config, covercolors, database

FFMPEG = shutil.which("ffmpeg")


def pixels(*parts) -> bytes:
    """A hundred pixels: ((r, g, b), how many), ..."""
    out = b"".join(bytes(rgb) * n for rgb, n in parts)
    assert len(out) == 300
    return out


def channels(color: str) -> tuple[int, ...]:
    return tuple(int(color[i : i + 2], 16) for i in (1, 3, 5))


class ColorTest(unittest.TestCase):
    def test_one_colour_is_that_colour(self):
        for rgb in ((30, 60, 160), (200, 120, 40), (40, 110, 70)):
            for got, wanted in zip(channels(covercolors.of_pixels(pixels((rgb, 100)))), rgb, strict=True):
                self.assertAlmostEqual(got, wanted, delta=1)

    def test_no_colour(self):
        self.assertEqual(covercolors.of_pixels(b""), "")
        self.assertEqual(covercolors.of_pixels(pixels(((0, 0, 0), 40), ((128, 128, 128), 30), ((255, 255, 255), 30))), "", "black and white")
        self.assertEqual(covercolors.of_pixels(pixels(((14, 4, 4), 100))), "", "nearly black")
        self.assertEqual(covercolors.of_pixels(pixels(((128, 128, 128), 97), ((220, 20, 20), 3))), "", "a small sticker on it")

    def test_the_hue_of_the_most_and_the_grey_does_not_count(self):
        r, _, b = channels(covercolors.of_pixels(pixels(((240, 240, 240), 60), ((30, 60, 160), 30), ((200, 40, 40), 10))))
        self.assertGreater(b, r)

    def test_many_hues_give_a_paler_one(self):
        def spread(color):
            return max(channels(color)) - min(channels(color))

        many = covercolors.of_pixels(pixels(((200, 40, 40), 25), ((40, 160, 40), 25), ((40, 60, 200), 25), ((200, 180, 40), 25)))
        self.assertLess(spread(many), spread(covercolors.of_pixels(pixels(((40, 60, 200), 100)))))


class KeptTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        root = Path(self.tmp.name)
        for patch in (mock.patch.object(config, "ART_DIR", root), mock.patch.object(covercolors, "_tried", {})):
            patch.start()
            self.addCleanup(patch.stop)
        database.connect(root / "library.db", root / "user.db")
        c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder, art_hash) VALUES (1, 'A\x1fa', 'Album', 'Artist', 'A', 'abc')")
        c.commit()

    def test_found_once_and_said_with_the_album(self):
        self.assertIsNone(database.album_head(1)["cover_color"], "not looked for yet")
        self.assertIsNone(database.list_albums()[0]["cover_color"])
        with mock.patch.object(covercolors, "_pixels", return_value=pixels(((30, 60, 160), 100))):
            color = covercolors.find("abc")
        self.assertRegex(color, "^#[0-9a-f]{6}$")
        self.assertEqual(database.album_head(1)["cover_color"], color)
        self.assertEqual(database.list_albums()[0]["cover_color"], color)
        self.assertEqual(database.get_album(1)["cover_color"], color)

    def test_a_cover_without_colour_is_not_looked_for_again(self):
        with mock.patch.object(covercolors, "_pixels", return_value=pixels(((90, 90, 90), 100))):
            self.assertEqual(covercolors.find("abc"), "")
        self.assertEqual(database.album_head(1)["cover_color"], "")
        self.assertEqual(database.get_album(1)["cover_color"], "", "known: it has none")

    def at_once(self):
        """The work is done where it is asked for, not in a thread."""
        thread = mock.patch.object(covercolors.threading, "Thread", side_effect=lambda target, **_: mock.Mock(start=target))
        thread.start()
        self.addCleanup(thread.stop)

    def test_a_picture_that_cannot_be_read_keeps_nothing_and_is_tried_again_later(self):
        self.at_once()
        with mock.patch.object(covercolors, "_pixels", return_value=b"") as read:
            for _ in range(3):
                covercolors.soon("abc")
            covercolors.soon("")
            self.assertEqual(read.call_count, 1)
            self.assertIsNone(database.album_head(1)["cover_color"])
            covercolors._tried["abc"] -= covercolors.AGAIN
            covercolors.soon("abc")
            self.assertEqual(read.call_count, 2)

    def test_one_after_the_other_and_a_failure_does_not_stop_the_next(self):
        started = []
        with mock.patch.object(covercolors.threading, "Thread", side_effect=lambda target, **_: mock.Mock(start=lambda: started.append(target))):
            for digest in ("a", "b", "c"):
                covercolors.soon(digest)
        self.assertEqual(len(started), 1, "one thread")
        with mock.patch.object(covercolors, "find", side_effect=[sqlite3.OperationalError("full"), "", ""]) as find, self.assertLogs("wax.covercolors"):
            started[0]()
        self.assertEqual([c.args[0] for c in find.call_args_list], ["a", "b", "c"])
        self.assertFalse(covercolors._working)

    @unittest.skipUnless(FFMPEG, "needs ffmpeg")
    def test_a_real_picture(self):
        picture = config.ART_DIR / "abc-300.jpg"
        subprocess.run([FFMPEG, "-v", "error", "-f", "lavfi", "-i", "color=0x1e3ca0:s=300x300", "-frames:v", "1", str(picture)], check=True)
        r, g, b = channels(covercolors.find("abc"))
        self.assertTrue(b > 130 and r < 60 and g < 90, (r, g, b))
        self.assertEqual(covercolors.find("missing"), "")


if __name__ == "__main__":
    unittest.main()
