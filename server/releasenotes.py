"""Release notes people read, in the app (docs/release-notes.md): one file per release, server/releases/<version>.md, written by hand with
each release and read by the owner before it goes out. Three uses of the same text: the page after an update (the files that came with
the code), the notice before one (GitHub's text of the latest release, read with the daily check), and the release's page on GitHub.

The text is shown as plain text, never as HTML or Markdown: what GitHub answers is not signed. An entry can name a setting or a page of
the app ("show", the Show me button) and what it is about ("for"): an entry about something this server does not use moves to "Also". That
is decided here, with what the server already knows. Nothing is sent anywhere.

    <!-- wax-player 26.2.0 2026-12-20 -->

    ### A few words for each change
    <!-- show: Meter sensitivity -->
    <!-- for: drive -->

Before 26.46 an entry had a text under its title, and there were "### Also" (a list) and "### Getting ready": still read."""

from __future__ import annotations

import re
from pathlib import Path

from server import config, discogs, gdrive, launch, renderers, versions

FOLDER = Path(__file__).parent / "releases"
HEAD = re.compile(r"^<!-- wax-player (\d{1,3}\.\d{1,3}\.\d{1,3}) (\d{4}-\d{2}-\d{2}) -->[ \t]*$", re.M)
TAG = re.compile(r"<!--\s*(show|for):\s*(.*?)\s*-->")
COMMENT = re.compile(r"<!--.*?-->", re.S)
END = re.compile(r"^(?:## |</?details|\*\*Full Changelog)", re.M)  # what follows the notes on GitHub: its own list of changes
ALSO, SOON = "Also", "Getting ready"
SHOWN = 2  # releases the app tells: the newest and the one before it. The others are on GitHub
EARLIER = 5  # releases told again under the newest one on GitHub: a server that skipped some shows them all
MAX_RELEASES, MAX_ITEMS, MAX_TITLE, MAX_TEXT = 30, 20, 80, 400
SHORT, MAX_LINE = (26, 46, 0), 60  # from this version on: one line for each change, a title and nothing under it

# what an entry can be "for": is it used here?
USED = {
    "devices": lambda: len([d for d in renderers.all_devices() if not d.udn.startswith("browser:")]) > 1,
    "discogs": lambda: bool(discogs.state()["configured"]),
    "drive": gdrive.connected,
    "nas": launch.present,  # the Docker image, which updates itself
    "streamer": lambda: any(not d.udn.startswith("browser:") for d in renderers.all_devices()),
}


def _said(text: str) -> str:
    return " ".join(COMMENT.sub("", text).split())[:MAX_TEXT]


def _entry(title: str, body: str) -> dict:
    tags = dict(TAG.findall(body))
    return {"title": title[:MAX_TITLE], "text": _said(body), "show": tags.get("show", "")[:MAX_TITLE], "for": tags.get("for", "")[:20]}


def parse(text: str) -> list[dict]:
    """The releases told in a text, newest first; [] when there are none (a release without notes of this kind)."""
    heads = list(HEAD.finditer(text))[:MAX_RELEASES]
    out = []
    for i, m in enumerate(heads):
        body = text[m.end() : heads[i + 1].start() if i + 1 < len(heads) else len(text)]
        end = END.search(body)
        parts = re.split(r"^### +(.+?)[ \t]*$", body[: end.start()] if end else body, flags=re.M)
        r = {"version": m[1], "name": versions.name(m[1]), "date": m[2], "items": [], "also": [], "soon": ""}
        for title, said in list(zip(parts[1::2], parts[2::2], strict=True))[:MAX_ITEMS]:
            if title == ALSO:
                r["also"] = [_entry("", line) for line in re.split(r"^- ", said, flags=re.M)[1:]][:MAX_ITEMS]
            elif title == SOON:
                r["soon"] = _said(said)
            else:
                r["items"].append(_entry(title, said))
        if r["items"] or r["also"]:
            out.append(r)
    return sorted(out, key=lambda r: _order(r["version"]), reverse=True)


def _order(version: str) -> tuple[int, ...]:
    return tuple(int(x) for x in version.split("."))


def with_the_code() -> list[dict]:
    """The notes that came with this code, newest first."""
    return parse("\n".join(f.read_text(encoding="utf-8") for f in sorted(FOLDER.glob("*.md"), key=lambda f: _order(f.stem), reverse=True)))


def tailored(release: dict) -> dict:
    """The same notes, with what is not used here moved to "Also"; what a newer version is "for" and this one does not know stays."""
    used = {}

    def here(e: dict) -> bool:
        what = e["for"]
        if what not in USED:
            return True
        if what not in used:
            used[what] = bool(USED[what]())
        return used[what]

    keep = [e for e in release["items"] if here(e)]
    moved = [{**e, "text": f"{e['title']}. {e['text']}" if e["text"] else e["title"], "title": ""} for e in release["items"] if not here(e)]
    if not keep:  # everything about something else: as it was written
        keep, moved = release["items"], []
    return {**release, "items": keep, "also": sorted(release["also"], key=here, reverse=True) + moved}


def public(latest_text: str) -> dict:
    """What the app tells, newest first: the last SHOWN of this code ("installed"), and of the newer ones GitHub's text tells."""
    ours = with_the_code()
    known = {r["version"] for r in ours}
    current = versions.NUMBER.fullmatch(config.VERSION)
    news = [r for r in parse(latest_text) if r["version"] not in known and (not current or _order(r["version"]) > _order(config.VERSION))]
    told = [{**tailored(r), "installed": False} for r in news[:SHOWN]] + [{**tailored(r), "installed": True} for r in ours[:SHOWN]]
    return {"releases": sorted(told, key=lambda r: _order(r["version"]), reverse=True)}


# ── writing them ──────────────────────────────────────────


def problems(version: str, text: str) -> list[str]:
    """Why these notes cannot go out with a release ([] when they can): tools/make_release.py and the tests."""
    told = parse(text)
    if len(told) != 1 or told[0]["version"] != version:
        return [f'the first line has to be "<!-- wax-player {version} YYYY-MM-DD -->", with an entry ("### A title") or "### {ALSO}" under it']
    out = []
    shown = re.sub(r"^(?:### |- )", "", COMMENT.sub("", text), flags=re.M)
    if re.search(r"[*`_\[\]<>#]|https?://|\u2014", shown):
        out.append("plain words only: no Markdown, links or long dashes, the app shows them as they are")
    if told[0]["soon"] and _order(version) >= SHORT:
        out.append(f"{SOON}: one line for each change, and nothing else")
    for e in told[0]["items"] + told[0]["also"]:
        name = e["title"] or e["text"][:40]
        if _order(version) >= SHORT:
            if e["text"] or len(e["title"]) > MAX_LINE:
                out.append(f"{name}: one line for each change, {MAX_LINE} characters at most, and nothing under it")
        elif not e["text"]:
            out.append(f"{name}: no text")
        if len(e["text"]) >= MAX_TEXT or len(e["title"]) >= MAX_TITLE:
            out.append(f"{name}: too long")
        if e["for"] and e["for"] not in USED:
            out.append(f'{name}: "for: {e["for"]}" is not one of {", ".join(USED)}')
    return out


def for_github(version: str) -> str:
    """The text of a release's page on GitHub: its notes, then the ones before it, folded (GitHub adds its own list of changes below)."""
    files = sorted((f for f in FOLDER.glob("*.md") if _order(f.stem) <= _order(version)), key=lambda f: _order(f.stem), reverse=True)
    if not files or files[0].stem != version:
        raise FileNotFoundError(f"server/releases/{version}.md")
    out = files[0].read_text(encoding="utf-8").strip() + "\n"
    before = [f.read_text(encoding="utf-8").strip() for f in files[1 : EARLIER + 1]]
    if before:
        told = "\n\n".join(HEAD.sub(lambda m: f"{m[0]}\n\n**{versions.name(m[1])}**, {m[2]}", t, count=1) for t in before)
        out += f"\n<details><summary>The releases before</summary>\n\n{told}\n\n</details>\n"
    return out
