"""The app's folder with the programs in it: make.py <app folder, as in a release> <out> --notices THIRD-PARTY.txt --credits credits.md --sums FILE... amd64=<program> arm64=<program>
Takes away the server's Python, packs the programs, writes their size, sum and oldest C library into server.py. The same bytes for the same programs.

--sums: what each machine that built them says ("<sha256>  amd64/server", a line each). A program goes in only when every file names
it with the sum it has here. A release takes two files at least: programs.txt beside this, whose sums were read before the commit, and what its own build
says (tools/make_release.py --programs). --one-machine says that this is none, and then one program is enough."""

import argparse
import hashlib
import lzma
import re
import zlib
from pathlib import Path

HERE = Path(__file__).resolve().parent
MACHINES = ["amd64", "arm64"]
MOST = 19 * 1024 * 1024  # bytes of an archive


def oldest_libc(data):
    """The newest version of the C library that the program asks for by name."""
    found = {tuple(map(int, m)) for m in re.findall(rb"\0GLIBC_(\d+)\.(\d+)(?:\.\d+)?(?=\0)", data)}
    if not found:
        raise SystemExit("a program does not say which C library it needs")
    return max(found)


def sums(text):
    """What a list of sums says: {"amd64/server": its sum}. A line with # is for people."""
    lines = [line.split() for line in text.splitlines() if line.strip() and not line.startswith("#")]
    if any(len(line) != 2 or not re.fullmatch("[0-9a-f]{64}", line[0]) for line in lines) or len({line[1] for line in lines}) != len(lines):
        raise SystemExit("a list of sums has a line that is none, or one file twice")
    return {name: sha256 for sha256, name in lines}


def packed(files, programs, told, notices, credits, one_machine=False):
    """The files of an update with the Kotlin server: {name: bytes}. `files`: those of the app in a commit; `programs`: {"amd64": its bytes}; `told`: lists of sums."""
    if len(told) < 2 and not one_machine:
        raise SystemExit("the sums of two machines are needed")
    if sorted(programs) != MACHINES and not one_machine:
        raise SystemExit("both programs are needed, amd64 and arm64: a server without its own would refuse the update")
    if len(notices) < 50_000 or b"[MISSING" in notices:
        raise SystemExit("the texts of what is inside the programs are not whole")
    out = {n: b for n, b in files.items() if n.startswith(("server/", "static/")) and not (n.startswith("server/") and n.endswith(".py"))}
    out |= {"static/THIRD-PARTY.txt": notices, "static/CREDITS.md": credits}
    lines = []
    for machine in sorted(programs):
        data = programs[machine]
        sha256 = hashlib.sha256(data).hexdigest()
        if any(t.get(f"{machine}/server") != sha256 for t in told):
            raise SystemExit(f"{machine}: not the program that every machine made ({sha256})")
        out[f"server/program/linux-{machine}.xz"] = lzma.compress(data, format=lzma.FORMAT_XZ, check=lzma.CHECK_CRC64, preset=6 | lzma.PRESET_EXTREME)
        lines.append(f'    "{machine}": ("linux-{machine}.xz", {len(data)}, "{sha256}", {oldest_libc(data)}),\n')
    text, n = re.subn(r"^PROGRAMS = \{\}$", lambda _: "PROGRAMS = {\n" + "".join(lines) + "}", (HERE / "server.py").read_text(), flags=re.M)
    assert n == 1
    out["server.py"] = text.encode()
    size = sum(len(zlib.compress(b, 9)) for b in out.values())
    if size > MOST:
        raise SystemExit(f"{size:,} bytes packed: the launcher in every image refuses an archive of more than 20 MB, and a release stops at 19")
    print("".join(lines), end="")
    print(len(out), "files,", sum(map(len, out.values())), "bytes,", size, "packed")
    return out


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
    files = {f.relative_to(a.app).as_posix(): f.read_bytes() for top in ("server", "static") for f in sorted((a.app / top).rglob("*")) if f.is_file() and "__pycache__" not in f.parts}
    programs = {m: Path(path).read_bytes() for m, _, path in (program.partition("=") for program in a.programs)}
    if len(programs) != len(a.programs):
        p.error("a machine is named twice")
    told = [sums(f.read_text()) for f in {f.resolve() for f in a.sums}]
    for name, data in packed(files, programs, told, a.notices.read_bytes(), a.credits.read_bytes(), a.one_machine).items():
        to = a.out / name
        to.parent.mkdir(parents=True, exist_ok=True)
        to.write_bytes(data)


if __name__ == "__main__":
    main()
