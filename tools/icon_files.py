#!/usr/bin/env python3
"""Every file of the icon, from one drawing: python3 tools/icon_files.py

A new icon: put the drawing in tools/icon/icon.svg (square, edge to edge, what is cut out shows the white behind), run this, look at the files, commit
them all. tests/test_icon.py says so when they are not of this drawing. It needs rsvg-convert (`brew install librsvg`) and ffmpeg."""

import hashlib
import json
import re
import struct
import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DRAWING = ROOT / "tools" / "icon" / "icon.svg"
MADE = ROOT / "tools" / "icon" / "made.json"  # of which drawing the pictures are, and their sums
GROUND = "#ffffff"
SIZE = 1024
# how much of the picture the drawing takes. The browser's tab: a white disc with a thin rim, for dark tabs. The maskable one: a phone may cut it to a
# circle of 80%
TAB, SQUARE, MASKABLE = 0.92, 0.84, 0.78
PICTURES = {  # file -> pixels, share
    "static/icons/icon-180.png": (180, SQUARE),
    "static/icons/icon-192.png": (192, SQUARE),
    "static/icons/icon-512.png": (512, SQUARE),
    "static/icons/icon-maskable-512.png": (512, MASKABLE),
}


def svg(drawing: str, share: float, disc: bool = False) -> str:
    """The drawing in the middle of white: a square, or a disc with nothing around it."""
    box = re.search(r'<svg\b[^>]*\bviewBox="0 0 ([\d.]+) ([\d.]+)"', drawing)
    if not box or box[1] != box[2]:
        raise SystemExit('the drawing has to be square, with a viewBox="0 0 <size> <size>"')
    inside = re.sub(r"<title>.*?</title>|<!--.*?-->|<metadata\b.*?</metadata>", "", re.search(r"<svg\b[^>]*>(.*)</svg>", drawing, re.S)[1], flags=re.S).strip()
    at, half = round(SIZE * (1 - share) / 2, 2), SIZE // 2
    ground = f'<circle cx="{half}" cy="{half}" r="{half}" fill="{GROUND}"/>' if disc else f'<rect width="{SIZE}" height="{SIZE}" fill="{GROUND}"/>'
    placed = f'<g transform="translate({at} {at}) scale({round(SIZE * share / float(box[1]), 5)})">'
    return f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {SIZE} {SIZE}" width="{SIZE}" height="{SIZE}">\n{ground}\n{placed}\n{inside}\n</g>\n</svg>\n'


def drawn(drawing: str) -> dict[str, str]:
    """The files that are drawings themselves."""
    return {"static/logo.svg": svg(drawing, TAB, disc=True), "static/icon.svg": svg(drawing, SQUARE)}


def chunks(png: bytes) -> list[tuple[bytes, bytes]]:
    """The parts of a PNG: name, and the whole part."""
    found, at = [], 8
    while at < len(png):
        end = at + 12 + struct.unpack(">I", png[at : at + 4])[0]
        found.append((png[at + 4 : at + 8], png[at:end]))
        at = end
    return found


def picture(drawing: str, pixels: int, share: float) -> bytes:
    """A PNG without transparency and without notes: only what it shows."""
    with tempfile.TemporaryDirectory() as t:
        (Path(t) / "in.svg").write_text(svg(drawing, share))
        subprocess.run(["rsvg-convert", "-w", str(pixels), "-h", str(pixels), "-o", f"{t}/a.png", f"{t}/in.svg"], check=True)
        subprocess.run(["ffmpeg", "-nostdin", "-v", "error", "-i", f"{t}/a.png", "-pix_fmt", "rgb24", "-compression_level", "9", f"{t}/b.png"], check=True)
        png = (Path(t) / "b.png").read_bytes()
    return png[:8] + b"".join(part for name, part in chunks(png) if name in (b"IHDR", b"IDAT", b"IEND"))


def recipe(drawing: str) -> str:
    """What the pictures are made from: the drawing, and how it lies in each of them."""
    return hashlib.sha256(json.dumps([drawing, SIZE, GROUND, PICTURES]).encode()).hexdigest()


def main() -> None:
    drawing = DRAWING.read_text()
    for name, text in drawn(drawing).items():
        (ROOT / name).write_text(text)
    sums = {}
    for name, how in PICTURES.items():
        png = picture(drawing, *how)
        (ROOT / name).write_bytes(png)
        sums[name] = hashlib.sha256(png).hexdigest()
        print(f"  {name}: {len(png)} bytes")
    MADE.write_text(json.dumps({"from": recipe(drawing), "files": sums}, indent=2) + "\n")


if __name__ == "__main__":
    main()
