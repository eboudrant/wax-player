"""The Kotlin server's programs in a release (tools/make_release.py --programs, server-kotlin/starter/make.py): only the very ones that the commit names."""

import contextlib
import hashlib
import io
import lzma
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))

from launcher import launcher  # noqa: E402
from tools import make_release  # noqa: E402

APP = {
    "server.py": b"the Python server", "server/player.py": b"x", "server/upnp/ssdp.py": b"x", "server/devices.json": b"{}",
    "server/releases/9.9.9.md": b"- new", "static/index.html": b"<html>", "static/js/app.js": b"1",
}  # fmt: skip
NOTICES = b"a licence\n" * 6000


def program(machine: str) -> bytes:
    return b"\x7fELF" + machine.encode() + b"\0GLIBC_2.2.5\0GLIBC_2.17\0" + hashlib.sha256(machine.encode()).digest() * 500


class ProgramsTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.built = self.root / "built"
        for m in ("amd64", "arm64"):
            (self.built / m).mkdir(parents=True)
            (self.built / m / "server").write_bytes(program(m))
        (self.built / "THIRD-PARTY.txt").write_bytes(NOTICES)
        self.names = {"amd64/server": program("amd64"), "arm64/server": program("arm64"), "THIRD-PARTY.txt": NOTICES}
        (self.built / "sums.txt").write_bytes(self.sums())
        quiet = contextlib.redirect_stdout(io.StringIO())
        quiet.__enter__()
        self.addCleanup(quiet.__exit__, None, None, None)

    def sums(self, **other) -> bytes:
        return ("# for people\n" + "".join(f"{hashlib.sha256(b).hexdigest()}  {n}\n" for n, b in (self.names | other).items())).encode()

    def packed(self, approved=None) -> dict[str, bytes]:
        return make_release.with_programs(APP, self.built, approved=self.sums() if approved is None else approved, notes=b"thanks")

    def refused(self, words, approved=None):
        with self.assertRaises(SystemExit) as e:
            self.packed(approved)
        self.assertIn(words, str(e.exception))

    def test_the_programs_take_the_place_of_python(self):
        files = self.packed()
        self.assertEqual(
            sorted(files),
            ["server.py", "server/devices.json", "server/program/linux-amd64.xz", "server/program/linux-arm64.xz", "server/releases/9.9.9.md",
             "static/CREDITS.md", "static/THIRD-PARTY.txt", "static/index.html", "static/js/app.js"],
        )  # fmt: skip
        self.assertEqual(lzma.decompress(files["server/program/linux-arm64.xz"]), program("arm64"))
        said = {}
        exec(compile(files["server.py"].split(b"HERE =")[0], "server.py", "exec"), said)  # noqa: S102 - its first lines, which we just made
        self.assertEqual(said["PROGRAMS"]["amd64"], ("linux-amd64.xz", len(program("amd64")), hashlib.sha256(program("amd64")).hexdigest(), (2, 17)))
        self.assertEqual(files, self.packed(), "the same programs give the same bytes")

    def test_only_what_the_commit_names(self):
        self.refused("does not name both programs", b"# nothing yet\n")
        self.refused("amd64: not the program", self.sums(**{"amd64/server": b"another"}))
        self.refused("not the one that programs.txt names", self.sums(**{"THIRD-PARTY.txt": b"another"}))
        self.refused("a line that is none", self.sums() + b"abc amd64/server\n")
        self.refused("one file twice", self.sums() + self.sums())

    def test_what_the_build_gives_has_to_be_whole(self):
        (self.built / "arm64/server").write_bytes(program("arm64") + b"\0")
        self.refused("arm64: not the program")
        (self.built / "arm64/server").write_bytes(program("arm64"))
        (self.built / "sums.txt").write_bytes(self.sums(**{"arm64/server": b"another"}))
        self.refused("arm64: not the program")
        (self.built / "sums.txt").write_bytes(self.sums())
        (self.built / "arm64/server").unlink()
        with self.assertRaises(FileNotFoundError):
            self.packed()

    def test_no_release_has_a_program_yet(self):
        with self.assertRaises(SystemExit):
            make_release.with_programs(APP, self.built, approved=(make_release.STARTER / "programs.txt").read_bytes(), notes=b"thanks")

    def test_from_one_server_to_the_other_only_as_a_large_change(self):
        python, kotlin = {"files": {"server.py": ""}}, {"files": {"server.py": "", "server/program/linux-amd64.xz": ""}}
        for before, programs in ((python, True), (kotlin, False)):
            for kind in ("normal", "urgent"):
                with self.assertRaises(SystemExit):
                    make_release.check_server(before, programs, kind)
            make_release.check_server(before, programs, "manual")
        make_release.check_server(python, False, "normal")
        make_release.check_server(kotlin, True, "urgent")

    @unittest.skipUnless(shutil.which("openssl"), "needs openssl")
    def test_packed_first_then_the_image_then_signed(self):
        out, keys, key = self.root / "out", self.root / "keys", self.root / "key.pem"
        keys.mkdir()
        subprocess.run(["openssl", "genrsa", "-out", str(key), "2048"], check=True, capture_output=True)
        subprocess.run(["openssl", "rsa", "-in", str(key), "-pubout", "-out", str(keys / "release-key.pub")], check=True, capture_output=True)
        make_release.make(self.packed(), "9.9.9", out, 1)
        before = {f.name: f.read_bytes() for f in out.iterdir()}
        image = self.root / "image"
        make_release.image_folder(out, "9.9.9", image, {"Dockerfile": b"FROM x", "docker-entrypoint.sh": b"#!/bin/sh", "launcher/launcher.py": b"x"})
        listed = launcher.read_list(before["release.json"])
        for name in listed["files"]:
            self.assertEqual(launcher.sha256((image / name).read_bytes()), listed["files"][name])
        self.assertEqual(
            {f.relative_to(image).as_posix() for f in image.rglob("*") if f.is_file()} - set(listed["files"]),
            {"Dockerfile", "docker-entrypoint.sh", "launcher/launcher.py"},
        )
        self.assertEqual({(image / n).stat().st_mode & 0o777 for n in ("server.py", "server/program/linux-amd64.xz")}, {0o644})
        self.assertEqual((image / "docker-entrypoint.sh").stat().st_mode & 0o777, 0o755)
        packed = hashlib.sha256(before["release.json"]).hexdigest()

        def signed(expect: str) -> subprocess.CompletedProcess:
            return subprocess.run(
                [sys.executable, "tools/make_release.py", "9.9.9", str(out), "--key", str(key), "--sign", "--expect", expect],
                cwd=ROOT, capture_output=True, text=True,
            )  # fmt: skip

        for name in before:
            (out / name).write_bytes(before[name][:-2] + bytes([before[name][-2] ^ 1]) + before[name][-1:])
            self.assertIn("nothing is signed", signed(packed).stderr, name)
            (out / name).write_bytes(before[name])
        self.assertIn("nothing is signed", signed("").stderr)
        self.assertEqual(sorted(f.name for f in out.iterdir()), sorted(before), "and no signature is left")
        make_release.unchanged(out, "9.9.9", packed)
        make_release.sign(out, key)
        make_release.check(out, "9.9.9", keys, 1)
        self.assertEqual({n: (out / n).read_bytes() for n in before}, before, "signing changes nothing of it")

    def test_the_workflow_reads_the_list_as_the_packing_does(self):
        """One line that is written wrong: no release with the Python server by mistake."""
        y = (ROOT / ".github/workflows/release.yml").read_text()
        step = y.split("        id: named\n        run: |\n")[1].split("\n\n")[0]
        for text, said in (("# for people\n\n", "false"), ("#\n abc  amd64/server\n", "true"), (self.sums().decode(), "true"), (None, None)):
            where = self.root / "list"
            shutil.rmtree(where, ignore_errors=True)
            (where / "server-kotlin/starter").mkdir(parents=True)
            if text is not None:
                (where / "server-kotlin/starter/programs.txt").write_text(text)
            r = subprocess.run(
                ["bash", "-e", "-c", step], cwd=where, capture_output=True, text=True, env={"PATH": "/usr/bin:/bin", "GITHUB_OUTPUT": str(where / "o")}
            )
            self.assertEqual((r.returncode != 0, "kotlin=true" in r.stdout, "kotlin=false" in r.stdout), (said is None, said == "true", said == "false"), text)

    def test_a_release_without_them_is_as_it_was(self):
        with mock.patch.object(make_release, "with_programs", side_effect=AssertionError("asked for")):
            files = make_release.app_files() if (ROOT / ".git").exists() else APP
        self.assertFalse(make_release.has_programs({"files": files}))


if __name__ == "__main__":
    unittest.main()
