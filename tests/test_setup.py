"""First-run setup: when the wizard shows, the first folder replacing a missing MUSIC_DIR, the online choice, the CLI."""

import importlib.util
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from server import config, database, libraries, renderers, scanner, setup

FFMPEG = shutil.which("ffmpeg")
ROOT = Path(__file__).resolve().parent.parent


def load_cli():
    spec = importlib.util.spec_from_file_location("wax_cli", ROOT / "server.py")
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


class SetupTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        root = Path(self.tmp.name)
        self.music = root / "My Music"
        self.music.mkdir()
        self.saved = (config.MUSIC_DIR, config.MUSIC_DIR_DISPLAY, config.ART_DIR, config.METADATA_ONLINE, renderers.SETTINGS_FILE)
        config.MUSIC_DIR = root / "missing-default"  # like /music outside Docker
        config.MUSIC_DIR_DISPLAY = str(config.MUSIC_DIR)
        config.ART_DIR = root / "art"
        config.ART_DIR.mkdir()
        renderers.SETTINGS_FILE = root / "settings.json"
        database.connect(root / "library.db", root / "user.db")
        self.env = mock.patch.dict(os.environ)
        self.env.start()
        os.environ.pop("METADATA_ONLINE", None)
        self.scan = mock.patch.object(scanner, "request_scan")
        self.scan.start()

    def tearDown(self):
        self.scan.stop()
        self.env.stop()
        config.MUSIC_DIR, config.MUSIC_DIR_DISPLAY, config.ART_DIR, config.METADATA_ONLINE, renderers.SETTINGS_FILE = self.saved
        self.tmp.cleanup()

    def test_1_new_install_needs_setup_and_the_first_folder_becomes_primary(self):
        self.assertTrue(setup.needed())
        root = libraries.add(str(self.music))
        self.assertEqual(root.name, "", "the first folder replaces the missing default as the primary folder")
        self.assertEqual([r.path for r in libraries.roots()], [self.music.resolve()])
        other = Path(self.tmp.name) / "Other"
        other.mkdir()
        self.assertEqual(libraries.add(str(other)).name, "other", "later folders get a name")

    def test_2_finish_saves_the_choice_and_ends_the_wizard(self):
        config.METADATA_ONLINE = True
        state = setup.finish(metadata_online=False)
        self.assertFalse(state["needed"])
        self.assertFalse(config.METADATA_ONLINE)
        saved = renderers.load_settings()
        self.assertTrue(saved["setup_done"])
        self.assertFalse(saved["metadata_online"])
        scanner.request_scan.assert_called_once()
        config.METADATA_ONLINE = True
        setup.apply_saved()  # next start
        self.assertFalse(config.METADATA_ONLINE)

    def test_3_the_environment_wins_over_the_wizard(self):
        os.environ["METADATA_ONLINE"] = "1"
        config.METADATA_ONLINE = True
        state = setup.finish(metadata_online=False)
        self.assertTrue(config.METADATA_ONLINE)
        self.assertTrue(state["metadata_online_locked"])
        self.assertNotIn("metadata_online", renderers.load_settings())

    @unittest.skipIf(FFMPEG is None, "ffmpeg needed to make test files")
    def test_4_existing_library_never_sees_the_wizard_and_keeps_an_unmounted_share(self):
        config.MUSIC_DIR = self.music
        tone = [FFMPEG, "-v", "error", "-y", "-f", "lavfi", "-i", "sine=duration=2", "-metadata", "album=A"]
        subprocess.run([*tone, str(self.music / "01.flac")], check=True)
        scanner.scan(self.music)
        self.assertFalse(setup.needed(), "a library with tracks is already set up")
        config.MUSIC_DIR = Path(self.tmp.name) / "unmounted"  # the share is not mounted right now, its tracks are kept
        other = Path(self.tmp.name) / "Other"
        other.mkdir()
        self.assertEqual(libraries.add(str(other)).name, "other", "an unmounted share with tracks stays the primary folder")


class CliTest(unittest.TestCase):
    def test_options_become_environment_variables(self):
        cli = load_cli()
        with mock.patch.dict(os.environ, clear=False):
            cli.apply_args(cli.parse_args(["--music", "~/Music", "--data", "rel/data", "--port", "9000", "--offline"]))
            self.assertEqual(os.environ["MUSIC_DIR"], os.path.expanduser("~/Music"))
            self.assertEqual(os.environ["DATA_DIR"], os.path.abspath("rel/data"))
            self.assertEqual(os.environ["HTTP_PORT"], "9000")
            self.assertEqual(os.environ["METADATA_ONLINE"], "0")

    def test_version(self):
        env = {**os.environ, "DATA_DIR": str(Path(tempfile.gettempdir()) / "wax-cli-test")}
        out = subprocess.run([sys.executable, str(ROOT / "server.py"), "--version"], capture_output=True, text=True, cwd=ROOT, env=env, check=True)
        self.assertTrue(out.stdout.startswith("wax-player "))


class ChoiceTest(unittest.TestCase):
    """The wizard's choice about the internet, and the environment that says otherwise."""

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        for target, name, value in ((renderers, "SETTINGS_FILE", Path(tmp.name) / "settings.json"), (config, "METADATA_ONLINE", True)):
            p = mock.patch.object(target, name, value)
            p.start()
            self.addCleanup(p.stop)
        p = mock.patch.dict(os.environ)
        p.start()
        self.addCleanup(p.stop)
        os.environ.pop("METADATA_ONLINE", None)

    def test_the_saved_choice_counts_unless_the_environment_says(self):
        renderers.save_settings(metadata_online="no")
        setup.apply_saved()
        self.assertTrue(config.METADATA_ONLINE)
        renderers.save_settings(metadata_online=False)
        os.environ["METADATA_ONLINE"] = "1"
        setup.apply_saved()
        self.assertTrue(config.METADATA_ONLINE)
        del os.environ["METADATA_ONLINE"]
        setup.apply_saved()
        self.assertFalse(config.METADATA_ONLINE)

    def test_the_wizard_cannot_change_what_the_environment_says(self):
        os.environ["METADATA_ONLINE"] = "1"
        with mock.patch.object(scanner, "request_scan"), mock.patch.object(setup, "metadata"), mock.patch.object(setup, "state", return_value={}):
            setup.finish(False)
        self.assertTrue(config.METADATA_ONLINE)
        self.assertEqual(renderers.load_settings(), {"setup_done": True})


if __name__ == "__main__":
    unittest.main()
