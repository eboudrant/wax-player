#!/usr/bin/env python3
"""
What the demo shows of its music before it is there: demo/demo-levels.js, from the files of demo/demo-music/ and the newest list there.
For each file its length, its outline for the seek bar and its levels for the meters, by the server's own code (needs ffmpeg).
Run after a new folder of music:  python3 tools/build_demo_levels.py
"""

import base64
import json
import sys
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
from server import meters, waveform  # noqa: E402

MUSIC = ROOT / "demo" / "demo-music"
OUT = ROOT / "demo" / "demo-levels.js"


def newest() -> Path:
    return max((p for p in MUSIC.iterdir() if p.is_dir()), key=lambda p: int(p.name[1:]))


def one(folder: str, t: dict) -> tuple[str, dict]:
    at = f"{t.get('in', folder)}/{t['file']}"
    outline, levels = waveform.compute(MUSIC / at, t["seconds"]), meters.compute(MUSIC / at, t["seconds"])
    if not outline or not levels:
        raise SystemExit(f"ffmpeg could not read {at}")
    return t["file"].removesuffix(".m4a"), {
        "file": at,
        "title": t["title"],
        "seconds": t["seconds"],
        "outline": base64.b64encode(bytes(outline["points"])).decode(),
        "rate": levels["rate"],
        "levels": levels["levels"],
    }


def main() -> None:
    v = newest()
    with ThreadPoolExecutor(4) as pool:
        made = dict(pool.map(lambda t: one(v.name, t), json.loads((v / "list.json").read_text())["tracks"]))
    lines = ",\n".join(f"  {json.dumps(k)}: {json.dumps(m, ensure_ascii=False)}" for k, m in made.items())
    OUT.write_text(
        "// Made by tools/build_demo_levels.py from demo/demo-music/: do not edit. For each file its length, its outline and its levels.\n"
        "(function (root) {\nconst pieces = {\n"
        + lines
        + "\n};\nif (typeof module !== 'undefined' && module.exports) module.exports = pieces;\nelse root.WaxDemoLevels = pieces;\n"
        "})(typeof self !== 'undefined' ? self : this);\n",
        encoding="utf-8",
    )
    print(f"{len(made)} pieces, {OUT.stat().st_size // 1000} KB")


if __name__ == "__main__":
    main()
