#!/usr/bin/env python3
"""The files a release carries for wax-player to update itself (docs/self-update.md), used by release.yml and the tests.

  make_release.py 0.10.1 OUT --key KEY.pem     OUT/wax-player-0.10.1.zip, release.json and release.json.sig, from the commit checked out,
                                               then checked with the launcher's own code and the public key in launcher/
  make_release.py --runtime-files              writes launcher/runtime.json's list again, after a decision: does "runtime" go up?

launcher/runtime.json: "runtime" is what an image offers the app's code (Python, ffmpeg, Debian packages, how the launcher and the
server talk). It goes up by one when the app's code needs an image made after the change: the page then says that a new image is needed.
"""

from __future__ import annotations

import argparse
import hashlib
import io
import json
import subprocess
import sys
import tarfile
import tempfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))

from launcher import launcher  # noqa: E402

RUNTIME = ROOT / "launcher" / "runtime.json"
IMAGE_FILES = ("Dockerfile", "docker-entrypoint.sh", "launcher/launcher.py")


def runtime_files() -> dict[str, str]:
    return {n: launcher.sha256((ROOT / n).read_bytes()) for n in IMAGE_FILES}


def app_files(ref: str = "HEAD") -> dict[str, bytes]:
    """The app's code in a commit: never a file that is only on this disk."""
    tar = subprocess.run(["git", "archive", "--format=tar", ref, "server.py", "server", "static"], cwd=ROOT, capture_output=True, check=True).stdout
    files = {}
    with tarfile.open(fileobj=io.BytesIO(tar)) as t:
        for m in t.getmembers():
            if m.isdir():
                continue
            if not m.isfile():
                raise SystemExit(f"{m.name} is not a plain file")
            files[m.name] = t.extractfile(m).read()
    return files


def make(files: dict[str, bytes], version: str, out: Path, runtime: int) -> None:
    """The zip and release.json, the same bytes for the same files."""
    out.mkdir(parents=True, exist_ok=True)
    archive = out / f"wax-player-{version}.zip"
    with zipfile.ZipFile(archive, "w", zipfile.ZIP_DEFLATED) as z:
        for name in sorted(files):
            z.writestr(zipfile.ZipInfo(name, (2020, 1, 1, 0, 0, 0)), files[name], zipfile.ZIP_DEFLATED)
    data = archive.read_bytes()
    listed = {
        "app": "wax-player",
        "version": version,
        "runtime": runtime,
        "zip": {"size": len(data), "sha256": hashlib.sha256(data).hexdigest()},
        "files": {n: launcher.sha256(files[n]) for n in sorted(files)},
    }
    raw = (json.dumps(listed, indent=1) + "\n").encode()
    if len(raw) > launcher.MAX_LIST:
        raise SystemExit("release.json is bigger than the launcher accepts")
    launcher.read_list(raw)  # names and sizes the launcher takes
    (out / "release.json").write_bytes(raw)


def sign(out: Path, key: Path) -> None:
    subprocess.run(["openssl", "dgst", "-sha256", "-sign", str(key), "-out", str(out / "release.json.sig"), str(out / "release.json")], check=True)


def check(out: Path, version: str, keys: Path, runtime: int) -> None:
    """As the launcher will: the signature, the list, the zip unpacked."""
    if not launcher.signed(keys, out):
        raise SystemExit("the signature does not match launcher/release-key.pub: is RELEASE_SIGNING_KEY its other half?")
    listed = launcher.read_list((out / "release.json").read_bytes())
    with tempfile.TemporaryDirectory() as t:
        folder = Path(t) / "new"
        folder.mkdir()
        launcher.unpack(out / f"wax-player-{version}.zip", listed["files"], folder)
        for n in ("release.json", "release.json.sig"):
            (folder / n).write_bytes((out / n).read_bytes())
        if not launcher.whole(keys, folder, version, runtime):
            raise SystemExit("the launcher would not take this release")


def main() -> None:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("version", nargs="?")
    p.add_argument("out", nargs="?", type=Path)
    p.add_argument("--key", type=Path)
    p.add_argument("--runtime-files", action="store_true")
    a = p.parse_args()
    if a.runtime_files:
        d = json.loads(RUNTIME.read_text()) if RUNTIME.is_file() else {"runtime": 1}
        RUNTIME.write_text(json.dumps({"runtime": d["runtime"], "files": runtime_files()}, indent=2) + "\n")
        print(f"launcher/runtime.json written, runtime {d['runtime']}")
        return
    if not (a.version and a.out and a.key) or not launcher.parse(a.version):
        p.error("a version (X.Y.Z), a folder and --key are needed")
    runtime = json.loads(RUNTIME.read_text())["runtime"]
    make(app_files(), a.version, a.out, runtime)
    sign(a.out, a.key)
    check(a.out, a.version, ROOT / "launcher", runtime)
    for f in sorted(a.out.iterdir()):
        print(f"{f.stat().st_size:>8} {f.name}")


if __name__ == "__main__":
    main()
