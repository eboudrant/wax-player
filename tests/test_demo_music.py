"""The music of the project's demo (demo/demo-music/): what the list says is what is there, credited, and it stays as it is under its address."""

import hashlib
import json
import subprocess
import tempfile
import unittest
from pathlib import Path

from test_demo_build import load_build

ROOT = Path(__file__).resolve().parent.parent
MUSIC = ROOT / "demo" / "demo-music"
LICENCES = {"https://creativecommons.org/licenses/by/4.0/"}

# published files never change under their address, nor go away: something new gets a folder and an entry of its own
PUBLISHED = {
    "v1": {
        "CREDITS.md": "cf8ea7e7c27214fd5a58026f8ddf0b236503dc0a585bd06e120494cd87044f03",
        "aria.m4a": "65e916908878c9f9ffad83db3d0834d0977c56587f560857309bea2a719ffbc6",
        "list.json": "4dd255977c5f57ac1634f85ab5a2c5278590cd41ac12f4f109f951744eb237d9",
        "prelude-no-2.m4a": "612e3f1edd4e2cb1983b4ff80cf387ed61b26bb5c23134d416b6d7f13171e368",
        "readers-do-you-read.m4a": "74ebca3eeb3e3f410335b493055f6a439297d9c6fe2b5b34d6edf9549174149a",
    },
    "v2": {
        "CREDITS.md": "2e4b174e4cc6940ae99bbbb987922a75a2b59b9b07e99468822ace31dcde4d74",
        "is-that-you-or-are-you-you.m4a": "3a42e2cf40b638ffee740e9da64ed433b1c8c39e551e542f8ac4787e90cf6ebc",
        "list.json": "9541a43d361957f0044cd6f8ce5806b989ac894e8e0241b9ddbc93bc29b06cbc",
        "prelude-no-11.m4a": "0f0cb3d7282a34505d84c215e4c459e89c83e758ad64ff03dc22edd4419ad23f",
        "prelude-no-14.m4a": "f67a20251c0630680db5c13f7582e7a5a8c538b5889c14cc8ad3d8f11db52e83",
        "prelude-no-15.m4a": "c5304cb5277a120c07ddf8b288ce98a22aed869aeb328c2dc505133b7e0cc6fa",
        "prelude-no-23.m4a": "b6c1230cc9978bb0ee3547bc51a64c41f396a8e816c6c65893109e339959b788",
        "prelude-no-3.m4a": "8a150be2b5b79455b292460895304e94dd56c71a12964e9118ef3805c1407659",
        "prelude-no-5.m4a": "c49aa6c455fd8ea0b581dfdbaa8112ce025fcf892a7a279d4435cc5e845d9aba",
        "variatio-1.m4a": "125df1a36fd77a3e7e2106424c3ac3c42be0fff8d88b91f647d5c25ee0477aeb",
        "variatio-19.m4a": "29d81cdef153182283b02a54551362a081558d190e0ae3475c1283e4013fd973",
        "variatio-22.m4a": "a6a14d449a7fb48706261b85e2e6c3088c6c900c3479a34d5eabd360fc4b4315",
        "variatio-4.m4a": "f90707ed8e78154d6e9135c64760015c58f0afa8931aeb51382789bf8612f45d",
        "variatio-5.m4a": "19f0fcab05a3f0509e260d58f44e1cb0a3aba552512cab3b9d883110a96c3574",
    },
}


class DemoMusicTest(unittest.TestCase):
    def test_the_list_the_files_and_the_credits_say_the_same(self):
        versions = [p for p in MUSIC.iterdir() if p.is_dir()]
        self.assertTrue(versions)
        for v in versions:
            tracks, credits = json.loads((v / "list.json").read_text())["tracks"], (v / "CREDITS.md").read_text()
            # "in": the folder of a file that was published before; "file" is a plain name, never a path
            self.assertEqual({t["file"] for t in tracks if "in" not in t} | {"list.json", "CREDITS.md"}, {p.name for p in v.iterdir()})
            self.assertEqual(len({t["file"] for t in tracks}), len(tracks))
            for t in tracks:
                self.assertRegex(t["file"], r"^[a-z0-9-]+\.m4a$")
                self.assertIn(t.get("in", v.name), PUBLISHED)
                raw = (MUSIC / t.get("in", v.name) / t["file"]).read_bytes()
                self.assertEqual((t["size"], t["sha256"]), (len(raw), hashlib.sha256(raw).hexdigest()), "a changed file goes under a new version")
                self.assertIn(t["licence_url"], LICENCES)
                self.assertIsInstance(t["shortened"], bool)
                for said in (t["title"], t["artist"], t["source"], t["file_from"], t["licence_url"], t["changed"], t.get("copyright", "")):
                    self.assertIn(said, credits)

    def test_a_later_list_says_the_same_of_the_files_before(self):
        first, later = (json.loads((MUSIC / v / "list.json").read_text())["tracks"] for v in ("v1", "v2"))
        self.assertEqual([{k: said for k, said in t.items() if k != "in"} for t in later if "in" in t], first)

    def test_what_was_published_stays_as_it_is(self):
        there = {v.name: {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in v.iterdir()} for v in MUSIC.iterdir()}
        self.assertEqual(there, PUBLISHED)

    def test_on_the_page_only(self):
        with tempfile.TemporaryDirectory() as d:
            out = load_build().build(Path(d) / "site") / "demo-music"
            self.assertEqual({p.relative_to(out) for p in out.rglob("*")}, {p.relative_to(MUSIC) for p in MUSIC.rglob("*")})
        for line in (ROOT / "Dockerfile").read_text().splitlines():
            if line.startswith("COPY"):
                taken = [w for w in line.split()[1:-1] if not w.startswith("--")]
                self.assertTrue(taken)
                self.assertFalse([w for w in taken if w.removeprefix("./").split("/")[0] in ("", ".", "demo", "*")], line)
        names = subprocess.run(["git", "ls-files", "server.py", "server", "static"], cwd=ROOT, capture_output=True, check=True, text=True).stdout.split()
        self.assertTrue(names)
        self.assertFalse([n for n in names if n.endswith((".m4a", ".mp3", ".flac"))])
