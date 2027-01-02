#!/usr/bin/env python3
"""The files a release carries for wax-player to update itself (docs/self-update.md), used by release.yml and the tests.

  make_release.py 0.10.1 OUT --key KEY.pem     OUT/wax-player-0.10.1.zip, release.json and release.json.sig, from the commit checked out,
                                               then checked with the launcher's own code and the public key in launcher/
      --kind normal|urgent|manual              manual: a large change, never installed by itself (docs/auto-update.md)
      --previous FOLDER                        release.json and release.json.sig of the release before: its last large change is carried along,
                                               and the version has to be one of the two that can follow it (docs/version-names.md)
      --programs FOLDER                        with the Kotlin server: amd64/server, arm64/server, THIRD-PARTY.txt and sums.txt of this release's own build.
                                               Each has to be the one that server-kotlin/starter/programs.txt names in the commit. Without it: the Python server
      --unsigned                               in place of --key: the zip and release.json only, for the image that is tried before anything is signed
  make_release.py 26.1.1 OUT --image FOLDER    a folder to build the image from: the very files of OUT's zip, and the Dockerfile, the entry script and the
                                               launcher of the commit
  make_release.py 26.1.1 OUT --key KEY.pem --sign --expect SHA256
                                               signs what lies in OUT and checks it. SHA256: of release.json, noted when it was packed
  make_release.py 26.1.1 --title               "app-2026.1.1 (base-2026.1)", the title of its GitHub release
  make_release.py --base                       "base-2026.1", the name its image is also published under, and "base-2026.1.1" on a second line
                                               when that image has had a fix: the last line is the whole name
  make_release.py 26.1.1 --notes               the text of its GitHub release, from server/releases/ (docs/release-notes.md)
  make_release.py --runtime-files              writes launcher/runtime.json's list again, after a decision: does "runtime" go up?

launcher/runtime.json: "runtime" is what an image offers the app's code (Python, ffmpeg, Debian packages, how the launcher and the
server talk), the number the page calls Base. It goes up by one when the app's code needs an image made after the change. "fix" goes up
instead when the app can do without it, but a server that runs is worse off without it (docs/version-names.md): the page then says so.
"""

from __future__ import annotations

import argparse
import datetime
import hashlib
import importlib.util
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
from server import releasenotes, versions  # noqa: E402

RUNTIME = ROOT / "launcher" / "runtime.json"
STARTER = ROOT / "server-kotlin" / "starter"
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


def committed(*names: str, ref: str = "HEAD") -> dict[str, bytes]:
    """These files of a commit."""
    return {n: subprocess.run(["git", "show", f"{ref}:{n}"], cwd=ROOT, capture_output=True, check=True).stdout for n in names}


def with_programs(
    files: dict[str, bytes], folder: Path, starter: Path = STARTER, approved: bytes | None = None, notes: bytes | None = None
) -> dict[str, bytes]:
    """The app's files with the Kotlin server's programs in place of the Python server (server-kotlin/starter/make.py). Nothing in `folder` is trusted:
    each file has the sum that programs.txt names in the commit."""
    spec = importlib.util.spec_from_file_location("starter_make", starter / "make.py")
    maker = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(maker)
    if approved is None:
        approved = committed("server-kotlin/starter/programs.txt")["server-kotlin/starter/programs.txt"]
    ours, built = maker.sums(approved.decode()), maker.sums((folder / "sums.txt").read_text())
    if sorted(ours) != ["THIRD-PARTY.txt", "amd64/server", "arm64/server"]:
        raise SystemExit("server-kotlin/starter/programs.txt does not name both programs and their notices: no release with the Kotlin server")
    notices = (folder / "THIRD-PARTY.txt").read_bytes()
    if hashlib.sha256(notices).hexdigest() != ours["THIRD-PARTY.txt"]:
        raise SystemExit("THIRD-PARTY.txt is not the one that programs.txt names")
    programs = {m: (folder / m / "server").read_bytes() for m in maker.MACHINES}
    return maker.packed(files, programs, [ours, built], notices, notes or committed("docs/credits.md")["docs/credits.md"])


def has_programs(listed: dict) -> bool:
    return any(n.startswith("server/program/") for n in listed["files"])


def image_folder(out: Path, version: str, to: Path, rest: dict[str, bytes] | None = None) -> None:
    """What the image is built from: so it holds the same files as the update, and not once more those of a checkout."""
    listed = launcher.read_list((out / "release.json").read_bytes())
    to.mkdir(parents=True)
    launcher.unpack(out / f"wax-player-{version}.zip", listed["files"], to)
    names = subprocess.run(
        ["git", "ls-tree", "-r", "--name-only", "HEAD", "Dockerfile", ".dockerignore", "docker-entrypoint.sh", "launcher"],
        cwd=ROOT,
        capture_output=True,
        check=True,
        text=True,
    )
    for name, data in (rest or committed(*names.stdout.split("\n")[:-1])).items():
        (to / name).parent.mkdir(parents=True, exist_ok=True)
        (to / name).write_bytes(data)
    if wrong := [n for n in listed["files"] if launcher.sha256((to / n).read_bytes()) != listed["files"][n]]:
        raise SystemExit(f"not the files of the release: {', '.join(wrong[:5])}")
    for f in to.rglob("*"):
        f.chmod(0o755 if f.is_dir() or f.name == "docker-entrypoint.sh" else 0o644)  # the NAS user reads them


KINDS = ("normal", "urgent", "manual")


def large_change(version: str, kind: str, previous: Path | None, keys: Path) -> str:
    """The last large change up to this version ("manual_since"): a later release carries it, or a server that has not taken it yet would
    get it by itself with the next small fix. A release before these kinds says none: the first one after it counts as a large change."""
    if kind == "manual" or previous is None:
        return version
    if not launcher.signed(keys, previous):
        raise SystemExit("the release before this one could not be read: its signature is not good")
    d = launcher.read_list((previous / "release.json").read_bytes())
    if launcher.parse(d["version"]) >= launcher.parse(version):
        raise SystemExit(f"{version} is not later than the release before, {d['version']}")
    since = d.get("manual_since", version)
    if not launcher.parse(since) or launcher.parse(since) > launcher.parse(version):
        raise SystemExit(f"the release before this one names an impossible last large change: {since!r}")
    return since


def next_numbers(last: str, year: int) -> tuple[str, str]:
    """The two versions that can follow a release: (fixes only, something new). The year is that of the day, and its releases count from 1;
    a fix keeps the year of what it corrects."""
    y, release, fix = launcher.parse(last)
    year %= 100
    return f"{y}.{release}.{fix + 1}", f"{y}.{release + 1}.0" if y >= year else f"{year}.1.0"


def check_number(version: str, kind: str, last: str, year: int) -> None:
    """Servers install what is later by themselves: after a 62.2.0 typed for 26.2.0, no right number would ever be later."""
    fix, new = next_numbers(last, year)
    if version not in (fix, new):
        raise SystemExit(f"{version} cannot follow {last}: {fix} for fixes only, {new} with anything new")
    if version == fix and kind == "manual":
        raise SystemExit(f"a large change is not a fix: {new}, not {version}")


def check_server(before: dict, programs: bool, kind: str) -> None:
    """From one server to the other by itself: never. The first release with the programs is a large change, and none after it goes back unseen."""
    if programs != has_programs(before) and kind != "manual":
        raise SystemExit("this release has another server than the one before it (Python or Kotlin): only as a large change, --kind manual")


def title(version: str, runtime: int) -> str:
    return f"{versions.name(version)} ({base_names(runtime)[-1]})"


def base_names(runtime: int) -> list[str]:
    """The names of the image on Docker Hub: base-2026.1, and base-2026.1.1 too once it has had a fix."""
    fix = versions.base_fix(runtime)
    return [versions.base(runtime)] + ([versions.base(runtime, fix=fix)] if fix else [])


def check_notes(files: dict[str, bytes], version: str) -> None:
    """No release without notes a person can read: the app shows them, and the owner read them in the version's pull request."""
    name = f"server/releases/{version}.md"
    if name not in files:
        raise SystemExit(f"{name} is missing: what is new in {versions.name(version)}, for a person (docs/release-notes.md)")
    if wrong := releasenotes.problems(version, files[name].decode()):
        raise SystemExit(f"{name}: " + "; ".join(wrong))


def make(files: dict[str, bytes], version: str, out: Path, runtime: int, urgent: bool = False, manual_since: str = "") -> None:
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
        "base": versions.base(runtime).removeprefix("base-") if runtime in versions.BASES else "",  # for a page that does not know this image yet
        "urgent": urgent,
        "manual_since": manual_since or version,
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


def unchanged(out: Path, version: str, expected: str) -> None:
    """What lay there while the image was built and tried is what was packed: release.json by the sum that was noted then, and by it the zip."""
    raw = (out / "release.json").read_bytes()
    if hashlib.sha256(raw).hexdigest() != expected:
        raise SystemExit("release.json is not the one that was packed: nothing is signed")
    packed = json.loads(raw)["zip"]
    data = (out / f"wax-player-{version}.zip").read_bytes()
    if (len(data), hashlib.sha256(data).hexdigest()) != (packed["size"], packed["sha256"]):
        raise SystemExit("the zip is not the one that was packed: nothing is signed")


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
    p.add_argument("--kind", choices=KINDS, default="normal")
    p.add_argument("--previous", type=Path)
    p.add_argument("--title", action="store_true")
    p.add_argument("--base", action="store_true")
    p.add_argument("--notes", action="store_true")
    p.add_argument("--runtime-files", action="store_true")
    p.add_argument("--programs", type=Path)
    p.add_argument("--unsigned", action="store_true")
    p.add_argument("--sign", action="store_true")
    p.add_argument("--expect", default="")
    p.add_argument("--image", type=Path)
    a = p.parse_args()
    if a.runtime_files:
        d = json.loads(RUNTIME.read_text()) if RUNTIME.is_file() else {"runtime": 1}
        RUNTIME.write_text(json.dumps({"runtime": d["runtime"], "fix": d.get("fix", 0), "files": runtime_files()}, indent=2) + "\n")
        print(f"launcher/runtime.json written, runtime {d['runtime']}")
        return
    if a.base:
        print("\n".join(base_names(json.loads(RUNTIME.read_text())["runtime"])))
        return
    if a.title and launcher.parse(a.version):
        print(title(a.version, json.loads(RUNTIME.read_text())["runtime"]))
        return
    if a.notes and launcher.parse(a.version):
        check_notes(app_files(), a.version)
        print(releasenotes.for_github(a.version), end="")
        return
    if not (a.version and a.out and (a.key or a.unsigned or a.image)) or not launcher.parse(a.version):
        p.error("a version (X.Y.Z), a folder and --key are needed")
    if a.image:
        image_folder(a.out, a.version, a.image)
        return
    if a.sign:
        unchanged(a.out, a.version, a.expect)
        sign(a.out, a.key)
        check(a.out, a.version, ROOT / "launcher", json.loads(RUNTIME.read_text())["runtime"])
        print(f"{versions.name(a.version)} ({a.version}) is signed")
        return
    if not a.previous and a.kind != "manual":
        p.error("--previous is needed, or --kind manual: a large change before this release must not be lost")
    since = large_change(a.version, a.kind, a.previous, ROOT / "launcher")
    if a.previous:
        if not launcher.signed(ROOT / "launcher", a.previous):  # large_change does not read it for a large change
            raise SystemExit("the release before this one could not be read: its signature is not good")
        before = launcher.read_list((a.previous / "release.json").read_bytes())
        check_number(a.version, a.kind, before["version"], datetime.datetime.now(datetime.UTC).year)
        check_server(before, bool(a.programs), a.kind)
    runtime = json.loads(RUNTIME.read_text())["runtime"]
    files = app_files()
    check_notes(files, a.version)
    if a.programs:
        files = with_programs(files, a.programs)
    make(files, a.version, a.out, runtime, a.kind == "urgent", since)
    if not a.unsigned:
        sign(a.out, a.key)
        check(a.out, a.version, ROOT / "launcher", runtime)
    for f in sorted(a.out.iterdir()):
        print(f"{f.stat().st_size:>8} {f.name}")
    print(f"{versions.name(a.version)} ({a.version}): {a.kind}, {base_names(runtime)[-1]}, last large change {since}")


if __name__ == "__main__":
    main()
