"""What a music file says about itself, read by Python alone, for a program that has no ffprobe (server/media.py, `by`): FLAC, MP3, M4A, WAV and
AIFF. The answer has the shape of ffprobe's, so that tags.parse_probe stays as it is, and the picture inside comes as it is, never opened here.

A stranger may have made the file. Each size that it names is looked at before that much is read or kept (MOST), and there is an end to the bytes,
the pieces and the time of one file (_File). It is only read, by the name we have, and what is wrong with it is `No`, nothing else."""

import re
import struct
import time
from collections.abc import Iterator
from pathlib import Path

MOST = 20_000_000  # bytes of one piece: a picture is the largest that is wanted
INDEX = 40_000_000  # of an M4A: its table of all pieces, and the picture
ALL = 64_000_000  # of one file, all that is read
PIECES = 50_000  # looked at in one file
SECONDS = 5.0  # for one file
LONGEST = 360_000.0  # seconds of sound that one may say it has
TEXT = 100_000
GENRES = dict(
    enumerate(
        (
            "Blues,Classic Rock,Country,Dance,Disco,Funk,Grunge,Hip-Hop,Jazz,Metal,New Age,Oldies,Other,Pop,R&B,Rap,Reggae,Rock,Techno,"
            "Industrial,Alternative,Ska,Death Metal,Pranks,Soundtrack,Euro-Techno,Ambient,Trip-Hop,Vocal,Jazz+Funk,Fusion,Trance,Classical,"
            "Instrumental,Acid,House,Game,Sound Clip,Gospel,Noise,AlternRock,Bass,Soul,Punk,Space,Meditative,Instrumental Pop,"
            "Instrumental Rock,Ethnic,Gothic,Darkwave,Techno-Industrial,Electronic,Pop-Folk,Eurodance,Dream,Southern Rock,Comedy,Cult,"
            "Gangsta,Top 40,Christian Rap,Pop/Funk,Jungle,Native American,Cabaret,New Wave,Psychadelic,Rave,Showtunes,Trailer,Lo-Fi,Tribal,"
            "Acid Punk,Acid Jazz,Polka,Retro,Musical,Rock & Roll,Hard Rock,Folk,Folk-Rock,National Folk,Swing,Fast Fusion,Bebob,Latin,"
            "Revival,Celtic,Bluegrass,Avantgarde,Gothic Rock,Progressive Rock,Psychedelic Rock,Symphonic Rock,Slow Rock,Big Band,Chorus,"
            "Easy Listening,Acoustic,Humour,Speech,Chanson,Opera,Chamber Music,Sonata,Symphony,Booty Bass,Primus,Porn Groove,Satire,"
            "Slow Jam,Club,Tango,Samba,Folklore,Ballad,Power Ballad,Rhythmic Soul,Freestyle,Duet,Punk Rock,Drum Solo,A Cappella,Euro-House,"
            "Dance Hall,"
            "Goa,Drum & Bass,Club-House,Hardcore Techno,Terror,Indie,BritPop,Punk,Polsk Punk,Beat,Christian Gangsta Rap,Heavy Metal,Black Metal,"
            "Crossover,Contemporary Christian,Christian Rock,Merengue,Salsa,Thrash Metal,Anime,JPop,Synthpop,Abstract,Art Rock,Baroque,Bhangra,"
            "Big Beat,Breakbeat,Chillout,Downtempo,Dub,EBM,Eclectic,Electro,Electroclash,Emo,Experimental,Garage,Global,IDM,Illbient,Industro-Goth,"
            "Jam Band,Krautrock,Leftfield,Lounge,Math Rock,New Romantic,Nu-Breakz,Post-Punk,Post-Rock,Psytrance,Shoegaze,Space Rock,Trop Rock,"
            "World Music,Neoclassical,Audiobook,Audio Theatre,Neue Deutsche Welle,Podcast,Indie Rock,G-Funk,Dubstep,Garage Rock,Psybient"
        ).split(",")
    )
)  # by the number that the old tags have
FRAMES = {
    "TIT2": "title", "TT2": "title",
    "TPE1": "artist", "TP1": "artist",
    "TALB": "album", "TAL": "album",
    "TPE2": "album_artist", "TP2": "album_artist",
    "TRCK": "track", "TRK": "track",
    "TPOS": "disc", "TPA": "disc",
    "TDRC": "date",
    "TYER": "year", "TYE": "year", "TDRL": "year",
    "TCON": "genre", "TCO": "genre",
}  # fmt: skip
ATOMS = {b"\xa9nam": "title", b"\xa9ART": "artist", b"\xa9alb": "album", b"aART": "album_artist", b"\xa9day": "date", b"\xa9gen": "genre"}
INFO = {b"INAM": "title", b"IART": "artist", b"IPRD": "album", b"ICRD": "date", b"IGNR": "genre", b"IPRT": "track", b"ITRK": "track"}


OWN = {"replaygain_album_gain": "replaygain_album_gain", "album artist": "album_artist", "albumartist": "album_artist"}  # frames with a name of their own
LATIN = re.compile(rb"[A-Z0-9]{4}")


class No(Exception):
    """This is no music file that can be read."""


class _File:
    """One that is read, with an end to everything."""

    def __init__(self, f):
        self.f, self.end = f, f.seek(0, 2)
        self._read, self._pieces, self._until = 0, 0, time.monotonic() + SECONDS
        self.seek, self.tell = f.seek, f.tell
        f.seek(0)

    def piece(self) -> None:
        """Before each step of a way that the file itself decides on."""
        self._pieces += 1
        if self._pieces > PIECES or time.monotonic() > self._until:
            raise No("it does not end")

    def some(self, n: int) -> bytes:
        """At most `n` bytes: fewer at the end."""
        self.piece()
        b = self.f.read(max(0, min(n, INDEX)))
        self._read += len(b)
        if self._read > ALL:
            raise No("too large")
        return b

    def take(self, n: int, most: int = MOST) -> bytes:
        if not 0 <= n <= most or n > self.end:
            raise No("too large")
        b = self.some(n)
        if len(b) != n:
            raise No("it breaks off")
        return b


def _words(kind: int, b: bytes) -> list[str]:
    how = {0: "latin-1", 1: "utf-16", 2: "utf-16-be", 3: "utf-8"}.get(kind, "latin-1")
    if kind in (1, 2):
        b = b[: len(b) // 2 * 2]
    return [w.strip("\ufeff \t\r\n") for w in b[:TEXT].decode(how, "replace").split("\0")]


def _text(kind: int, b: bytes) -> str:
    return _words(kind, b)[0]  # the first of several


def _sync(b: bytes) -> int:
    return b[0] << 21 | b[1] << 14 | b[2] << 7 | b[3]


def _size(b: bytes, at: int) -> int:
    """Of a frame in an ID3v2.4 tag. Some programs wrote it as in 2.3: that one counts when only then another frame follows, or the end."""
    here = b[at + 4 : at + 8]
    right, old = _sync(here), int.from_bytes(here)

    def follows(size: int) -> bool:
        after = b[at + 10 + size : at + 14 + size]
        return len(b) == at + 10 + size or after[:1] == b"\0" or LATIN.fullmatch(after) is not None

    return old if max(here) > 127 or (right != old and not follows(right) and follows(old)) else right


def _id3(f: _File, b: bytes, tags: dict, found: dict) -> None:
    """The frames of an ID3v2 tag: `b` begins with its ten bytes."""
    kind, flags, b = b[3], b[5], b[10:]
    apart = flags & 0x80  # each FF has a zero behind it
    if apart and kind < 4:
        b = b.replace(b"\xff\x00", b"\xff")
    at = 0
    if flags & 0x40 and kind > 2 and len(b) >= 4:
        at = _sync(b) if kind == 4 else 4 + int.from_bytes(b[:4])
    head = 6 if kind == 2 else 10
    while at + head <= len(b) and b[at] != 0:
        f.piece()
        name = b[at : at + head - (3 if kind == 2 else 6)].decode("latin-1")
        size = int.from_bytes(b[at + 3 : at + 6]) if kind == 2 else _size(b, at) if kind == 4 else int.from_bytes(b[at + 4 : at + 8])
        more = b[at + 9] if kind > 2 else 0
        said, at = b[at + head : at + head + size], at + head + size
        if kind == 3:
            said, locked = said[1:] if more & 0x20 else said, more & 0xC0
        else:
            said, locked = said[(more >> 6 & 1) + 4 * (more & 1) :], more & 0x0C  # a group's letter, the length once more
            if kind == 4 and (apart or more & 0x02):
                said = said.replace(b"\xff\x00", b"\xff")
        if not said or locked:  # or packed
            continue
        if name in FRAMES:
            tags.setdefault(FRAMES[name], _text(said[0], said[1:]))
        elif name in ("APIC", "PIC") and "picture" not in found:
            wide = 2 if said[0] in (1, 2) else 1
            from_ = 4 if name == "PIC" else said.index(b"\0", 1) + 1 if b"\0" in said[1:] else len(said)
            end = from_ + 1  # behind it a few words, in one or two bytes a letter
            while end < min(len(said), 2000) and said[end : end + wide] != bytes(wide):
                end += wide
            found["picture"] = said[end + wide :]
        elif name in ("TXXX", "TXX"):
            words = _words(said[0], said[1:1000])
            if len(words) > 1 and words[0].lower() in OWN:
                tags.setdefault(OWN[words[0].lower()], words[1])
    if m := re.match(r"(?:\((\d{1,3})\)(.*)|(\d{1,3})$)", tags.get("genre", "")):
        tags["genre"] = m[2] or GENRES.get(int(m[1] or m[3]), tags["genre"])


def _flac(f: _File, tags: dict, found: dict, picture: bool) -> dict:
    last, about = False, {}
    while not last:
        h = f.take(4)
        last, kind, size = h[0] >> 7, h[0] & 127, int.from_bytes(h[1:])
        if kind == 6 and not picture:
            found["picture"] = found.get("picture") or size > 32  # its words alone are as long: there is something in it
            f.seek(size, 1)
            continue
        if kind in (0, 4, 6):
            b = f.take(size)
        else:
            f.seek(size, 1)
            continue
        if kind == 0 and size >= 18:
            v = int.from_bytes(b[10:18])
            rate, samples = v >> 44, v & (1 << 36) - 1
            about = {
                "codec_name": "flac",
                "sample_rate": rate,
                "channels": (v >> 41 & 7) + 1,
                "bits_per_raw_sample": (v >> 36 & 31) + 1,
                "duration": samples / rate if rate else 0,
            }
        elif kind == 4:
            at = 4 + int.from_bytes(b[:4], "little")
            count, at = int.from_bytes(b[at : at + 4], "little"), at + 4
            for _ in range(min(count, 10_000)):
                n = int.from_bytes(b[at : at + 4], "little")
                name, eq, value = b[at + 4 : at + 4 + min(n, TEXT)].decode("utf-8", "replace").partition("=")
                at += 4 + n
                name = {"tracknumber": "track", "discnumber": "disc", "albumartist": "album_artist"}.get(name.lower(), name.lower())
                if eq and value and len(before := tags.get(name, "")) < TEXT:
                    tags[name] = f"{before};{value}" if before else value  # said twice: both, as ffprobe says it
                if at >= len(b):
                    break
        elif kind == 6 and "picture" not in found:
            at = 4
            for _ in range(2):
                at += 4 + int.from_bytes(b[at : at + 4])
            found["picture"] = b[at + 20 : at + 20 + int.from_bytes(b[at + 16 : at + 20])]
    return about


RATES = {3: (44100, 48000, 32000), 2: (22050, 24000, 16000), 0: (11025, 12000, 8000)}
KBITS = {True: (0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320), False: (0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)}


def _mp3(f: _File, begin: int, end: int) -> dict:
    f.seek(begin)
    b = f.some(8_000)  # mostly it begins at once
    while b and not b.strip(b"\0") and f.tell() - begin < MOST:  # room that was left behind the tag
        begin += len(b)
        b = f.some(200_000)
    try:
        return _first(b, begin, end)
    except No:
        return _first(b + f.some(192_000), begin, end)


def _first(b: bytes, begin: int, end: int) -> dict:
    for at in range(len(b) - 200):
        if b[at] != 0xFF or b[at + 1] & 0xE6 != 0xE2:  # layer III only
            continue
        kind, k, r = b[at + 1] >> 3 & 3, b[at + 2] >> 4, b[at + 2] >> 2 & 3
        if kind == 1 or k in (0, 15) or r == 3:
            continue
        rate, kbits, mono, each = RATES[kind][r], KBITS[kind == 3][k], b[at + 3] >> 6 == 3, 1152 if kind == 3 else 576
        size = each // 8 * kbits * 1000 // rate + (b[at + 2] >> 1 & 1)
        after = b[at + size : at + size + 2]
        if len(after) == 2 and (after[0] != 0xFF or after[1] & 0xFE != b[at + 1] & 0xFE):
            continue
        x = at + 4 + ((17 if mono else 32) if kind == 3 else (9 if mono else 17))
        count, cut = 0, 0
        if b[x : x + 4] in (b"Xing", b"Info") and b[x + 7] & 1:
            count = int.from_bytes(b[x + 8 : x + 12])
            lame = x + 8 + 4 * bin(b[x + 7] & 3).count("1") + (100 if b[x + 7] & 4 else 0) + (4 if b[x + 7] & 8 else 0)
            if b[lame : lame + 4] in (b"LAME", b"Lavf", b"Lavc"):
                v = int.from_bytes(b[lame + 21 : lame + 24])
                cut = (v >> 12) + (v & 4095)
        elif b[at + 36 : at + 40] == b"VBRI":
            count = int.from_bytes(b[at + 50 : at + 54])
        long = (count * each - cut) / rate if count else (end - begin - at) * 8 / (kbits * 1000)
        return {"codec_name": "mp3", "sample_rate": rate, "channels": 1 if mono else 2, "duration": max(0, long), "guessed": not count}
    raise No("no MP3")


def _boxes(f: _File, b: memoryview) -> Iterator[tuple[bytes, memoryview]]:
    at = 0
    while at + 8 <= len(b):
        f.piece()
        size = int.from_bytes(b[at : at + 4])
        if size < 8:
            return
        yield bytes(b[at + 4 : at + 8]), b[at + 8 : at + size]  # no copy: they lie one in the other
        at += size


def _inside(f: _File, b: memoryview, *names: bytes) -> memoryview:
    for name in names:
        b = next((x for n, x in _boxes(f, b) if n == name), memoryview(b""))
    return b


def _mp4a(esds: bytes) -> str:
    """What an `mp4a` holds, by the number deep in its description: mostly AAC, seldom an MP3."""
    at = 4
    for tag, skip in ((3, 3), (4, 0)):
        if esds[at : at + 1] != bytes((tag,)):
            return "aac"
        at += 1
        while esds[at] & 0x80:
            at += 1
        at += 1 + skip
    return {0x69: "mp3 in mp4", 0x6B: "mp3 in mp4"}.get(esds[at], "aac")


def _m4a(f: _File, end: int, tags: dict, found: dict) -> dict:
    f.seek(0)
    moov = memoryview(b"")
    while f.tell() + 8 <= end and not moov:
        h = f.take(8)
        size = int.from_bytes(h[:4])
        rest = int.from_bytes(f.take(8)) - 16 if size == 1 else size - 8
        if h[4:] == b"moov":
            moov = memoryview(f.take(rest, INDEX))
        elif size == 0 or rest < 0:
            break
        else:
            f.seek(rest, 1)
    for name, trak in _boxes(f, moov):
        if name == b"trak" and _inside(f, trak, b"mdia", b"hdlr")[8:12] == b"soun":
            mdhd, stsd = _inside(f, trak, b"mdia", b"mdhd"), _inside(f, trak, b"mdia", b"minf", b"stbl", b"stsd")
            scale, long = struct.unpack(">IQ", mdhd[20:32]) if mdhd[0] else struct.unpack(">II", mdhd[12:20])
            kind = bytes(stsd[12:16])
            esds = bytes(_inside(f, stsd[44:], b"esds"))
            about = {
                "codec_name": _mp4a(esds) if kind == b"mp4a" else kind.decode("latin-1").strip(),
                "channels": int.from_bytes(stsd[32:34]),
                "sample_rate": int.from_bytes(stsd[40:42]) or scale,
                "duration": long / scale,
            }
            if kind == b"alac" and (own := _inside(f, stsd[44:], b"alac")):
                about.update(bits_per_raw_sample=own[9], channels=own[13], sample_rate=int.from_bytes(own[24:28]))
            break
    else:
        raise No("no sound")
    for name, b in _boxes(f, _inside(f, moov, b"udta", b"meta")[4:]):
        for atom, x in _boxes(f, b) if name == b"ilst" else ():
            data = _inside(f, x, b"data")[8:]
            if atom in ATOMS:
                tags.setdefault(ATOMS[atom], bytes(data[:TEXT]).decode("utf-8", "replace"))
            elif atom in (b"trkn", b"disk") and len(data) >= 4:
                tags["track" if atom == b"trkn" else "disc"] = str(int.from_bytes(data[2:4]))
            elif atom == b"gnre" and len(data) >= 2:
                tags.setdefault("genre", GENRES.get(int.from_bytes(data[:2]) - 1, ""))
            elif atom == b"covr" and data:
                found.setdefault("picture", bytes(data))
    return about


# how the sound of an AIFF is written: the kind, and the bits when they are not what the file says
AIFC = {
    b"NONE": "s{}be",
    b"twos": "s{}be",
    b"sowt": "s{}le",
    b"fl32": "f32be",
    b"FL32": "f32be",
    b"fl64": "f64be",
    b"FL64": "f64be",
    b"in24": "s24be",
    b"in32": "s32be",
}


def _pieces(f: _File, begin: int, end: int, big: bool, tags: dict, found: dict) -> dict:
    """WAV and AIFF: pieces with a name and a size."""
    order, about, f_at, long, later = "big" if big else "little", {}, begin + 12, 0, {}
    while f_at + 8 <= end:
        f.seek(f_at)
        head = f.take(8)
        name, size = head[:4], int.from_bytes(head[4:], order)
        f_at += 8 + size + (size & 1)
        if name == b"fmt " and size >= 16:
            kind, ch, rate, per, _, bits = struct.unpack("<HHIIHH", f.take(16))
            if kind == 0xFFFE and size >= 26:
                kind = int.from_bytes(f.take(10)[8:], "little")
            if kind not in (1, 3):
                raise No("packed in another way")
            about |= {
                "codec_name": f"pcm_{'f' if kind == 3 else 'u' if bits == 8 else 's'}{bits}le",
                "channels": ch,
                "sample_rate": rate,
                "bits_per_sample": bits,
            }
            about["per"] = per
        elif name == b"data" and about.get("per"):
            here = end - f.tell()
            size = long if size == 0xFFFFFFFF and long else size
            about["duration"] = min(size, here) / about["per"]
            f_at = max(f_at, begin + 12) if size <= here else end  # behind a sound of more than 4 GB nothing is looked for
        elif name == b"ds64" and size >= 16:
            long = int.from_bytes(f.take(16)[8:], "little")
        elif name == b"COMM" and size >= 18:
            ch, n, bits, e, m = struct.unpack(">hIhHQ", f.take(18))
            rate = round(m * 2.0 ** (e - 16383 - 63)) if 16383 <= e < 16383 + 32 else 0
            how = AIFC.get(f.take(4)) if size >= 22 else "s{}be"
            if not how:
                raise No("packed in another way")
            about |= {
                "codec_name": f"pcm_{how.format(bits)}",
                "channels": ch,
                "sample_rate": rate,
                "bits_per_sample": bits,
                "duration": n / rate if rate else 0,
            }
        elif big and name in (b"NAME", b"AUTH"):
            later["title" if name == b"NAME" else "artist"] = f.take(min(size, TEXT)).split(b"\0")[0].decode("utf-8", "replace").strip()
        elif name in (b"ID3 ", b"id3 ") and 10 < size <= MOST:
            _id3(f, f.take(size), tags, found)
        elif name == b"LIST" and 4 < size <= MOST and f.take(4) == b"INFO":
            b, at = f.take(size - 4), 0
            while at + 8 <= len(b):
                f.piece()
                n = int.from_bytes(b[at + 4 : at + 8], "little")
                if b[at : at + 4] in INFO:
                    said = b[at + 8 : at + 8 + min(n, TEXT)].split(b"\0")[0]
                    try:
                        tags.setdefault(INFO[b[at : at + 4]], said.decode())
                    except UnicodeDecodeError:
                        tags.setdefault(INFO[b[at : at + 4]], said.decode("latin-1"))
                at += 8 + n + (n & 1)
    about.pop("per", None)
    for name, said in later.items():
        tags.setdefault(name, said)
    return about


def read(path: Path, picture: bool = True) -> tuple[dict, bytes]:
    """(what ffprobe would say, the picture inside or b""). `picture`: False when only the words are wanted: a FLAC's is jumped over then."""
    tags: dict[str, str] = {}
    found: dict[str, bytes] = {}
    try:
        with open(path, "rb") as opened:
            f = _File(opened)
            end = f.end
            h = f.take(12)
            begin = 0
            for _ in range(5):  # some files have two
                if h[:3] != b"ID3":
                    break
                size = 10 + _sync(h[6:10])
                f.seek(begin)
                _id3(f, f.take(min(size, end - begin, MOST)), tags, found)  # of a larger one its beginning
                begin += size
                f.seek(begin)
                h = f.some(12)
            if h[:4] == b"fLaC":
                f.seek(begin + 4)
                about = _flac(f, tags, found, picture)
            elif h[:4] in (b"RIFF", b"RF64") and h[8:] == b"WAVE":
                about = _pieces(f, begin, end, False, tags, found)
            elif h[:4] == b"FORM" and h[8:] in (b"AIFF", b"AIFC"):
                about = _pieces(f, begin, end, True, tags, found)
            elif h[4:8] == b"ftyp":
                about = _m4a(f, end, tags, found)
            else:
                about = _mp3(f, begin, end)
                f.seek(max(0, end - 128))
                t = f.some(128)
                if t[:3] == b"TAG" and not tags:  # the old kind counts only alone, as with ffprobe
                    for name, a, b in (("title", 3, 33), ("artist", 33, 63), ("album", 63, 93), ("date", 93, 97)):
                        if said := t[a:b].split(b"\0")[0].decode("latin-1").strip():
                            tags.setdefault(name, said)
                    if t[125] == 0 and t[126]:
                        tags.setdefault("track", str(t[126]))
                    if t[127] in GENRES:
                        tags.setdefault("genre", GENRES[t[127]])
    except No:
        raise
    except Exception as e:  # noqa: BLE001 - whatever a broken file leads to
        raise No(e.__class__.__name__) from None
    if not about.get("sample_rate") or not about.get("channels"):
        raise No("no sound")
    guessed = about.pop("guessed", False)  # the length, from the first piece's bit rate, or not said at all: the decoder knows better
    streams = [{"codec_type": "audio", **about}]
    if found.get("picture"):
        streams.append({"codec_type": "video", "disposition": {"attached_pic": 1}})
    seconds = about.get("duration", 0)
    if not 0 <= seconds <= LONGEST:
        seconds = 0  # as it stands there it is nonsense
    guessed = guessed or not seconds
    said = {"format": {"duration": seconds, "tags": {k: v for k, v in tags.items() if v}, "guessed": guessed}, "streams": streams}
    return said, (found.get("picture") or b"") if picture else b""
