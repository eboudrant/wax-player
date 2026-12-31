"""
wax-player: what an episode's file is, "MP3 128 kbit/s", from its first bytes and its size
In the names that a track has: `codec`, `sample_rate`, `bits`, and `bitrate`, the average in kbit/s. "" and 0 for what is not known. Only bytes that
are here for another reason are read: those the relay looks at before it plays one, and the file that is fetched for its waveform. Nothing is ever
asked of a publisher for this. A stranger made the file: a few numbers are read at fixed places, no program is started.
"""

from __future__ import annotations

from typing import BinaryIO

NOTHING = ("", 0, 0)
MOST_RATE = 768_000
RATES = {3: (44100, 48000, 32000), 2: (22050, 24000, 16000), 0: (11025, 12000, 8000)}  # MPEG 1, 2, 2.5
AAC_RATES = (96000, 88200, 64000, 48000, 44100, 32000)  # lower ones may be half of what is heard (HE-AAC): not told
USUAL = (32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
NEAR = 0.03  # pictures in the file and a length told in whole minutes move the average a little
COMPRESSED = ("mp3", "aac")


def _tag(head: bytes) -> int:
    """The length of an ID3 tag at the start, 0 without one."""
    if head[:3] != b"ID3" or len(head) < 10 or any(b & 0x80 for b in head[6:10]):
        return 0
    size = head[6] << 21 | head[7] << 14 | head[8] << 7 | head[9]
    return size + (20 if head[5] & 0x10 else 10)


def of(head: bytes, kind: str) -> tuple[str, int, int]:
    """(codec, sample rate, bits) by the first bytes of a file of that kind (podcastrelay.kind)."""
    codec, rate, bits = _of(head, kind)
    return (codec, rate, bits) if 0 <= rate <= MOST_RATE and 0 <= bits <= 32 else (codec, 0, 0)


def _of(head: bytes, kind: str) -> tuple[str, int, int]:
    if kind == "audio/mpeg":
        for _ in range(3):  # some have two tags
            head = head[_tag(head) :]
        if len(head) >= 4 and head[0] == 0xFF and head[1] & 0xE6 == 0xE2 and (rates := RATES.get(head[1] >> 3 & 3)) and head[2] >> 2 & 3 != 3:
            return "mp3", rates[head[2] >> 2 & 3], 0
        return "mp3", 0, 0
    if kind == "audio/aac":
        at = head[2] >> 2 & 15 if len(head) > 2 else 15
        return "aac", AAC_RATES[at] if at < len(AAC_RATES) else 0, 0
    if kind == "audio/mp4":
        return "aac", 0, 0
    if kind == "audio/flac":
        if len(head) >= 22 and head[4] & 0x7F == 0:
            return "flac", head[18] << 12 | head[19] << 4 | head[20] >> 4, ((head[20] & 1) << 4 | head[21] >> 4) + 1
        return "flac", 0, 0
    if kind == "audio/wav" and len(head) >= 36 and head[12:16] == b"fmt ":
        bits = int.from_bytes(head[34:36], "little")
        return (f"pcm_s{bits}le", int.from_bytes(head[24:28], "little"), bits) if bits in (16, 24, 32) else NOTHING
    if kind == "audio/aiff" and len(head) >= 38 and head[12:16] == b"COMM":
        bits, power = int.from_bytes(head[26:28], "big"), (int.from_bytes(head[28:30], "big") & 0x7FFF) - 16383
        rate = int.from_bytes(head[30:38], "big") >> 63 - power if 0 <= power < 32 else 0
        return (f"pcm_s{bits}be", rate, bits) if bits in (16, 24, 32) else NOTHING
    return NOTHING


def of_file(f: BinaryIO, kind: str, much: int = 4096) -> tuple[str, int, int]:
    """The same of a file that is here whole: a picture in its tag may be longer than what the relay looks at."""
    at = 0
    head = f.read(much)
    for _ in range(3):
        if kind != "audio/mpeg" or not (n := _tag(head)):
            break
        at += n
        f.seek(at)
        head = f.read(much)
    return of(head, kind)


def bitrate(codec: str, size: int, seconds: float) -> int:
    """The average, in kbit/s. For MP3 and AAC the usual number when it is next to one."""
    if not codec or size <= 0 or seconds < 1:
        return 0
    kbps = size * 8 / seconds / 1000
    if codec in COMPRESSED:
        near = min(USUAL, key=lambda u: abs(u - kbps))
        if abs(near - kbps) <= near * NEAR:
            return near
        if kbps > 2 * USUAL[-1]:
            return 0  # the length that the feed tells is wrong
    return round(kbps) if kbps < 100_000 else 0
