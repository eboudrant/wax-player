"""
wax-player: where a time is in an audio file, for seeking by time (DLNA TimeSeekRange).

Some renderers (the Cambridge Evo) seek by guessing a byte from the file size, as if every second took the same room.
In a FLAC with a long silence (Nirvana's "Something in the Way / Endless, Nameless": 10 quiet minutes take almost no
bytes) the guess lands minutes late. With time seeking, the renderer asks for a time and wax-player answers with the
file's own bytes from the frame that holds it: nothing is converted, the stream just starts at the right place.

    byte_at(path, seconds) -> (byte offset of a frame at or just before that time, the time of that frame)

- FLAC: a binary search on frame headers (sync code, frame or sample number, header CRC-8 checked, and the next frame
  where it should be), with or without a seek table; the result is exact to the frame (a few hundredths of a second).
- MP3: the Xing/Info table of contents when there is one (VBR), else proportional (CBR), then the next frame sync.
- WAV, AIFF: the data chunk and the block size: exact.
Files are only read.
"""

from __future__ import annotations

import struct
import threading
import time
from pathlib import Path

_CRC8 = []
for _i in range(256):
    _c = _i
    for _ in range(8):
        _c = ((_c << 1) ^ 0x07) & 0xFF if _c & 0x80 else (_c << 1) & 0xFF
    _CRC8.append(_c)


def _crc8(data: bytes) -> int:
    c = 0
    for b in data:
        c = _CRC8[c ^ b]
    return c


class SeekError(ValueError):
    pass


# ── FLAC ──────────────────────────────────────────────────────


def _flac_info(fh) -> tuple[int, int, int, int, int]:
    """(first frame offset, sample rate, total samples, min block size, max block size)."""
    fh.seek(0)
    if fh.read(4) != b"fLaC":
        raise SeekError("not a FLAC file")
    rate = total = minbs = maxbs = 0
    while True:
        h = fh.read(4)
        if len(h) < 4:
            raise SeekError("FLAC metadata cut short")
        kind, n = h[0] & 0x7F, int.from_bytes(h[1:], "big")
        data = fh.read(n)
        if kind == 0:  # STREAMINFO
            minbs, maxbs = struct.unpack(">HH", data[0:4])
            packed = int.from_bytes(data[10:18], "big")
            rate = packed >> 44
            total = packed & ((1 << 36) - 1)
        if h[0] & 0x80:
            return fh.tell(), rate, total, minbs, maxbs


def _utf8_number(buf: bytes, i: int) -> tuple[int, int] | None:
    """FLAC's UTF-8-like coded number at buf[i] (frame or sample number): (value, length in bytes) or None."""
    first = buf[i]
    n = 0
    while n < 8 and first & (0x80 >> n):
        n += 1  # leading ones: the length (0 for one byte)
    if n == 0:
        return first, 1
    if n == 1 or n > 7 or i + n > len(buf):
        return None
    value = first & (0x7F >> n)
    for b in buf[i + 1 : i + n]:
        if b & 0xC0 != 0x80:
            return None
        value = (value << 6) | (b & 0x3F)
    return value, n


def _flac_frame_at(buf: bytes, i: int, blocksize: int) -> int | None:
    """The first sample of a FLAC frame whose header starts at buf[i], or None if no valid header is there. A
    fixed-blocksize stream numbers its frames: frame n starts at n x the block size (STREAMINFO's maximum; its minimum
    may be the short last block)."""
    if i + 6 > len(buf) or buf[i] != 0xFF or buf[i + 1] & 0xFE != 0xF8:
        return None
    variable = buf[i + 1] & 1
    bs_code, rate_code = buf[i + 2] >> 4, buf[i + 2] & 0x0F
    if bs_code == 0 or rate_code == 0x0F or (buf[i + 3] >> 4) >= 0x0B or buf[i + 3] & 1:
        return None
    num = _utf8_number(buf, i + 4)
    if not num:
        return None
    value, n = num
    j = i + 4 + n
    j += {6: 1, 7: 2}.get(bs_code, 0)
    j += {12: 1, 13: 2, 14: 2}.get(rate_code, 0)
    if j >= len(buf) or _crc8(buf[i:j]) != buf[j]:
        return None
    if variable:
        return value
    return value * blocksize


def _flac_block_samples(buf: bytes, i: int) -> int:
    """How many samples the frame of the valid header at buf[i] holds."""
    code = buf[i + 2] >> 4
    if code in (6, 7):  # the size, less one, is after the number, in one or two bytes
        _, n = _utf8_number(buf, i + 4) or (0, 1)
        return int.from_bytes(buf[i + 4 + n : i + 4 + n + code - 5], "big") + 1
    if code == 1:
        return 192
    return 576 << (code - 2) if code < 6 else 256 << (code - 8)


def _flac_headers(fh, pos: int, end: int, blocksize: int):
    """(offset, first sample, samples) of everything that looks like a frame header from `pos`, in file order."""
    window = 64 * 1024
    while pos < end:
        fh.seek(pos)
        buf = fh.read(window + 32)
        stop = min(window, max(0, len(buf) - 6))
        i = buf.find(b"\xff", 0, stop)
        while i >= 0:
            sample = _flac_frame_at(buf, i, blocksize)
            if sample is not None:
                yield pos + i, sample, _flac_block_samples(buf, i)
            i = buf.find(b"\xff", i + 1, stop)
        if len(buf) < window:
            return
        pos += window


def _flac_next_follows(fh, offset: int, after: int, blocksize: int, total: int) -> bool:
    """Whether the frame at `offset` is followed by the one that starts at sample `after`, or ends the stream there."""
    reach = offset + 32 * blocksize + 64  # no frame is longer: 8 channels of 32 bits, not compressed
    if any(sample == after for _, sample, _ in _flac_headers(fh, offset + 1, reach, blocksize)):
        return True
    return after == total and reach >= fh.seek(0, 2)


def _flac_first_frame_after(fh, pos: int, end: int, blocksize: int, total: int = 0) -> tuple[int, int] | None:
    """(offset, first sample) of the first frame at or after `pos`. Audio data can look like a frame header (the CRC-8
    lets one in 256 through), and its made-up number would send the search the wrong way: a frame counts only before the
    stream's last sample and with the next frame after it."""
    for offset, sample, count in _flac_headers(fh, pos, end, blocksize):
        if (not total or sample < total) and _flac_next_follows(fh, offset, sample + count, blocksize, total):
            return offset, sample
    return None


def _flac_byte_at(fh, size: int, seconds: float) -> tuple[int, float]:
    first, rate, total, _minbs, maxbs = _flac_info(fh)
    if not rate or not maxbs:
        raise SeekError("FLAC without a sample rate or a block size")
    target = max(0, int(seconds * rate))
    if total:
        target = min(target, max(0, total - 1))
    lo, hi = first, size
    best = (first, 0)
    for _ in range(64):  # bisect on bytes: each probe is the first frame after the middle
        if hi - lo < 16:
            break
        mid = (lo + hi) // 2
        found = _flac_first_frame_after(fh, mid, hi, maxbs, total)
        if not found:
            hi = mid
            continue
        offset, sample = found
        if sample <= target:
            best = (offset, sample)
            lo = offset + 1
        else:
            hi = mid
    # walk forward to the last frame that starts at or before the target (bisection stops near it)
    offset, sample = best
    while True:
        nxt = _flac_first_frame_after(fh, offset + 1, size, maxbs, total)
        if not nxt or nxt[1] > target or nxt[1] <= sample:
            break
        offset, sample = nxt
    return offset, sample / rate


# ── MP3 ───────────────────────────────────────────────────────

_MP3_RATES = {
    (3, 1): [0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320],  # MPEG-1 layer III
    (2, 1): [0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160],  # MPEG-2/2.5 layer III
}
_MP3_SAMPLE_RATES = {3: [44100, 48000, 32000], 2: [22050, 24000, 16000], 0: [11025, 12000, 8000]}


def _mp3_frame(buf: bytes, i: int) -> tuple[int, int, int] | None:
    """(frame length, sample rate, samples per frame) of an MPEG audio layer III frame header at buf[i]."""
    if i + 4 > len(buf) or buf[i] != 0xFF or buf[i + 1] & 0xE0 != 0xE0:
        return None
    version, layer = (buf[i + 1] >> 3) & 3, (buf[i + 1] >> 1) & 3
    bitrate_i, rate_i, pad = buf[i + 2] >> 4, (buf[i + 2] >> 2) & 3, (buf[i + 2] >> 1) & 1
    if version == 1 or layer != 1 or bitrate_i in (0, 15) or rate_i == 3:
        return None
    rates = _MP3_RATES[(3, 1)] if version == 3 else _MP3_RATES[(2, 1)]
    sample_rate = _MP3_SAMPLE_RATES[version][rate_i]
    per_frame = 1152 if version == 3 else 576
    length = (per_frame // 8) * rates[bitrate_i] * 1000 // sample_rate + pad
    return (length, sample_rate, per_frame) if length > 4 else None


def _mp3_byte_at(fh, size: int, seconds: float, duration: float) -> tuple[int, float]:
    fh.seek(0)
    head = fh.read(10)
    start = 0
    if head[:3] == b"ID3":
        start = 10 + ((head[6] << 21) | (head[7] << 14) | (head[8] << 7) | head[9])
    fh.seek(start)
    buf = fh.read(64 * 1024)
    first = next((i for i in range(len(buf) - 4) if _mp3_frame(buf, i) and _mp3_frame(buf, i + _mp3_frame(buf, i)[0])), None)
    if first is None:
        raise SeekError("no MP3 frame found")
    audio_start = start + first
    end = size - 128 if size > 128 and _tail(fh, size) == b"TAG" else size
    fraction = min(1.0, max(0.0, seconds / duration)) if duration else 0.0
    toc = _xing_toc(buf, first)
    if toc:
        pos = int(fraction * 100)
        a, b = toc[min(pos, 99)], (toc[pos + 1] if pos + 1 < 100 else 256)
        part = a + (b - a) * (fraction * 100 - pos)
        guess = audio_start + int(part / 256 * (end - audio_start))
    else:
        guess = audio_start + int(fraction * (end - audio_start))
    fh.seek(guess)
    near = fh.read(16 * 1024)
    for i in range(len(near) - 4):
        f = _mp3_frame(near, i)
        if f and _mp3_frame(near, i + f[0]):
            return guess + i, seconds
    return guess, seconds


def _tail(fh, size: int) -> bytes:
    fh.seek(size - 128)
    return fh.read(3)


def _xing_toc(buf: bytes, i: int) -> list[int] | None:
    """The 100-entry table of contents of a Xing/Info header in the first frame, if it has one."""
    window = buf[i : i + 200]
    for tag in (b"Xing", b"Info"):
        k = window.find(tag)
        if k >= 0:
            flags = int.from_bytes(window[k + 4 : k + 8], "big")
            p = k + 8 + (4 if flags & 1 else 0) + (4 if flags & 2 else 0)
            if flags & 4 and p + 100 <= len(window):
                return list(window[p : p + 100])
    return None


# ── WAV, AIFF ─────────────────────────────────────────────────


def _wav_byte_at(fh, size: int, seconds: float) -> tuple[int, float]:
    fh.seek(12)
    align = rate = 0
    while True:
        h = fh.read(8)
        if len(h) < 8:
            raise SeekError("no data chunk")
        cid, n = h[:4], struct.unpack("<I", h[4:])[0]
        if cid == b"fmt ":
            fmt = fh.read(n)
            rate, align = struct.unpack("<I", fmt[4:8])[0], struct.unpack("<H", fmt[12:14])[0]
            fh.seek(n % 2, 1)
        elif cid == b"data":
            if not rate or not align:
                raise SeekError("WAV without a format")
            frames = min(int(seconds * rate), max(0, n // align - 1))
            return fh.tell() + frames * align, frames / rate
        else:
            fh.seek(n + n % 2, 1)


def _ieee_extended(b: bytes) -> float:
    exp = ((b[0] & 0x7F) << 8) | b[1]
    mant = int.from_bytes(b[2:10], "big")
    return mant * 2.0 ** (exp - 16383 - 63) if exp or mant else 0.0


def _aiff_byte_at(fh, size: int, seconds: float) -> tuple[int, float]:
    fh.seek(12)
    channels = bits = 0
    rate = 0.0
    while True:
        h = fh.read(8)
        if len(h) < 8:
            raise SeekError("no sound data chunk")
        cid, n = h[:4], struct.unpack(">I", h[4:])[0]
        if cid == b"COMM":
            comm = fh.read(n)
            channels, bits, rate = struct.unpack(">h", comm[0:2])[0], struct.unpack(">h", comm[6:8])[0], _ieee_extended(comm[8:18])
            fh.seek(n % 2, 1)
        elif cid == b"SSND":
            offset = struct.unpack(">I", fh.read(4))[0]
            fh.read(4)
            if not rate or not channels:
                raise SeekError("AIFF without a format")
            align = channels * ((bits + 7) // 8)
            frames = min(int(seconds * rate), max(0, (n - 8 - offset) // align - 1))
            return fh.tell() + offset + frames * align, frames / rate
        else:
            fh.seek(n + n % 2, 1)


def byte_at(path: Path, seconds: float, duration: float = 0.0) -> tuple[int, float]:
    """(byte offset to start sending from, the time there) for `seconds` into the file. Raises SeekError (a damaged file
    too), OSError."""
    size = path.stat().st_size
    ext = path.suffix.lower()
    readers = {".flac": _flac_byte_at, ".wav": _wav_byte_at, ".aif": _aiff_byte_at, ".aiff": _aiff_byte_at}
    if ext not in readers and ext != ".mp3":
        raise SeekError(f"no time seek for {ext} files")
    with path.open("rb") as fh:
        try:
            if ext == ".mp3":
                return _mp3_byte_at(fh, size, seconds, duration)
            return readers[ext](fh, size, seconds)
        except (struct.error, IndexError, ZeroDivisionError, OverflowError) as e:
            raise SeekError(f"{path.name} cannot be read for seeking: {e}") from e


# ── seeks wax-player sent to a renderer, for its next byte request ──
# The Evo picks the byte of a seek itself (from the seek table) and gets lost where the table entries are close together:
# in a long silence a seek to 10:17 asked for the bytes of 16:00. wax-player knows the time it asked for: the next range
# request for that file, just after the seek, is answered from the frame of that time instead (Content-Range says so).

_hints: dict[int, tuple[float, float]] = {}  # track id -> (target seconds, when): set by the player, taken by the media server
_hints_lock = threading.Lock()
HINT_SECONDS = 8.0
TOLERANCE_SECONDS = 3.0


def hint(track_id: int, seconds: float) -> None:
    with _hints_lock:
        _hints[track_id] = (seconds, time.time())


def drop_hint(track_id: int) -> None:
    """The seek was not sent after all (the device refused it)."""
    with _hints_lock:
        _hints.pop(track_id, None)


def take_hint(track_id: int) -> float | None:
    """The time of a seek sent for this track a moment ago (once)."""
    with _hints_lock:
        h = _hints.pop(track_id, None)
    return h[0] if h and time.time() - h[1] < HINT_SECONDS else None


def time_of_byte(path: Path, offset: int) -> float | None:
    """The time of the first frame at or after a byte (FLAC only), to see where a renderer's request would land.
    Raises SeekError (a damaged file), OSError."""
    if path.suffix.lower() != ".flac":
        return None
    size = path.stat().st_size
    with path.open("rb") as fh:
        try:
            first, rate, total, _minbs, maxbs = _flac_info(fh)
            found = _flac_first_frame_after(fh, max(offset, first), size, maxbs, total) if maxbs else None
        except (struct.error, IndexError) as e:
            raise SeekError(f"{path.name} cannot be read for seeking: {e}") from e
    return found[1] / rate if found and rate else None
