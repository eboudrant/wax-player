"""data/settings.json is never lost: a damaged or unreadable file, the copy beside it, a save that is cut."""

import json
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from server import renderers


class SettingsFileTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.file = Path(tmp.name) / "settings.json"
        for p in (
            mock.patch.object(renderers, "SETTINGS_FILE", self.file),
            mock.patch.dict(renderers._known, file=None, text=""),
            mock.patch.object(renderers, "_later", 0.0),
            mock.patch("builtins.print"),
        ):
            p.start()
            self.addCleanup(p.stop)
        renderers.save_settings(music_dirs=[{"name": "", "path": "/music"}], max_volume={"uuid:a": 40}, queue_mode="shared")

    def restart(self):
        renderers._known.update(file=None, text="")

    def aside(self):
        return [p.name for p in self.file.parent.glob("settings.json.damaged-*")]

    def test_a_damaged_file_is_set_aside_and_the_last_good_one_used(self):
        for restart in (False, True):
            for bad in (self.file.read_text()[:-15], "", "[]"):
                with self.subTest(restart=restart, bad=bad[:10]):
                    for name in self.aside():
                        (self.file.parent / name).unlink()
                    self.file.write_text(bad)
                    if restart:
                        self.restart()
                    self.assertEqual(renderers.max_volume("uuid:a"), 40, "the volume limit holds")
                    self.assertEqual(len(self.aside()), 1)
                    self.assertEqual((self.file.parent / self.aside()[0]).read_text(), bad, "kept as it was")
                    self.assertEqual(json.loads(self.file.read_text())["queue_mode"], "shared", "put right on the disk")

    def test_a_save_over_a_damaged_file_loses_nothing(self):
        self.file.write_text(self.file.read_text()[:-15])
        renderers.save_settings(theme="pixel")
        self.assertEqual(set(json.loads(self.file.read_text())), {"music_dirs", "max_volume", "queue_mode", "theme"})

    def test_damaged_without_a_copy(self):
        self.file.write_text("{")
        (self.file.parent / "settings.json.bak").unlink()
        self.restart()
        self.assertEqual(renderers.load_settings(), {})
        self.assertEqual(len(self.aside()), 1, "still there for the owner")
        renderers.save_settings(theme="pixel")
        self.assertEqual(json.loads(self.file.read_text()), {"theme": "pixel"})

    def test_a_file_that_cannot_be_read_is_not_written_over(self):
        before = self.file.read_text()
        (self.file.parent / "settings.json.bak").unlink()
        self.restart()
        with mock.patch.object(Path, "read_text", side_effect=PermissionError("no")):
            self.assertEqual(renderers.load_settings(), {})
            with self.assertRaises(OSError):
                renderers.save_settings(theme="pixel")
        self.assertEqual(self.file.read_text(), before)
        renderers.load_settings()  # read once: known from here on
        with mock.patch.object(Path, "read_text", side_effect=PermissionError("no")):
            self.assertEqual(renderers.max_volume("uuid:a"), 40)

    def test_a_removed_file_starts_afresh(self):
        self.file.unlink()
        self.assertEqual(renderers.load_settings(), {}, "removed on purpose: the copy does not bring it back")

    def test_a_save_that_fails_leaves_the_file(self):
        before = self.file.read_text()
        with mock.patch.object(renderers.os, "fsync", side_effect=OSError("disk full")), self.assertRaises(OSError):
            renderers.save_settings(theme="pixel")
        self.assertEqual(self.file.read_text(), before)
        self.assertNotIn("theme", renderers.load_settings())

    def test_the_first_start_makes_the_copy(self):
        copy = self.file.parent / "settings.json.bak"
        copy.unlink()
        self.restart()
        renderers.keep_settings_copy()
        self.assertEqual(copy.read_text(), self.file.read_text())

    def test_a_damaged_file_and_a_full_disk(self):
        self.file.write_text("{ broken")
        with mock.patch.object(renderers.os, "fsync", side_effect=OSError(28, "No space left on device")):
            for _ in range(20):
                self.assertEqual(renderers.max_volume("uuid:a"), 40)
            with self.assertRaises(OSError):
                renderers.save_settings(theme="wax")  # not over the damaged one
            self.assertEqual(self.file.read_text(), "{ broken")
            self.assertEqual(sum("yet" in str(c) for c in print.call_args_list), 2, "said once and at the save, not at each look")
        self.assertEqual(self.aside(), [])
        self.restart()
        renderers.save_settings(theme="pixel")  # there is room again
        self.assertEqual(set(json.loads(self.file.read_text())), {"music_dirs", "max_volume", "queue_mode", "theme"})


if __name__ == "__main__":
    unittest.main()
