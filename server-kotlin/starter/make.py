"""The app's folder with the programs in it: make.py <app folder, as in a release> <out> --notices THIRD-PARTY.txt --credits credits.md --sums FILE... amd64=<program> arm64=<program>
Takes away the server's Python, packs the programs, writes their size, sum and oldest C library into server.py. The same bytes for the same programs.

--sums: what each machine that built them says ("<sha256>  amd64/server", a line each). A program goes in only when every file names
it with the sum it has here. A release takes two files at least, from two machines; --one-machine says that this is none, and then one program is enough."""

import argparse
import hashlib
import lzma
import re
import shutil
import zlib
from pathlib import Path

MOST = 19 * 1024 * 1024  # bytes of an archive


def oldest_libc(data):
    """The newest version of the C library that the program asks for by name."""
    found = {tuple(map(int, m)) for m in re.findall(rb"\0GLIBC_(\d+)\.(\d+)(?:\.\d+)?(?=\0)", data)}
    if not found:
        raise SystemExit("a program does not say which C library it needs")
    return max(found)


def main():
    p = argparse.ArgumentParser()
    p.add_argument("app", type=Path)
    p.add_argument("out", type=Path)
    p.add_argument("programs", nargs="+")
    p.add_argument("--notices", type=Path, required=True)
    p.add_argument("--credits", type=Path, required=True)
    p.add_argument("--sums", type=Path, action="append", required=True)
    p.add_argument("--one-machine", action="store_true")
    a = p.parse_args()
    if len({f.resolve() for f in a.sums}) < 2 and not a.one_machine:
        p.error("the sums of two machines are needed")
    machines = [program.partition("=")[0] for program in a.programs]
    if sorted(machines) != ["amd64", "arm64"] and not a.one_machine:
        p.error("both programs are needed, amd64 and arm64, each once: a server without its own would refuse the update")
    told = [dict(reversed(line.split(None, 1)) for line in f.read_text().splitlines() if line.strip()) for f in a.sums]
    notices = a.notices.read_text()
    if len(notices) < 50_000 or "[MISSING" in notices:
        raise SystemExit("the texts of what is inside the programs are not whole")
    out, here = a.out, Path(__file__).resolve().parent
    out.mkdir()
    for top in ("server", "static"):
        for f in sorted((a.app / top).rglob("*")):
            if f.is_file() and not (top == "server" and f.suffix == ".py") and "__pycache__" not in f.parts:
                to = out / f.relative_to(a.app)
                to.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(f, to)
    shutil.copyfile(a.notices, out / "static/THIRD-PARTY.txt")
    shutil.copyfile(a.credits, out / "static/CREDITS.md")
    (out / "server/program").mkdir()
    lines = []
    for program in sorted(a.programs):
        machine, _, path = program.partition("=")
        data = Path(path).read_bytes()
        sha256 = hashlib.sha256(data).hexdigest()
        if any(t.get(f"{machine}/server") != sha256 for t in told):
            raise SystemExit(f"{machine}: not the program that every machine made ({sha256})")
        packed = lzma.compress(data, format=lzma.FORMAT_XZ, check=lzma.CHECK_CRC64, preset=6 | lzma.PRESET_EXTREME)
        (out / f"server/program/linux-{machine}.xz").write_bytes(packed)
        lines.append(f'    "{machine}": ("linux-{machine}.xz", {len(data)}, "{sha256}", {oldest_libc(data)}),\n')
    text, n = re.subn(r"^PROGRAMS = \{\}$", lambda _: "PROGRAMS = {\n" + "".join(lines) + "}", (here / "server.py").read_text(), flags=re.M)
    assert n == 1
    (out / "server.py").write_text(text)
    files = [f for f in out.rglob("*") if f.is_file()]
    print("".join(lines), end="")
    packed = sum(len(zlib.compress(f.read_bytes(), 9)) for f in files)
    if packed > MOST:
        raise SystemExit(f"{packed:,} bytes packed: the launcher in every image refuses an archive of more than 20 MB, and a release stops at 19")
    print(len(files), "files,", sum(f.stat().st_size for f in files), "bytes,", packed, "packed")


main()
