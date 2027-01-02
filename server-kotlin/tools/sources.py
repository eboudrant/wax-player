"""The files of sources.txt: are they there, and are they the right ones?

sources.py check FOLDER GROUP...            exit 1 when one is missing or another one
sources.py fetch FOLDER GROUP...            brings those that are not there, with the internet
sources.py unpack FOLDER FILE INTO          one file, looked at first, into a new folder (what was there goes)"""

import hashlib
import shutil
import sys
import tarfile
import urllib.request
import zipfile
from pathlib import Path

LIST = [line.split() for line in (Path(__file__).parent / "sources.txt").read_text().splitlines() if line.strip() and not line.startswith("#")]


def right(path: Path, kind: str, want: str) -> bool:
    if not path.is_file():
        return False
    h = hashlib.new(kind.replace("sha3-", "sha3_"))
    with path.open("rb") as f:
        while piece := f.read(1 << 20):
            h.update(piece)
    return h.hexdigest() == want


def fetch(path: Path, kind: str, want: str, address: str) -> None:
    part = path.with_name(path.name + ".part")
    with urllib.request.urlopen(address, timeout=60) as r, part.open("wb") as f:
        if not r.url.startswith("https://"):
            raise OSError(f"{address} leads to another kind of address")
        shutil.copyfileobj(r, f, 1 << 20)
    if not right(part, kind, want):
        part.unlink()
        raise OSError(f"{address} is not the file it should be")
    part.rename(path)


def unpack(path: Path, into: Path) -> None:
    new = into.with_name(into.name + ".new")
    for old in (new, into):
        shutil.rmtree(old, ignore_errors=True)
    new.mkdir(parents=True)
    if path.suffix == ".zip":
        with zipfile.ZipFile(path) as z:
            z.extractall(new)
    else:
        with tarfile.open(path) as t:
            t.extractall(new, filter="tar")
    inside = list(new.iterdir())
    if len(inside) != 1:
        raise OSError(f"{path.name} holds {len(inside)} things, not one folder")
    inside[0].rename(into)
    new.rmdir()


def main(what: str, folder: str, *names: str) -> int:
    at = Path(folder)
    if what == "unpack":
        name, into = names
        kind, want = next((k, s) for _, f, k, s, *_ in LIST if f == name)
        if not right(at / name, kind, want):
            print(f"missing, or not the right file: {at / name}")
            return 1
        unpack(at / name, Path(into))
        return 0
    if what not in ("check", "fetch") or not names or set(names) - {g for g, *_ in LIST}:
        print(__doc__)
        return 2
    bad = 0
    at.mkdir(parents=True, exist_ok=True)
    for group, name, kind, want, address, *_ in LIST:
        if group not in names or right(at / name, kind, want):
            continue
        try:
            if what == "check":
                raise OSError("missing, or not the right file")
            print(f"fetches {name}", flush=True)
            fetch(at / name, kind, want, address)
        except OSError as e:
            print(f"{at / name}: {e}")
            bad = 1
    return bad


if __name__ == "__main__":
    sys.exit(main(*sys.argv[1:])) if len(sys.argv) > 3 else sys.exit(print(__doc__) or 2)
