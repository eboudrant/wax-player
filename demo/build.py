#!/usr/bin/env python3
"""
Build the demo site (GitHub Pages) into a folder, default _site/:
  index.html          loader that installs the service worker (demo/index.html)
  app.html            the real web UI (static/index.html), plus a redirect to the loader and the demo banner
  static/             the real UI files, unchanged
  sw.js, fake-*.js    the service worker and the fake API it serves (see demo/sw.js)
  release-notes.js    the app's release notes, from server/releases/ (Settings > Updates)
  install/            the Synology guide as a page, with a form that writes the project's file (demo/guide.py)
  demo-music/         the music, with its list and credits, unchanged (demo/demo-music/)
  design/             the design system's showcase: a link to the component lab (static/lab/), which needs no server
Run: python3 demo/build.py [out_dir]
"""

import json
import shutil
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "demo"))
sys.path.insert(0, str(ROOT))
import guide  # noqa: E402 - demo/guide.py, beside this file

from server import releasenotes  # noqa: E402 - the real release notes, in the app and here

DEMO = ROOT / "demo"

# design/: a short address for the showcase of wax-design (static/lab/ runs as it is, from relative paths)
DESIGN = """<!DOCTYPE html>
<html lang="en"><head><meta charset="UTF-8"><title>wax-design</title>
<meta http-equiv="refresh" content="0; url=../static/lab/"><link rel="canonical" href="../static/lab/"></head>
<body><a href="../static/lab/">wax-design: the design system of Wax Player</a></body></html>
"""

# app.html is only meant to be served by the service worker: opened any other way, go to the loader
GUARD = "<script>if (!navigator.serviceWorker || !navigator.serviceWorker.controller) location.replace('./' + location.hash);</script>"


def build(out: Path) -> Path:
    if out.exists():
        shutil.rmtree(out)
    shutil.copytree(ROOT / "static", out / "static")
    app = (ROOT / "static" / "index.html").read_text()
    for marker in ("<head>", "</body>", "<title>"):
        if marker not in app:
            raise SystemExit(f"static/index.html has no {marker}: update demo/build.py")
    app = app.replace("<head>", f"<head>\n  {GUARD}", 1)
    app = app.replace("</body>", '<script src="demo-banner.js"></script>\n</body>', 1)
    app = app.replace("<title>", "<title>Demo · ", 1)
    (out / "app.html").write_text(app)
    shutil.copy(DEMO / "index.html", out / "index.html")
    shutil.copy(DEMO / "banner.js", out / "demo-banner.js")
    for name in ("sw.js", "fake-data.js", "fake-api.js", "demo-levels.js", "demo-albums.js", "demo-data.js"):
        shutil.copy(DEMO / name, out / name)
    notes = [{**r, "installed": True} for r in releasenotes.with_the_code()[: releasenotes.SHOWN]]
    (out / "release-notes.js").write_text(f"self.WaxReleaseNotes = {json.dumps(notes)};\n")
    (out / "design").mkdir()
    (out / "design" / "index.html").write_text(DESIGN)
    (out / "install").mkdir()
    (out / "install" / "index.html").write_text(guide.page())
    for name in ("install.css", "install.js"):
        shutil.copy(DEMO / name, out / "install" / name)
    shutil.copytree(ROOT / "docs" / "synology", out / "install" / "synology")
    shutil.copytree(DEMO / "demo-music", out / "demo-music")
    (out / ".nojekyll").write_text("")
    return out


if __name__ == "__main__":
    out = build(Path(sys.argv[1]) if len(sys.argv) > 1 else ROOT / "_site")
    print(f"demo site built in {out}")
