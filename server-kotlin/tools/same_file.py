"""Takes out of a finished Linux program what depends on the machine it was built on: same_file.py PROGRAM...

Two things differ between a Mac and Linux, and nothing that runs: the section .comment (the names of the compilers that built Kotlin's own libraries) and the linker's
build ID. The first is emptied, and the sections behind it move up; the second becomes the first 20 bytes of the SHA-256 of the file with zeros in its place.
What is loaded into memory keeps every byte and its place, but for those 20 and the number in the file's header that says where the table of sections is. Doing it
twice changes nothing."""

import hashlib
import struct
import sys
from pathlib import Path

HEAD, SECTION, SEGMENT = struct.Struct("<16sHHIQQQIHHHHHH"), struct.Struct("<IIQQQQIIQQ"), struct.Struct("<IIQQQQQQ")
ALLOC, NO_BITS, LOADED = 2, 8, 1  # SHF_ALLOC, SHT_NOBITS, PT_LOAD


def same(data: bytes) -> bytes:
    head = list(HEAD.unpack_from(data))
    if head[0][:6] != b"\x7fELF\x02\x01":
        raise ValueError("no 64-bit program for Linux")
    sections = [list(SECTION.unpack_from(data, head[6] + i * head[11])) for i in range(head[12])]
    names = data[sections[head[13]][4] :][: sections[head[13]][5]]
    name = [names[s[0] : names.index(b"\0", s[0])].decode() for s in sections]
    segments = [SEGMENT.unpack_from(data, head[5] + i * head[9]) for i in range(head[10])]
    loaded = max(s[2] + s[5] for s in segments if s[0] == LOADED)
    loaded = max([loaded, *(s[4] + s[5] for s in sections if s[2] & ALLOC and s[1] != NO_BITS)])

    out = bytearray(data[:loaded])
    behind = sorted((i for i, s in enumerate(sections) if s[1] not in (0, NO_BITS) and not s[2] & ALLOC), key=lambda i: (sections[i][4], i))
    if any(sections[i][4] < loaded for i in behind):
        raise ValueError("a section that is not loaded lies among those that are")
    for i in behind:
        s = sections[i]
        content = b"" if name[i] == ".comment" else data[s[4] : s[4] + s[5]]
        out += bytes(-len(out) % max(1, s[8]))
        s[4], s[5] = len(out), len(content)
        out += content
    for i, s in enumerate(sections):
        if s[1] == NO_BITS and not s[2] & ALLOC:
            s[4] = 0
    out += bytes(-len(out) % 8)
    head[6] = len(out)
    out += b"".join(SECTION.pack(*s) for s in sections)
    HEAD.pack_into(out, 0, *head)

    note = sections[name.index(".note.gnu.build-id")]
    sizes = struct.unpack_from("<III", out, note[4])
    if sizes != (4, 20, 3) or note[5] != 36:
        raise ValueError("the build ID is of another kind")
    at = note[4] + 16
    out[at : at + 20] = bytes(20)
    out[at : at + 20] = hashlib.sha256(out).digest()[:20]
    return bytes(out)


if __name__ == "__main__":
    for file in map(Path, sys.argv[1:]):
        file.write_bytes(same(file.read_bytes()))  # the file keeps its rights
