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
}


class DemoMusicTest(unittest.TestCase):
    def test_the_list_the_files_and_the_credits_say_the_same(self):
        versions = [p for p in MUSIC.iterdir() if p.is_dir()]
        self.assertTrue(versions)
        for v in versions:
            tracks, credits = json.loads((v / "list.json").read_text())["tracks"], (v / "CREDITS.md").read_text()
            self.assertEqual({t["file"] for t in tracks} | {"list.json", "CREDITS.md"}, {p.name for p in v.iterdir()})
            for t in tracks:
                raw = (v / t["file"]).read_bytes()
                self.assertEqual((t["size"], t["sha256"]), (len(raw), hashlib.sha256(raw).hexdigest()), "a changed file goes under a new version")
                self.assertIn(t["licence_url"], LICENCES)
                self.assertIsInstance(t["shortened"], bool)
                for said in (t["title"], t["artist"], t["source"], t["file_from"], t["licence_url"], t["changed"], t.get("copyright", "")):
                    self.assertIn(said, credits)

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
