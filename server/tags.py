"""
wax-player: tag reading
ffprobe for tags and stream info, then fallbacks for untagged rips: .cue sheet, "NN - Artist - Title" file names,
folder name. Findings behind each fallback are in docs/PLAN.md (Phase 0).
"""

from __future__ import annotations

import json
import re
import subprocess
import unicodedata
from pathlib import Path

from server import config

LONGEST = 10_000  # characters: no name. Python takes minutes for a long run of accents, and nothing else runs meanwhile
LARGEST_CUE = 1_000_000  # bytes; a real one has a few thousand


def nfc(s: str) -> str:
    """SMB/APFS can return NFD names while cue sheets and tags are NFC: compare in NFC. Never more than LONGEST of it."""
    return unicodedata.normalize("NFC", (s or "")[:LONGEST])[:LONGEST]


def _first_int(value) -> int:
    m = re.match(r"\s*(\d+)", str(value or ""))
    n = int(m.group(1)) if m else 0
    return n if n < 2**31 else 0  # no track number or sample rate: more than the database takes, and one such file stopped the scan


def _year(value) -> int:
    m = re.search(r"(1[89]\d\d|20\d\d)", str(value or ""))
    return int(m.group(1)) if m else 0


def probe(path: Path) -> dict | None:
    """Run ffprobe; return None if the file is not readable audio."""
    try:
        out = subprocess.run(
            [
                config.FFPROBE,
                "-v",
                "quiet",
                "-print_format",
                "json",
                "-show_entries",
                "format=duration,format_name:format_tags:stream=codec_type,codec_name,sample_rate,bits_per_raw_sample,bits_per_sample,channels"
                ":stream_disposition=attached_pic",
                str(path),
            ],
            capture_output=True,
            timeout=60,
            check=False,
        )
    except (OSError, subprocess.TimeoutExpired):
        return None
    if out.returncode != 0:
        return None
    try:
        return json.loads(out.stdout or b"{}")
    except ValueError:
        return None


def parse_probe(data: dict) -> dict:
    """Normalize ffprobe JSON into track fields (keys are case-insensitive across formats)."""
    fmt = data.get("format") or {}
    tags = {k.lower(): nfc(str(v)).strip() for k, v in (fmt.get("tags") or {}).items()}
    audio = next((s for s in data.get("streams") or [] if s.get("codec_type") == "audio"), {})
    has_art = any(s.get("codec_type") == "video" and (s.get("disposition") or {}).get("attached_pic") for s in data.get("streams") or [])
    bits = _first_int(audio.get("bits_per_raw_sample")) or _first_int(audio.get("bits_per_sample"))
    try:
        duration = float(fmt.get("duration") or 0)
    except ValueError:
        duration = 0.0
    return {
        "title": tags.get("title", ""),
        "artist": tags.get("artist", ""),
        "album": tags.get("album", ""),
        "album_artist": tags.get("album_artist") or tags.get("albumartist") or tags.get("album artist", ""),
        "track_no": _first_int(tags.get("track") or tags.get("tracknumber")),
        "disc_no": _first_int(tags.get("disc") or tags.get("discnumber") or tags.get("tpa")),  # TPA: of ID3v2.2, which ffprobe leaves as it is
        "year": _year(tags.get("date") or tags.get("year") or tags.get("originaldate")),
        "genre": tags.get("genre", ""),
        "duration": duration,
        "codec": audio.get("codec_name", ""),
        "sample_rate": _first_int(audio.get("sample_rate")),
        "bits": bits,
        "channels": _first_int(audio.get("channels")),
        "has_art": has_art,
    }


def is_cue(name: str) -> bool:
    return name.endswith(".cue") and not name.startswith("._")  # what macOS writes beside a file on a share is no cue sheet


def read_cue(folder: Path, unread: list[str] | None = None) -> tuple[dict[str, str], dict[str, dict[str, str]]]:
    """Album-level and per-file tags from the .cue sheets (EAC style, one FILE per track): each name from the
    first one that has it (there can be a sheet for each disc). A name left empty is none. `unread` gets the sheets that could not be read."""
    album: dict[str, str] = {}
    per_file: dict[str, dict[str, str]] = {}
    for cue in sorted(p for p in folder.glob("*.cue") if is_cue(p.name) and p.is_file()):
        try:
            if cue.stat().st_size > LARGEST_CUE:
                print(f"  {cue} is too large for a cue sheet: left out")
                continue
            raw = cue.read_bytes()
        except OSError:
            if unread is not None:
                unread.append(cue.name)
            continue
        try:
            text = raw.decode("utf-8-sig")
        except UnicodeDecodeError:
            text = raw.decode("latin-1")
        about: dict[str, str] = {}  # the album
        songs: list[tuple[str, dict[str, str]]] = []  # the file each one begins in, its names
        file, names, gap = "", {}, False  # gap: only the pause before this song was there so far
        for line in map(nfc, text.splitlines()):
            if m := re.match(r'\s*FILE\s+"(.*)"', line):
                file = m.group(1)
                if gap:  # the pause stands at the end of the file before, and the names of the song with it: it begins here
                    songs[-1], gap = (file, names), False
                else:
                    names = {}
                    songs.append((file, names))
            elif re.match(r"\s*TRACK\s", line) and file:
                names, gap = {}, False
                songs.append((file, names))
            elif file and (m := re.match(r"\s*INDEX\s+(\d{1,2})\s", line)):
                gap = int(m.group(1)) == 0
            elif m := re.match(r'\s*(TITLE|PERFORMER)\s+"(.*)"', line):
                key, val = m.groups()
                if _placeholder(val):
                    continue
                if not file:
                    about["album" if key == "TITLE" else "album_artist"] = val
                else:
                    names["title" if key == "TITLE" else "artist"] = val
            elif not file and (m := re.match(r"\s*REM DATE\s+(\d{4})", line)):
                about["year"] = m.group(1)
        named: dict[str, dict[str, str]] = {}
        whole: set[str] = set()  # one file for many songs: it is not called as the last of them
        for file, names in songs:
            if "title" in names and "title" in named.get(file, {}):
                whole.add(file)
            named.setdefault(file, {}).update(names)
        album = {**about, **album}
        per_file.update({f: {**t, **per_file.get(f, {})} for f, t in named.items() if t and f not in whole})
    return album, per_file


def cue_knows_more(path: Path, t: dict, cue: tuple[dict[str, str], dict[str, dict[str, str]]]) -> bool:
    """A track read without this cue sheet: one of its names is only what its file and folder are called, and the sheet has another."""
    nothing = {"title": "", "artist": "", "album": "", "album_artist": "", "track_no": 0, "year": 0}
    without, having = fill_fallbacks(path, nothing, ({}, {})), fill_fallbacks(path, nothing, cue)
    return any((nfc(t[f]) if isinstance(t[f], str) else t[f]) == without[f] != having[f] for f in ("title", "artist", "album", "album_artist", "year"))


def _placeholder(s: str) -> bool:
    """EAC writes '....' for names it could not encode."""
    return not s.strip(". ?")


def of_folder(name: str) -> str:
    """The album's title in the name of its folder: "Bo - Tides" -> "Tides"."""
    return name.split(" - ", 1)[-1].strip() or name.strip()


def fill_fallbacks(path: Path, t: dict, cue: tuple[dict[str, str], dict[str, dict[str, str]]]) -> dict:
    """Fill missing title/artist/album/track from the cue sheet, then the file name, then the folder name."""
    album_tags, per_file = cue
    t = dict(t)
    c = per_file.get(nfc(path.name), {})
    stem = nfc(path.stem)
    if not t["title"] and c.get("title") and not _placeholder(c["title"]):
        t["title"] = c["title"]
    if not t["artist"] and c.get("artist") and not _placeholder(c["artist"]):
        t["artist"] = c["artist"]
    if not t["album"]:
        t["album"] = album_tags.get("album", "")
    if not t["album_artist"] and album_tags.get("album_artist") and not _placeholder(album_tags["album_artist"]):
        t["album_artist"] = album_tags["album_artist"]
    if not t["year"]:
        t["year"] = _year(album_tags.get("year"))
    # "01 - Artist - Title"
    m = re.match(r"(\d+)\s*[-.]\s*(.+?)\s+-\s+(.+)$", stem)
    if m:
        t["track_no"] = t["track_no"] or _first_int(m.group(1))
        t["artist"] = t["artist"] or m.group(2)
        t["title"] = t["title"] or m.group(3)
    else:
        m = re.match(r"(\d+)\s*[-.]?\s+(.+)$", stem)  # "01 Title" / "01. Title"
        if m:
            t["track_no"] = t["track_no"] or _first_int(m.group(1))
            t["title"] = t["title"] or m.group(2)
    t["title"] = t["title"] or stem
    if not t["album"]:
        t["album"] = of_folder(nfc(path.parent.name))
    if not t["artist"]:
        t["artist"] = t["album_artist"]
    return t
