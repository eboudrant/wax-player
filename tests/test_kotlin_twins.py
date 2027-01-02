"""The Kotlin server's tests are twins of these, and GitHub runs them only when a file that they depend on changes (the check "Kotlin" in ci.yml).
So a twin has to read the same files of the repository as its Python test: then a change that makes one of them red shows here too, and a Python test that
is changed for it starts the Kotlin tests. What a twin reads beyond that has to be in the check's paths."""

import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
TWINS = ROOT / "server-kotlin" / "server" / "src" / "test" / "kotlin"
# a folder of the repository, and the names behind it: ROOT / "static" / "js", Path(__file__).parents[1] / "shared/cases/podcasts.json"
PLACE = re.compile(r'(\b(?:ROOT|REPO|STATIC|SHARED|STATIC_DIR)|Path\(__\w+__\)(?:\.resolve\(\))?(?:\.parent\.parent|\.parents\[1\]))((?:\s*/\s*"[^"$\n]+")+)')
BEHIND = {"STATIC": "static/", "STATIC_DIR": "static/", "SHARED": "shared/"}


# a file by its whole name, as in a list: "docs/install-synology.md"
NAMED = re.compile(r'"([\w.-]+(?:/[\w.-]+)+\.\w+|[A-Z]+\.md)"')


def read_by(text: str) -> set[str]:
    """The files and folders of the repository that a test names."""
    places = {BEHIND.get(base, "") + "/".join(re.findall(r'"([^"]+)"', names)) for base, names in PLACE.findall(text)}
    return places | {name for name in NAMED.findall(text) if (ROOT / name).is_file()}


def paths_of(ci: str, name: str) -> list[str]:
    job = ci.split(f"\n    name: {name}", 1)[1].split("\n    name: ", 1)[0]
    return re.search(r"\n +paths: (.+)", job)[1].split()


def uncovered(twins: dict[str, str], python: dict[str, str], paths: list[str]) -> list[str]:
    out = []
    for name, text in twins.items():
        same = read_by(python.get(name, ""))
        for path in sorted(read_by(text) - same):
            if not path.startswith("kotlin/") and not any(path == p or path.startswith(p + "/") for p in paths):
                out.append(f"{name}.kt reads {path}")
    return out


class TwinsTest(unittest.TestCase):
    def test_a_twin_reads_what_its_python_test_reads(self):
        twins = {f.stem: f.read_text() for f in TWINS.glob("test_*.kt")}
        python = {f.stem: f.read_text() for f in (ROOT / "tests").glob("test_*.py")}
        paths = paths_of((ROOT / ".github/workflows/ci.yml").read_text(), "Kotlin (")
        self.assertIn("tests/*.py", paths, "a Python test that changes starts the Kotlin tests")
        self.assertEqual(
            uncovered(twins, python, paths), [],
            "\nThe Python test of the same name does not read it: change both alike. Or does only the Kotlin one? Then it goes in the paths of that check",
        )  # fmt: skip
        self.assertGreater(len({p for text in twins.values() for p in read_by(text)}), 30, "they are found")

    def test_one_that_was_forgotten_is_found(self):
        before = 'val page = (ROOT / "static" / "js" / "outside.js").readText()'
        after = '        page = (ROOT / "static" / "texts" / "en.js").read_text()'
        self.assertEqual(uncovered({"test_x": before}, {"test_x": after}, ["shared"]), ["test_x.kt reads static/js/outside.js"])
        self.assertEqual(uncovered({"test_x": before}, {"test_x": before}, ["shared"]), [])
        self.assertEqual(uncovered({"test_x": 'Path(__test__).parents[1] / "shared/cases/a.json"'}, {}, ["shared"]), [])
        self.assertEqual(read_by('config.STATIC_DIR / "vendor" / "fonts", STATIC / "index.html"'), {"static/vendor/fonts", "static/index.html"})


if __name__ == "__main__":
    unittest.main()
