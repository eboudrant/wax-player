"""wax-design rule: colours live in static/wax-design/ only; the app's CSS, HTML and JS read the tokens.

A hex colour (#fddcb1) or an rgb()/rgba() with numbers in the app's own files fails this test: add the colour to
static/wax-design/tokens.css (a palette entry, then a role or a component token) and use rgb(var(--wx-...)).
"""

import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
STATIC = ROOT / "static"

HEX = re.compile(r"(?<![\w&-])#(?:[0-9a-fA-F]{8}|[0-9a-fA-F]{6}|[0-9a-fA-F]{3,4})\b")
RGB = re.compile(r"rgba?\(\s*\d")

# not converted yet, each one removed by the PR that converts it
PENDING_FILES = {
    "js/nowplaying.js",  # the meter faces (canvas)
    "js/waveform.js",  # the waveform (canvas)
}
LEGACY_BEGIN, LEGACY_END = "legacy Blue glow: begin", "legacy Blue glow: end"


def raw_colours(path: Path):
    rel = path.relative_to(STATIC).as_posix()
    found, skipping = [], False
    for n, line in enumerate(path.read_text().splitlines(), 1):
        if LEGACY_BEGIN in line:
            skipping = True
        if LEGACY_END in line:
            skipping = False
            continue
        if skipping or 'name="theme-color"' in line:  # the browser's bar colour must be a literal (theme.js sets it)
            continue
        if path.suffix == ".html" and "href=" in line and HEX.search(line) and "#" in line.split("href=", 1)[1][:3]:
            line = re.sub(r'href="#[^"]*"', "", line)  # links to the app's views (#library) are not colours
        if path.suffix == ".js":
            line = re.sub(r"(['\"`])#[\w/-]*\1", "", line)  # hash routes and element ids ('#now', '#library/artists')
        for m in HEX.finditer(line):
            found.append(f"{rel}:{n}: {m.group(0)}")
        for m in RGB.finditer(line):
            found.append(f"{rel}:{n}: {m.group(0)}")
    return found


class TestNoRawColours(unittest.TestCase):
    def files(self):
        yield STATIC / "styles.css"
        yield STATIC / "index.html"
        for js in sorted((STATIC / "js").glob("*.js")):
            if js.relative_to(STATIC).as_posix() not in PENDING_FILES:
                yield js

    def test_the_app_reads_the_tokens(self):
        found = [hit for f in self.files() for hit in raw_colours(f)]
        self.assertEqual(found, [], "raw colours outside static/wax-design/ (use a --wx- token):\n" + "\n".join(found))

    def test_every_token_used_is_defined(self):
        defined = set()
        for css in [STATIC / "styles.css", *(STATIC / "wax-design").rglob("*.css")]:
            defined |= set(re.findall(r"(--wx-[\w-]+)\s*:", css.read_text()))
        used = set()
        for f in [STATIC / "styles.css", STATIC / "index.html", *(STATIC / "js").glob("*.js"), *(STATIC / "wax-design").rglob("*")]:
            if f.is_file() and f.suffix in (".css", ".js", ".html"):
                used |= set(re.findall(r"var\((--wx-[\w-]+)", f.read_text()))
                used |= {f"--wx-{n}" for n in re.findall(r"role\('([\w-]+)'\)", f.read_text())}
        self.assertEqual(sorted(used - defined), [])


if __name__ == "__main__":
    unittest.main()
