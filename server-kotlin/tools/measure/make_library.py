"""An invented music library to measure on: python3 make_library.py <folder> <albums>

Real files, so that a scan is a real scan: each track is one second of silence as FLAC with its own tags, whose header says it lasts minutes;
each album has a cover drawn by ffmpeg. The same arguments always give the same library. 12 tracks an album, 4 KB a track.
"""

import argparse
import random
import struct
import subprocess
from pathlib import Path

TRACKS = 12
COLOURS = "Amber Blue Copper Dusty Early Faded Golden Hollow Ivory Jade Quiet Lunar Misty Northern Open Paper Rapid Silver Tidal Velvet".split()
THINGS = "Anchor Bridge Canyon Delta Ember Field Garden Harbour Island Junction Kite Lantern Meadow Nomad Orchard Prism River Signal Tower Valley".split()
GENRES = "Ambient Blues Classical Electronic Folk Jazz Pop Rock".split()


def words(r: random.Random, n: int = 2) -> str:
    return " ".join(r.choice(COLOURS if i % 2 == 0 else THINGS) for i in range(n))


def silence() -> tuple[bytes, bytes]:
    """The STREAMINFO block and the frames of one second of silence."""
    cmd = ["ffmpeg", "-v", "error", "-f", "lavfi", "-i", "anullsrc=r=44100:cl=stereo", "-t", "1", "-c:a", "flac", "-f", "flac", "-"]
    data = subprocess.run(cmd, capture_output=True, check=True).stdout
    at, info = 4, b""
    while True:
        head, size = data[at], int.from_bytes(data[at + 1 : at + 4], "big")
        if head & 0x7F == 0:
            info = data[at + 4 : at + 4 + size]
        at += 4 + size
        if head & 0x80:
            return info, data[at:]


def flac(info: bytes, frames: bytes, seconds: int, tags: dict[str, str]) -> bytes:
    bits = int.from_bytes(info[10:18], "big")
    bits = (bits >> 36 << 36) | (seconds * 44100)  # the last 36 bits: how many samples
    info = info[:10] + bits.to_bytes(8, "big") + info[18:]
    comments = [f"{k}={v}".encode() for k, v in tags.items()]
    body = struct.pack("<I", 4) + b"perf" + struct.pack("<I", len(comments)) + b"".join(struct.pack("<I", len(c)) + c for c in comments)
    return b"fLaC\x00" + len(info).to_bytes(3, "big") + info + b"\x84" + len(body).to_bytes(3, "big") + body + frames


def covers(to: Path, n: int) -> list[Path]:
    """n different pictures of 1000 x 1000, about as heavy as a photo."""
    to.mkdir(parents=True, exist_ok=True)
    if len(list(to.glob("*.jpg"))) < n:
        # each frame: a gradient that turns, with some grain, so that no two are the same
        src = "gradients=s=1000x1000:n=6:speed=0.09:seed=7:r=1,format=yuv420p,noise=alls=60:allf=t,gblur=sigma=1.5"
        subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", src, "-frames:v", str(n), "-q:v", "4", str(to / "%05d.jpg")], check=True)
    return sorted(to.glob("*.jpg"))[:n]


def main():
    p = argparse.ArgumentParser()
    p.add_argument("folder", type=Path)
    p.add_argument("albums", type=int)
    p.add_argument("--pictures", type=int, default=1000, help="how many different covers at most; the others share them")
    a = p.parse_args()
    r = random.Random(20261229)
    info, frames = silence()
    pics = [f.read_bytes() for f in covers(a.folder.parent / "pictures", min(a.pictures, a.albums))]
    artists = [f"{words(r)} {i}" for i in range(max(1, a.albums // 3))]
    for n in range(a.albums):
        artist, title, year, genre = r.choice(artists), f"{words(r, 3)} {n}", r.randint(1960, 2026), r.choice(GENRES)
        folder = a.folder / artist / f"{year} {title}"
        folder.mkdir(parents=True, exist_ok=True)
        (folder / "cover.jpg").write_bytes(pics[n % len(pics)])
        for t in range(1, TRACKS + 1):
            name = words(r, r.randint(1, 4))
            tags = {"TITLE": name, "ARTIST": artist, "ALBUM": title, "ALBUMARTIST": artist, "TRACKNUMBER": str(t), "DATE": str(year), "GENRE": genre}
            (folder / f"{t:02} {name}.flac").write_bytes(flac(info, frames, r.randint(120, 420), tags))
    print(f"{a.albums} albums, {a.albums * TRACKS} tracks in {a.folder}")


if __name__ == "__main__":
    main()
