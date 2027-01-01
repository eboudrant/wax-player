"""What the server reads from the environment and data/.env: switches, ports, and what counts when both say something."""

import importlib.util
import os
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from server import config, datafolder


class ConfigTest(unittest.TestCase):
    def read(self, env_file="", **env):
        """server/config.py read once more, as at a start, under another name."""
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        (Path(tmp.name) / ".env").write_text(env_file)
        spec = importlib.util.spec_from_file_location("config_again", config.__file__)
        module = importlib.util.module_from_spec(spec)
        with mock.patch.dict(os.environ, env, clear=True), mock.patch.object(datafolder, "place", lambda: Path(tmp.name)):
            spec.loader.exec_module(module)
            module.environment = dict(os.environ)
            module.forget_env_file()
            module.environment_after = dict(os.environ)
        return module

    def test_without_anything_said(self):
        c = self.read()
        self.assertEqual((c.MUSIC_DIR, c.MUSIC_DIR_DISPLAY, c.VERSION, c.HTTP_PORT), (Path("/music"), str(Path("/music")), "dev", 8780))
        self.assertEqual((c.OUTSIDE_ASKED, c.OUTSIDE_NEVER, c.OUTSIDE_PORT), (False, False, 8782))
        self.assertEqual((c.METADATA_ONLINE, c.BONJOUR, c.WAVEFORM, c.DLNA_TIME_SEEK, c.STYLE_SCRIPT, c.DEBUG_MEDIA), (True, True, True, True, False, False))
        self.assertEqual(c.BACKUP_DIR, c.DATA_DIR / "backups")

    def test_the_port_for_outside_opens_only_on_a_yes_and_a_no_keeps_it_shut(self):
        for word, asked, never in (
            ("1", True, False),
            (" Yes ", True, False),
            ("on", True, False),
            ("0", False, True),
            ("maybe", False, True),
            ("", False, False),
        ):
            c = self.read(OUTSIDE=word)
            self.assertEqual((c.OUTSIDE_ASKED, c.OUTSIDE_NEVER), (asked, never), word)

    def test_a_port_for_outside_that_is_no_port_is_not_believed(self):
        for word, port in (("9000", 9000), ("0", 8782), ("65536", 8782), ("99999999999999", 8782), ("-1", 8782), ("no", 8782), (" 65535 ", 65535)):
            self.assertEqual(self.read(OUTSIDE_PORT=word).OUTSIDE_PORT, port, word)

    def test_the_switches(self):
        off = self.read(METADATA_ONLINE="No", BONJOUR="off", WAVEFORM="0", DLNA_TIME_SEEK="false", STYLE_SCRIPT="true", DEBUG_MEDIA="1")
        self.assertEqual((off.METADATA_ONLINE, off.BONJOUR, off.WAVEFORM, off.DLNA_TIME_SEEK), (False, False, False, False))
        self.assertEqual((off.STYLE_SCRIPT, off.DEBUG_MEDIA), (True, True))

    def test_the_file_gives_what_the_environment_does_not(self):
        c = self.read("# a note\n\nnot a setting\nMUSIC_DIR = \"/from/file\"\nBACKUP_DIR='/copies'\nWAX_VERSION=9\n", WAX_VERSION="1.2.3")
        self.assertEqual((c.MUSIC_DIR, c.BACKUP_DIR, c.VERSION), (Path("/from/file"), Path("/copies"), "1.2.3"))
        self.assertEqual(c.environment["MUSIC_DIR"], "/from/file")
        self.assertEqual(c.environment_after, {"WAX_VERSION": "1.2.3"}, "a restart reads the file anew")

    def test_what_is_said_counts_over_what_would_be_found(self):
        c = self.read(MUSIC_DIR="/music", MUSIC_DIR_DISPLAY="/volume1/music", FFPROBE="/a/ffprobe", FFMPEG="/a/ffmpeg", HTTP_PORT="9000")
        self.assertEqual((c.MUSIC_DIR_DISPLAY, c.FFPROBE, c.FFMPEG, c.HTTP_PORT), ("/volume1/music", "/a/ffprobe", "/a/ffmpeg", 9000))
        for found, want in (("/usr/bin/x", ("/usr/bin/x", "/usr/bin/x")), (None, ("ffprobe", "ffmpeg"))):
            with mock.patch("shutil.which", return_value=found):
                c = self.read()
            self.assertEqual((c.FFPROBE, c.FFMPEG), want)

    def test_without_a_file(self):
        with mock.patch.dict(os.environ, {}, clear=True):
            config._load_env_file(Path("/nonexistent/.env"))
            self.assertEqual(dict(os.environ), {})


if __name__ == "__main__":
    unittest.main()
