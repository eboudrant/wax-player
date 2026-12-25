#!/usr/bin/env python3
"""
The files of others that the page needs for its look, kept in static/vendor/ so that it asks nobody else for them:
  tailwind-<version>.js           Tailwind's script, with its forms and container-queries plugins
  bootstrap-icons-<version>/      the icons
  fonts/                          the themes' fonts (--wx-font-source in static/wax-design/), every alphabet they have
and what names them: static/wax-design/fonts.css, and the addresses in static/ and demo/.

After a change of a version below, or of a theme's fonts:  python3 tools/vendor_files.py
Every name in static/vendor/ says its version (the server lets browsers keep these files for a year), tests/test_vendor.py checks the rest.
"""

import re
import shutil
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

TAILWIND = "3.4.17"  # the last whose script runs in the page as it is: no version 4
BOOTSTRAP_ICONS = "1.13.2"

ROOT = Path(__file__).resolve().parent.parent
VENDOR = ROOT / "static" / "vendor"
DESIGN = ROOT / "static" / "wax-design"
FONTS_CSS = DESIGN / "fonts.css"
PAGES = [ROOT / "static" / "index.html", *sorted((ROOT / "static" / "lab").glob("*.html"))]
# Google Fonts answers by browser: woff2, a file for each alphabet, and for Windows and Linux with the hints that keep small text sharp there.
# A Mac, a phone or a tablet draws the same letters and ignores the hints: these files are right for all
BROWSER = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"
FACE = re.compile(r"/\* ([a-z-]+|\[\d+\]) \*/\s*(@font-face \{.*?\})", re.DOTALL)


def fetch(url: str) -> bytes:
    with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": BROWSER}), timeout=30) as r:
        return r.read()


def families() -> list[str]:
    """What the themes ask for, one "Barlow:ital,wght@0,400;..." for each family."""
    found = set()
    for css in sorted(DESIGN.rglob("*.css")):
        for source in re.findall(r'--wx-font-source:\s*"([^"]+)"', css.read_text()):
            found.update(re.findall(r"family=([^&]+)", source))
    return sorted(found)


def fonts() -> None:
    wanted: dict[str, str] = {}  # an address -> the name of its file
    css = ["/* wax-design: the themes' fonts, from static/vendor/fonts/. Made by tools/vendor_files.py: do not edit.\n"
           "   A browser fetches a file only once a text uses that font, weight and alphabet. */"]  # fmt: skip
    for spec in families():
        answer = fetch(f"https://fonts.googleapis.com/css2?family={spec}&display=swap").decode()
        faces = FACE.findall(answer)
        if not faces or len(faces) != answer.count("@font-face"):
            raise SystemExit(f"not understood: the fonts of {spec}")
        weights: dict[str, list[str]] = {}
        for _, face in faces:
            weights.setdefault(re.search(r"url\(([^)]+)\)", face)[1], []).append(re.search(r"font-weight: (\d+)", face)[1])
        for alphabet, face in faces:
            url = re.search(r"url\(([^)]+)\)", face)[1]
            family, version = re.search(r"/s/([a-z0-9]+)/(v\d+)/", url).groups()
            w = weights[url]  # one file may hold several weights
            weight = (w[0] if len(w) == 1 else f"{w[0]}-{w[-1]}") + ("i" if "font-style: italic" in face else "")
            name = f"{family}-{version}-{weight}-{alphabet}.woff2"
            if wanted.setdefault(url, name) != name:
                raise SystemExit(f"two names for one file: {name}")
            css.append(re.sub(r"\s+", " ", face.replace(url, f"../vendor/fonts/{name}")))
    if len(set(wanted.values())) != len(wanted):
        raise SystemExit("one name for two files")
    folder = VENDOR / "fonts"
    folder.mkdir(parents=True)
    with ThreadPoolExecutor(8) as pool:
        for name, data in zip(wanted.values(), pool.map(fetch, wanted), strict=True):
            if data[:4] != b"wOF2":
                raise SystemExit(f"not a font: {name}")
            (folder / name).write_bytes(data)
    for spec in families():
        family = re.sub(r"[^a-z0-9]", "", spec.split(":")[0].lower())
        (folder / f"{family}-OFL.txt").write_bytes(fetch(f"https://raw.githubusercontent.com/google/fonts/main/ofl/{family}/OFL.txt"))
    FONTS_CSS.write_text("\n".join(css) + "\n")


def silent(css: str) -> str:
    """A screen reader says nothing for an icon (else its private character is the name of an icon-only button, not its title).
    A browser too old for the text after the slash keeps the first form."""
    return re.sub(r'content:("[^"]+")', r'content:\1;content:\1/""', css)


def scripts_and_icons() -> None:
    (VENDOR / f"tailwind-{TAILWIND}.js").write_bytes(fetch(f"https://cdn.tailwindcss.com/{TAILWIND}?plugins=forms,container-queries"))
    (VENDOR / "tailwind-LICENSE.txt").write_bytes(fetch(f"https://cdn.jsdelivr.net/npm/tailwindcss@{TAILWIND}/LICENSE"))
    icons = VENDOR / f"bootstrap-icons-{BOOTSTRAP_ICONS}"
    (icons / "fonts").mkdir(parents=True)
    npm = f"https://cdn.jsdelivr.net/npm/bootstrap-icons@{BOOTSTRAP_ICONS}"
    css = fetch(f"{npm}/font/bootstrap-icons.min.css").decode()
    css, n = re.subn(r'src:url\("(fonts/bootstrap-icons\.woff2)[^)]*\) format\("woff2"\)[^}]*', r'src:url("\1") format("woff2")', css)
    if n != 1:
        raise SystemExit("not understood: the icons' CSS")
    (icons / "bootstrap-icons.min.css").write_text(silent(css))
    (icons / "fonts" / "bootstrap-icons.woff2").write_bytes(fetch(f"{npm}/font/fonts/bootstrap-icons.woff2"))
    (icons / "LICENSE.txt").write_bytes(fetch(f"{npm}/LICENSE"))


def names() -> None:
    """The versions in the pages' addresses."""
    for page in PAGES:
        text = page.read_text()
        new = re.sub(r"vendor/tailwind-[\d.]+\.js", f"vendor/tailwind-{TAILWIND}.js", text)
        new = re.sub(r"vendor/bootstrap-icons-[\d.]+/", f"vendor/bootstrap-icons-{BOOTSTRAP_ICONS}/", new)
        if new != text:
            page.write_text(new)


if __name__ == "__main__":
    if VENDOR.exists():
        shutil.rmtree(VENDOR)
    fonts()
    scripts_and_icons()
    names()
    files = [f for f in VENDOR.rglob("*") if f.is_file()]
    print(f"{len(files)} files, {sum(f.stat().st_size for f in files) / 1e6:.1f} MB in static/vendor/")
