"""Which picture of a folder is an album's cover, and which file of art/ a request may have (server/art.py)."""

import tempfile
import unittest
from pathlib import Path
from unittest import mock

from server import art, config, libraries, media


class Base(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        p = mock.patch.object(config, "ART_DIR", self.root)
        p.start()
        self.addCleanup(p.stop)

    def make(self, *names, size=1):
        for name in names:
            (self.root / name).write_bytes(b"x" * size)


class FolderImageTest(Base):
    def test_the_usual_names_first_then_the_largest(self):
        self.assertIsNone(art.find_folder_image(self.root))
        self.make("notes.txt", "._cover.jpg", ".hidden.png")
        self.assertIsNone(art.find_folder_image(self.root), "no picture that anybody sees")
        self.make("a.jpg", size=5)
        self.make("b.jpg", size=50)
        self.assertEqual(art.find_folder_image(self.root).name, "b.jpg")
        self.make("Front.JPG", "Folder.png")
        self.assertEqual(art.find_folder_image(self.root).name, "Folder.png")

    def test_a_folder_or_a_picture_that_went(self):
        self.assertIsNone(art.find_folder_image(self.root / "gone"))
        self.make("a.jpg", size=5)
        self.make("b.jpg", size=50)
        real = Path.stat

        def stat(p, **kw):
            if p.name == "b.jpg":
                raise OSError("gone")
            return real(p, **kw)

        with mock.patch.object(Path, "stat", stat):
            self.assertEqual(art.find_folder_image(self.root).name, "a.jpg")

    def test_a_name_that_is_no_text_is_passed_over(self):
        self.make("a.jpg")
        with mock.patch.object(libraries, "readable", return_value=False):
            self.assertIsNone(art.find_folder_image(self.root))


class ServedTest(Base):
    def test_only_a_picture_of_ours_by_its_own_name(self):
        digest = "0123456789abcdef"
        size = config.ART_SIZES[0]
        self.make(f"{digest}-{size}.jpg", "secret-1.jpg", f"{digest}-7.jpg")
        self.assertEqual(art.art_path(f"{digest}-{size}.jpg"), self.root / f"{digest}-{size}.jpg")
        for name in (
            f"{digest}-{size}",
            f"{digest}-{size}.png",
            f"{digest}-7.jpg",
            f"{digest[:-1]}-{size}.jpg",
            f"{digest[:-1]}/-{size}.jpg",
            f"../{digest[3:]}-{size}.jpg",
            f"{digest}-x.jpg",
            f"{'f' * 16}-{size}.jpg",
        ):
            self.assertIsNone(art.art_path(name), name)


class ThumbnailTest(Base):
    def test_every_size_once_and_none_of_a_file_without_a_picture(self):
        biggest = max(config.ART_SIZES)
        with mock.patch.object(media, "jpeg", return_value=None):
            self.assertEqual(art.make_thumbnails(Path("a")), "")
        self.assertEqual(list(self.root.iterdir()), [])
        with mock.patch.object(media, "jpeg", side_effect=lambda src, size, *_: b"%d" % size) as jpeg:
            digest = art.make_thumbnails(Path("a"))
            self.assertEqual(
                sorted((p.name, p.read_bytes()) for p in self.root.iterdir()),
                sorted((f"{digest}-{s}.jpg", b"%d" % s) for s in config.ART_SIZES),
            )
            jpeg.reset_mock()
            art.make_thumbnails(Path("a"))
            self.assertEqual(jpeg.call_count, 1, "what is there is not made again")
        for p in self.root.iterdir():
            p.unlink()
        with mock.patch.object(media, "jpeg", side_effect=lambda src, size, *_: b"big" if size == biggest else None):
            digest = art.make_thumbnails(Path("a"))
        self.assertEqual([p.name for p in self.root.iterdir()], [f"{digest}-{biggest}.jpg"], "a size that fails leaves no empty file")


if __name__ == "__main__":
    unittest.main()
