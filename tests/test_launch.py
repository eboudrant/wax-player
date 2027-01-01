"""What the server tells the launcher and reads from it (server/launch.py), without a launcher: a pipe, a folder and a fake openssl."""

import os
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from server import config, launch


class Base(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        env = mock.patch.dict(os.environ)
        env.start()
        self.addCleanup(env.stop)
        for name in ("WAX_LAUNCHER_FD", "WAX_LAUNCHER_STATE", "WAX_LAUNCHER_OFF", "WAX_LAUNCHER_RUNTIME"):
            os.environ.pop(name, None)
        keys = mock.patch.object(launch, "KEYS", self.root)
        keys.start()
        self.addCleanup(keys.stop)


class PipeTest(Base):
    def test_without_a_launcher_nothing_is_said(self):
        for value in (None, "", "-1", "one"):
            if value is not None:
                os.environ["WAX_LAUNCHER_FD"] = value
            # not launch.os.write alone: that is everybody's os.write
            with mock.patch.object(launch, "os", mock.Mock(environ=os.environ)) as fake:
                self.assertEqual((launch.present(), launch.tell("ready 1"), launch.ready()), (False, False, False), value)
            fake.write.assert_not_called()

    def test_a_line_goes_down_the_pipe(self):
        read, write = os.pipe()
        self.addCleanup(os.close, read)
        self.addCleanup(os.close, write)
        os.environ["WAX_LAUNCHER_FD"] = str(write)
        with mock.patch.object(config, "HTTP_PORT", 8799):
            self.assertTrue(launch.present())
            self.assertTrue(launch.ready())
        self.assertEqual(os.read(read, 100), b"ready 8799\n")

    def test_a_launcher_that_went_away(self):
        os.environ["WAX_LAUNCHER_FD"] = "7"
        with mock.patch.object(launch, "os", mock.Mock(environ=os.environ, write=mock.Mock(side_effect=BrokenPipeError()))):
            self.assertFalse(launch.tell("back 1.0.0"))


class ImageTest(Base):
    def test_why_it_cannot_update_and_what_the_image_offers(self):
        self.assertEqual((launch.off(), launch.runtime()), ("", 0))
        os.environ.update(WAX_LAUNCHER_OFF="no_key", WAX_LAUNCHER_RUNTIME="3")
        self.assertEqual((launch.off(), launch.runtime()), ("no_key", 3))
        os.environ["WAX_LAUNCHER_RUNTIME"] = "3; rm"
        self.assertEqual(launch.runtime(), 0)

    def test_which_fix_the_image_has(self):
        self.assertEqual(launch.fix(), 0, "no file")
        for text, want in (('{"fix": 2}', 2), ('{"fix": -1}', 0), ('{"fix": "2"}', 0), ('{"fix": true}', 0), ("{}", 0), ("[1]", 0), ("no", 0)):
            (self.root / "runtime.json").write_text(text)
            self.assertEqual(launch.fix(), want, text)

    def test_the_answers_of_the_launcher(self):
        state = self.root / "state.json"
        os.environ["WAX_LAUNCHER_STATE"] = str(state)
        state.write_text('{"current": "1.0.0"}')
        self.assertEqual(launch.state(), {}, "no launcher: a file that somebody left says nothing")
        os.environ["WAX_LAUNCHER_FD"] = "7"
        self.assertEqual(launch.state(), {"current": "1.0.0"})
        for text in ("[1]", "half {", ""):
            state.write_text(text)
            self.assertEqual(launch.state(), {}, text)
        state.unlink()
        self.assertEqual(launch.state(), {})
        del os.environ["WAX_LAUNCHER_STATE"]
        self.assertEqual(launch.state(), {})


class SignedTest(Base):
    def keys(self, *names):
        for name in names:
            (self.root / name).write_text("key")

    def openssl(self, *codes):
        return mock.patch.object(launch.subprocess, "run", side_effect=[subprocess.CompletedProcess([], c) if isinstance(c, int) else c for c in codes])

    def test_never_without_a_key_or_a_signature(self):
        with self.openssl(0) as run:
            self.assertFalse(launch.signed(b"{}", b"sig"))
            self.keys("release-key.pub")
            self.assertFalse(launch.signed(b"{}", b""))
        run.assert_not_called()

    def test_one_of_the_keys_is_enough_and_openssl_gets_what_was_signed(self):
        self.keys("release-key.pub", "release-key2.pub")
        seen = []

        def run(command, **_):
            sig, data = command[-2], command[-1]
            seen.append((Path(command[4]).name, Path(sig).read_bytes(), Path(data).read_bytes()))
            return subprocess.CompletedProcess(command, 0 if "key2" in command[4] else 1)

        with mock.patch.object(launch.subprocess, "run", side_effect=run):
            self.assertTrue(launch.signed(b"{release}", b"sig"))
        self.assertEqual(seen, [("release-key.pub", b"sig", b"{release}"), ("release-key2.pub", b"sig", b"{release}")])

    def test_not_signed_when_openssl_says_no_or_cannot_be_asked(self):
        self.keys("release-key.pub", "release-key2.pub")
        for answers in ((1, 1), (OSError("no openssl"), 0), (subprocess.TimeoutExpired("openssl", 30), 0)):
            with self.subTest(answers=answers), self.openssl(*answers):
                self.assertFalse(launch.signed(b"{}", b"sig"))


if __name__ == "__main__":
    unittest.main()
