"""The format of music that is made smaller while it plays (server/streamed.py): all that would change with another one is here.

MP3 at a constant 256 kbit/s. How long such a file is to the byte follows from the number of samples, so its length can be said before the first
byte is made, and to a client it is a file like any other. The first frame says how much silence the encoder put at both ends: players
leave it out, so albums without gaps stay so. Another format needs the same: a size known before, and what stands at both ends."""

import math

KIND, ENDING = "audio/mpeg", ".mp3"
ENCODER = "libmp3lame"  # what ffmpeg must have
RECIPE = 1  # one more when the same music would give other bytes
BITS = 256_000  # a second
SAMPLES = 1152  # in a frame
BEFORE = 576  # samples of silence that the encoder puts before the music, as it writes them down; decoders know of 529 more
END = b"TAG" + bytes(124) + b"\xff"  # an empty tag of fixed size: some players look at the last 128 bytes before anything else
_RATES = {44_100: 0, 48_000: 1, 32_000: 2}


def rate(of: int | None) -> int:
    """Samples a second in the copy."""
    if of in _RATES:
        return of
    return 48_000 if of and of > 48_000 and of % 48_000 == 0 else 44_100


def frames(samples: int) -> int:
    return math.ceil((samples + SAMPLES) / SAMPLES)


def size(samples: int, hz: int) -> int:
    """Of the frames with music, in bytes. Some have one byte more, so that it comes out at the rate: LAME's own count, never the first one."""
    whole, rest = divmod(SAMPLES // 8 * BITS, hz)
    return frames(samples) * whole + math.ceil((frames(samples) - 1) * rest / hz)


def _crc(data: bytes) -> int:
    crc = 0
    for b in data:
        crc ^= b
        for _ in range(8):
            crc = crc >> 1 ^ (0xA001 if crc & 1 else 0)
    return crc


def start(samples: int, hz: int) -> bytes:
    """The first frame, without music: how many frames and bytes follow, where each hundredth begins, and the silence at both ends."""
    whole = SAMPLES // 8 * BITS // hz
    count, total = frames(samples), whole + size(samples, hz)
    after = count * SAMPLES - samples - BEFORE
    f = bytearray(b"\xff\xfb" + bytes((0xD0 | _RATES[hz] << 2, 0x40)) + bytes(32))  # 256 kbit/s, joint stereo
    f += b"Info" + (15).to_bytes(4) + count.to_bytes(4) + total.to_bytes(4) + bytes(i * 256 // 100 for i in range(100)) + bytes(4)
    f += b"LAME3.100" + bytes((1, 0)) + bytes(8) + bytes((0, 255)) + (BEFORE << 12 | after).to_bytes(3) + bytes(4) + total.to_bytes(4) + bytes(2)
    f += _crc(f).to_bytes(2)
    return bytes(f).ljust(whole, b"\0")


def how(samples: int, hz: int) -> list[str]:
    """For ffmpeg: exactly so many samples, also from a file that says something else, and nothing around the frames."""
    exact = f"aresample={hz},apad=whole_len={samples},atrim=end_sample={samples}"
    made = ["-af", exact, "-ac", "2", "-c:a", ENCODER, "-b:a", str(BITS), "-abr", "0", "-joint_stereo", "1", "-fflags", "+bitexact", "-flags:a", "+bitexact"]
    return [*made, "-write_xing", "0", "-id3v2_version", "0", "-write_id3v1", "0", "-f", "mp3"]
