"""
wax-player: what an episode's file is, "MP3 128 kbit/s", from its first bytes and its size
In the names that a track has: `codec`, `sample_rate`, `bits`, and `bitrate`, the average in kbit/s. "" and 0 for what is not known: rather nothing
than something that is not so. Only bytes that are here for another reason are read: those the relay looks at before it plays one, and the file that
is fetched for its waveform. Nothing is ever asked of a publisher for this. A stranger made the file: a few numbers are read at fixed places, no
program is started.
"""

from __future__ import annotations

import io
from typing import BinaryIO, NamedTuple


class Sound(NamedTuple):
    codec: str = ""
    sample_rate: int = 0
    bits: int = 0
    lead: int = 0  # bytes that are no sound: a tag, often with a picture


MUCH = 4096
MOST_RATE = 768_000
MOVIE = 2_000_000  # the most that is read of an MP4's description
RATES = {3: (44100, 48000, 32000), 2: (22050, 24000, 16000), 0: (11025, 12000, 8000)}  # MPEG 1, 2, 2.5
AAC_RATES = (96000, 88200, 64000, 48000, 44100, 32000)  # lower ones may be half of what is heard (HE-AAC): not told
USUAL = (32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
NEAR = 0.03  # a length told in whole minutes moves the average a little
MOST = {"mp3": 330, "aac": 640}  # more than that: the length is wrong


def _tag(head: bytes) -> int:
    """The length of an ID3 tag at the start, 0 without one."""
    if head[:3] != b"ID3" or len(head) < 10 or any(b & 0x80 for b in head[6:10]):
        return 0
    size = head[6] << 21 | head[7] << 14 | head[8] << 7 | head[9]
    return size + (20 if head[5] & 0x10 else 10)


def of(head: bytes, kind: str) -> Sound:
    """By the first bytes of a file of that kind (podcastrelay.kind)."""
    lead = 0
    for _ in range(3):  # some have two tags
        n = _tag(head) if kind == "audio/mpeg" else 0
        lead, head = lead + n, head[n:]
    return _checked(_of(head, kind), lead)


def of_file(f: BinaryIO, kind: str) -> Sound:
    """The same of a file that is here whole: a picture may be longer than what the relay looks at, and an MP4 may say what it is at its end."""
    if kind == "audio/mp4":
        movie, lead = _movie(f)
        return _checked(_of(movie, kind), lead)
    at, head = 0, f.read(MUCH)
    for _ in range(3):
        if kind != "audio/mpeg" or not (n := _tag(head)):
            break
        at += n
        f.seek(at)
        head = f.read(MUCH)
    return _checked(_of(head, kind), at)


def _checked(found: tuple[str, int, int], lead: int) -> Sound:
    codec, rate, bits = found
    return Sound(codec, rate if codec and 0 < rate <= MOST_RATE else 0, bits if codec and 0 < bits <= 32 else 0, lead)


def _movie(f: BinaryIO) -> tuple[bytes, int]:
    """The description of an MP4, wherever it stands, and how many of its bytes are no sound."""
    whole = f.seek(0, io.SEEK_END)
    at, movie, sound = 0, b"", 0
    for _ in range(50):
        f.seek(at)
        box = f.read(16)
        size = int.from_bytes(box[:4], "big")
        if size == 1:
            size = int.from_bytes(box[8:16], "big")
        elif size == 0:
            size = whole - at  # to the end
        if len(box) < 8 or size < 8:
            break
        if box[4:8] == b"moov" and not movie:
            f.seek(at)
            movie = f.read(min(size, MOVIE))
        if box[4:8] == b"mdat":
            sound += min(size, whole - at)
        at += size
        if at >= whole:
            break
    else:
        sound = 0  # in more pieces than are counted here
    return movie, whole - sound if sound else 0


def _of(head: bytes, kind: str) -> tuple[str, int, int]:
    if kind == "audio/mpeg":  # or a tag, and then anything
        if not head:
            return "mp3", 0, 0  # not seen: hardly anything else has a tag
        if head[:4] == b"fLaC":
            return _of(head, "audio/flac")
        if len(head) >= 3 and head[0] == 0xFF and head[1] & 0xF6 == 0xF0:
            return _of(head, "audio/aac")
        if len(head) >= 3 and head[0] == 0xFF and head[1] & 0xE6 == 0xE2 and (rates := RATES.get(head[1] >> 3 & 3)) and head[2] >> 2 & 3 != 3:
            return "mp3", rates[head[2] >> 2 & 3], 0
        return "", 0, 0
    if kind == "audio/aac":
        at = head[2] >> 2 & 15 if len(head) > 2 else 15
        return "aac", AAC_RATES[at] if at < len(AAC_RATES) else 0, 0
    if kind == "audio/mp4":
        at = head.find(b"stsd") + 16  # the first of its sounds
        codec = {b"mp4a": "aac", b"alac": "alac"}.get(head[at : at + 4], "") if at > 15 else ""
        rate = int.from_bytes(head[at + 28 : at + 30], "big")
        return codec, rate if rate >= AAC_RATES[-1] else 0, 0
    if kind == "audio/flac":
        if len(head) >= 22 and head[4] & 0x7F == 0:
            return "flac", head[18] << 12 | head[19] << 4 | head[20] >> 4, ((head[20] & 1) << 4 | head[21] >> 4) + 1
        return "flac", 0, 0
    if kind == "audio/wav" and len(head) >= 36 and head[12:16] == b"fmt ":
        bits, form = int.from_bytes(head[34:36], "little"), int.from_bytes(head[20:22], "little")
        if form == 0xFFFE:
            form = int.from_bytes(head[44:46], "little")
        how = {(1, 16): "s16", (1, 24): "s24", (1, 32): "s32", (3, 32): "f32"}.get((form, bits))
        return (f"pcm_{how}le", int.from_bytes(head[24:28], "little"), bits) if how else ("", 0, 0)
    if kind == "audio/aiff" and len(head) >= 38 and head[8:16] == b"AIFFCOMM":
        bits, power = int.from_bytes(head[26:28], "big"), (int.from_bytes(head[28:30], "big") & 0x7FFF) - 16383
        rate = int.from_bytes(head[30:38], "big") >> 63 - power if 0 <= power < 32 else 0
        return (f"pcm_s{bits}be", rate, bits) if bits in (16, 24, 32) else ("", 0, 0)
    return "", 0, 0


def bitrate(codec: str, size: int, seconds: float) -> int:
    """The average, in kbit/s. For MP3 and AAC the usual number when it is next to one."""
    if not codec or size <= 0 or seconds < 1:
        return 0
    kbps = size * 8 / seconds / 1000
    if kbps > MOST.get(codec, 100_000):
        return 0
    if codec in MOST:
        near = min(USUAL, key=lambda u: abs(u - kbps))
        if abs(near - kbps) <= near * NEAR:
            return near
    return round(kbps)
