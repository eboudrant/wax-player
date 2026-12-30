"""
wax-player: music folders (several can be scanned)
Tracks are stored with a virtual path. The primary folder keeps plain relative paths ("Artist - Album/01.flac"), as
before there were several folders, so tags, likes, plays and album info keyed by path stay attached. Every other folder
gets a short name and its paths are prefixed with it ("@bandcamp/Artist - Album/01.flac"), so folders never collide.
A name of the primary folder that starts with "@" itself ("@home/01.flac") is written "@/@home/01.flac": no other folder has an empty name.
The list lives in data/settings.json; without it, MUSIC_DIR is the only (primary) folder.
"""

from __future__ import annotations

import os
import re
from dataclasses import dataclass
from pathlib import Path

from server import config, renderers


@dataclass(frozen=True)
class Root:
    name: str  # "" for the primary folder
    path: Path
    display: str  # how the folder is shown (MUSIC_DIR_DISPLAY for the primary folder in Docker)

    @property
    def prefix(self) -> str:
        return f"@{self.name}/" if self.name else ""

    def virtual(self, rel: str) -> str:
        """The virtual path of a file or folder in this folder."""
        return f"@/{rel}" if not self.name and rel.startswith("@") else self.prefix + rel

    def to_json(self) -> dict:
        return {"name": self.name, "path": str(self.path), "display": self.display, "primary": not self.name, "available": self.path.is_dir()}


def _primary_display(path: Path) -> str:
    return config.MUSIC_DIR_DISPLAY if path == config.MUSIC_DIR else str(path)


def roots() -> list[Root]:
    saved = renderers.load_settings().get("music_dirs")
    if not saved:
        return [Root("", config.MUSIC_DIR, config.MUSIC_DIR_DISPLAY)]
    out = []
    for r in saved:
        path = Path(r["path"])
        out.append(Root(r.get("name", ""), path, _primary_display(path) if not r.get("name") else str(path)))
    return out


def hidden(name: str) -> bool:
    """A file or folder that a system or a program keeps out of sight (.DS_Store, ._track.flac, .wax-trash). A name is not
    hidden for its first dot alone: "...And More", ".38 Something"."""
    return name.startswith(".") and not re.match(r"\.[.\d]", name)


def readable(name: str) -> bool:
    """A file name that is text. On Linux it can be any bytes (Latin-1, from an old system): Python gives those back as
    halves of characters, which neither the database nor JSON takes."""
    try:
        name.encode()
    except UnicodeEncodeError:
        return False
    return True


def single(path: Path) -> list[Root]:
    """One primary folder (tests, explicit scans)."""
    return [Root("", path, str(path) if path != config.MUSIC_DIR else config.MUSIC_DIR_DISPLAY)]


IN_PRIMARY = "(path NOT LIKE '@%' OR path LIKE '@/%')"  # SQL: tracks of the primary folder


def in_primary(virtual: str) -> bool:
    return not virtual.startswith("@") or virtual.startswith("@/")


def split(virtual: str, libs: list[Root] | None = None) -> tuple[Root, str] | None:
    """Virtual path -> (folder, path relative to it)."""
    libs = libs if libs is not None else roots()
    if virtual.startswith("@"):
        name, _, rel = virtual[1:].partition("/")
        root = next((r for r in libs if r.name == name), None)
        return (root, rel) if root else None
    root = next((r for r in libs if not r.name), None)
    return (root, virtual) if root else None


def real(virtual: str, libs: list[Root] | None = None) -> Path | None:
    parts = split(virtual, libs)
    if not parts:
        return None
    root, rel = parts
    return root.path / rel if rel and rel != "." else root.path


def resolve(virtual: str) -> Path | None:
    """Real file for a virtual path, only if it exists inside its folder (safe for serving over HTTP)."""
    parts = split(virtual)
    if not parts:
        return None
    root, rel = parts
    try:
        base = root.path.resolve()
        p = (base / rel).resolve()
    except (OSError, ValueError):
        return None
    return p if p.is_file() and p.is_relative_to(base) else None


def virtual_of(path: Path, libs: list[Root]) -> str | None:
    for r in libs:
        try:
            rel = path.relative_to(r.path).as_posix()
        except ValueError:
            continue
        return r.virtual(rel) if rel != "." else r.prefix.rstrip("/")
    return None


def display(virtual_folder: str) -> str:
    parts = split(virtual_folder)
    if not parts:
        return virtual_folder
    root, rel = parts
    base = root.display.rstrip("/")
    return f"{base}/{rel}" if rel and rel != "." else base


def status() -> list[dict]:
    """Folders with their track counts, for the settings page."""
    from server import database

    out = []
    for r in roots():
        if r.name:
            n = database.query("SELECT COUNT(*) AS n FROM tracks WHERE path LIKE ? ESCAPE '\\'", (r.prefix.replace("_", "\\_").replace("%", "\\%") + "%",))[0][
                "n"
            ]
        else:
            n = database.query(f"SELECT COUNT(*) AS n FROM tracks WHERE {IN_PRIMARY}")[0]["n"]  # nosec B608 - a constant
        out.append({**r.to_json(), "tracks": n})
    return out


# ── editing (settings page) ───────────────────────────────


class FolderError(ValueError):
    pass


def _save(libs: list[Root]) -> None:
    renderers.save_settings(music_dirs=[{"name": r.name, "path": str(r.path)} for r in libs])


def _name_for(path: Path, taken: set[str]) -> str:
    base = re.sub(r"[^a-z0-9]+", "-", path.name.lower()).strip("-") or "music"
    name, n = base, 2
    while name in taken:
        name, n = f"{base}-{n}", n + 1
    return name


def _only_missing_default(libs: list[Root]) -> bool:
    """No folder chosen yet, MUSIC_DIR does not exist, and the library has none of its tracks (a NAS share that is
    only unmounted keeps its tracks: then it stays the primary folder)."""
    from server import database

    if renderers.load_settings().get("music_dirs") or len(libs) != 1 or libs[0].path.is_dir():
        return False
    return database.query(f"SELECT COUNT(*) AS n FROM tracks WHERE {IN_PRIMARY}")[0]["n"] == 0  # nosec B608 - a constant


def add(path_text: str) -> Root:
    path = Path(os.path.expanduser(path_text.strip())).resolve()
    if not path_text.strip() or not path.is_dir():
        raise FolderError(f"not a folder: {path_text}")
    libs = roots()
    if _only_missing_default(libs):
        libs = []  # first folder of a new install: it becomes the primary folder in place of a MUSIC_DIR that is not there
    for r in libs:
        existing = r.path.resolve()
        if path == existing:
            raise FolderError("this folder is already in the library")
        if path.is_relative_to(existing) or existing.is_relative_to(path):
            raise FolderError(f"overlaps with {r.path}: choose folders that are not inside each other")
    has_primary = any(not r.name for r in libs)
    root = Root("" if not has_primary else _name_for(path, {r.name for r in libs}), path, str(path))
    _save([*libs, root])
    return root


def remove(name: str) -> None:
    """Stop scanning a folder. Its tracks leave the library at the next scan; tags, likes and plays are kept."""
    libs = roots()
    if not any(r.name == name for r in libs):
        raise FolderError("unknown folder")
    if len(libs) == 1:
        raise FolderError("the library needs at least one folder")
    _save([r for r in libs if r.name != name])


def browse(path_text: str) -> dict:
    """Sub-folders of a folder, for the folder picker (folders only, hidden and system folders left out)."""
    path = Path(os.path.expanduser(path_text or "/")).resolve()
    if not path.is_dir():
        raise FolderError(f"not a folder: {path_text}")
    try:
        subs = sorted(
            (p.name for p in path.iterdir() if p.is_dir() and not hidden(p.name) and not p.name.startswith(("@", "#")) and readable(p.name)), key=str.casefold
        )
    except OSError as e:
        raise FolderError(str(e)) from None
    return {"path": str(path), "parent": str(path.parent) if path.parent != path else None, "folders": subs[:500]}
