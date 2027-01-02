#!/usr/bin/env python3
"""Makes the user guide of the server and the web app, a booklet in black and white: a web reader in one HTML file, and the same as a PDF.

python3 manual/make.py                                     manual/out/wax-player-server-guide.html
python3 manual/make.py --pdf                               and the PDF; it needs Playwright's Chromium, or another one that CHROMIUM= names
python3 manual/make.py --edition 27.7.0 --site FOLDER      one version for the website

The text is guide.md, the drawings are in drawings.py.
"""

import argparse
import hashlib
import html
import os
import re
import subprocess
import sys
import tempfile
from dataclasses import dataclass
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
from drawings import CHAPTERS, DRAWINGS, GESTURES, logo  # noqa: E402

OUT = HERE / "out"
CHROMIUM = "1208"  # Playwright's number
TICKS = "Discover the web app"  # the page with the boxes to tick
LANGUAGE = "EN"  # on the cover and at the edge of each page: the next language gets its own, lower at the edge
NOT_IN_INDEX = ("Discover the web app", "Before you start", "Troubleshooting", "Specifications")
# nobody looks for these by their name
TOO_PLAIN = set(
    "Album/Add music/Arrows/Close/Close it/Cover art/Edit/Files that are read/Folder/Go on/Heart/Help/Left out/Like/Listen/More/Network/New/Next/No movement/Only at home/Only you/"  # noqa: E501
    "Others too/Pages/Play/Settings, Appearance/Settings, Backup/Settings, Tidy up/Something else/Switch/The address/The volume/Time/Too early or late/Track/Who may come in/Works outside/"  # noqa: E501
    "You need/“Go on”".split("/")
)


@dataclass
class Page:
    title: str
    lines: list[str]
    chapter: str = ""  # one begins with this page: "1 Server", or "Help", which has no page of its own


def read(text: str) -> list[Page]:
    pages, chapter = [], ""
    for part in re.split(r"^(?=[#=] )", text, flags=re.M):
        if part.startswith("= "):
            chapter = part[2:].strip()
        elif part.startswith("# "):
            title, *lines = part[2:].splitlines()
            pages.append(Page(title, lines, chapter))
            chapter = ""
    return pages


def inline(text: str) -> str:
    text = re.sub(r"\[(Admin|At home|Large window)\]", r'<span class="sign">\1</span>', html.escape(text, quote=False))
    text = re.sub(r"&lt;(https://[^&]+)&gt;", r'<a class="away" href="\1">\1</a>', text)
    return re.sub(r"&lt;(/?)kbd&gt;", r"<\1kbd>", text)


def plain(text: str) -> str:
    return " ".join(re.sub(r"\[[^]]*\]|<[^>]*>", "", text).split())


def gesture(drawing: str, name: str, text: str, told: str | None, numbers: dict[str, int]) -> str:
    """One with its drawing. `told` is the page that says more: then it has a box to tick, once it is found."""
    words = f"<span>{inline(text)}</span>"
    if not told:
        return f"<li>{GESTURES[drawing]()}<b>{inline(name)}</b>{words}</li>"
    page = f'<a href="#p{numbers[told]}" aria-label="Page {numbers[told]}: {html.escape(plain(name))}">Page {numbers[told]}</a>'
    return f'<li>{GESTURES[drawing]()}<label><input type="checkbox" id="server-found-{drawing}"><b>{inline(name)}</b></label>{words} {page}</li>'


def body(page: Page, numbers: dict[str, int] | None = None) -> str:
    """Its lines as HTML. What belongs together, as the steps of a list, is one piece. `numbers` are the pages by their titles."""
    out, kind, rows = [], None, []
    ends = {"steps": "ol", "table": "table", "legend": "ul", "cells": "ul"}

    def close():
        nonlocal kind, rows
        if kind:
            out.append(f'<{ends[kind]} class="{kind}">{"".join(rows)}</{ends[kind]}>')
        kind, rows = None, []

    def row(of: str, piece: str):
        nonlocal kind
        if kind != of:
            close()
            kind = of
        rows.append(piece)

    code = None
    for line in page.lines:
        if line == "```":
            if code is None:
                close()
                code = []
            else:
                out.append(f"<pre>{html.escape(chr(10).join(code), quote=False)}</pre>")
                code = None
        elif code is not None:
            code.append(line)
        elif found := re.match(r"\d+\. (.*)", line):
            row("steps", f"<li>{inline(found[1])}</li>")
        elif found := re.match(r"- (.*?) :: (.*)", line):
            row("table", f'<tr><th scope="row">{inline(found[1])}</th><td>{inline(found[2])}</td></tr>')
        elif found := re.match(r"\* (\w+) (.+?) :: (.+?)(?: :: (.+))?$", line):
            row("cells", gesture(*found.groups(), numbers or {}))
        elif found := re.match(r"(\d+|[A-F]) ([A-Z][^.]{0,40})\.(?: (.*))?$", line):
            rest = f" {inline(found[3])}" if found[3] else ""
            row("legend", f"<li><b class=n>{found[1]}</b><b>{inline(found[2])}.</b>{rest}</li>")
        else:
            close()
            if line.startswith("## "):
                out.append(f"<h3>{inline(line[3:])}</h3>")
            elif found := re.match(r"@(side|wide) (\w+)$", line):
                out.append(f'<div class="{found[1]} {found[2]}"><div class="drawing">{DRAWINGS[found[2]]()}</div><div>')
            elif line == "@end":
                out.append("</div></div>")
            elif found := re.match(r"> (NOTE|CAUTION): (.*)", line):
                out.append(f'<div class="box"><b>{found[1]}</b> {inline(found[2])}</div>')
            elif line.startswith(("@", ">", "- ", "* ", "#")):
                raise ValueError(f"{page.title}: not understood: {line}")
            elif line:
                out.append(f"<p>{inline(line)}</p>")
    close()
    return "\n".join(out)


def contents(pages: list[Page], numbers: dict[str, int], openings: dict[str, int]) -> str:
    """A list of the chapters, each with the list of its pages."""

    def line(title: str) -> str:
        return f'<li><a href="#p{numbers[title]}"><span>{title}</span><i></i><b>{numbers[title]}</b></a></li>'

    parts: list[tuple[str, list[str]]] = []
    for p in pages:
        if p.title in openings:
            sign, name = p.chapter.split(" ", 1)
            parts.append((f'<a class="part" href="#p{openings[p.title]}"><b>{sign}</b> {name}</a>', []))
        elif p.chapter:
            parts.append((f'<span class="part">{p.chapter}</span>', []))
        parts[-1][1].append(line(p.title))
    parts[-1][1].append(line("Index"))
    return f"<ol>{''.join(f'<li>{name}<ol>{"".join(lines)}</ol></li>' for name, lines in parts)}</ol>"


def index(pages: list[Page], numbers: dict[str, int]) -> str:
    """Every part and every name in a table, by its letter, with its pages."""
    found: dict[str, set[int]] = {}
    for page in pages:
        number = numbers[page.title]
        if page.title in NOT_IN_INDEX:
            continue
        for line in page.lines:
            if name := re.match(r"## (?:\d+\. )?(.*)|- (.*?) ::|(?:\d+|[A-F]) ([A-Z][^.]{0,40})\.", line):
                words = plain(name[1] or name[2] or name[3]).rstrip(".?")
                if words and words not in TOO_PLAIN and "kbd" not in line.split("::")[0]:
                    found.setdefault(words[0].upper() + words[1:], set()).add(number)
    return "".join(
        f"<li>{html.escape(name, quote=False)} {', '.join(f'<a href="#p{n}">{n}</a>' for n in sorted(numbers))}</li>"
        for name, numbers in sorted(found.items(), key=lambda one: one[0].lower())
    )


def guide(edition: str, script: str = "") -> str:
    """The whole guide in one file; with `script`, the address of the reader's script, only that one is beside it."""
    pages = read((HERE / "guide.md").read_text(encoding="utf-8").replace("{edition}", edition))
    number, numbers, openings, where, chapter = 3, {}, {}, {}, ""  # after the cover and the contents
    for p in pages:
        if p.chapter:
            chapter = p.chapter if p.chapter[0].isdigit() else ""
            if chapter:  # a page of its own before it
                openings[p.title] = number
                number += 1
        numbers[p.title], where[p.title] = number, chapter
        number += 1
    numbers["Index"] = number
    inside = [("Contents", contents(pages, numbers, openings), "contents")]
    for p in pages:
        if p.title in openings:
            sign, name = p.chapter.split(" ", 1)
            inside.append((name, f'<b class="sign" aria-hidden="true">{sign}</b><div class="drawing">{CHAPTERS[name]()}</div>', "chapter"))
        inside.append((p.title, body(p, numbers).replace("{ticks}", str(numbers[TICKS])), ""))
    inside.append(("Index", f"<ul>{index(pages, numbers)}</ul>", "index"))
    tab = f'<span class="tab" aria-hidden="true">{LANGUAGE}</span>'
    made = [
        f'<section class="page front" id="p1"><h1>Wax Player</h1>'
        f'<div class="kind"><span>User Guide</span><span>Server / Web app</span></div>'
        f'<div class="drawing">{DRAWINGS["front"]()}</div>'
        f'<div class="foot"><span>Edition: {html.escape(edition)}</span><span class="en">{LANGUAGE}</span></div></section>'
    ]
    for number, (title, text, kind) in enumerate(inside, 2):
        head = f'<span class="where" aria-hidden="true">{where[title]}</span>' if where.get(title) else ""
        made.append(
            f'<section class="page {kind}" id="p{number}"><header><h2>{title}</h2>{head}</header>{tab}'
            f'<div class="text">{text}</div><footer>{number}</footer></section>'
        )
    while (len(made) + 1) % 4:  # a booklet is made of sheets of four pages
        made.append(f'<section class="page notes" id="p{len(made) + 1}"><header><h2>Notes</h2></header>{tab}<footer>{len(made) + 1}</footer></section>')
    made.append(f'<section class="page back" id="p{len(made) + 1}">{logo()}<b>Wax Player</b><span>User Guide, {html.escape(edition)}</span></section>')
    css, js = ((HERE / name).read_text(encoding="utf-8") for name in ("guide.css", "reader.js"))
    reader = f'<script src="{script}"></script>' if script else f"<script>{js}</script>"
    return (
        f'<!DOCTYPE html>\n<html lang="{LANGUAGE.lower()}"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">'
        f"<title>Wax Player User Guide</title><style>{css}</style></head>\n<body>\n<main>{'\n'.join(made)}</main>\n{reader}</body></html>\n"
    )


def website(folder: Path, version: str) -> list[Path]:
    """One version for the website: its page at its own address, and the reader's script. That has a part of its checksum in its name, so that an
    older version keeps the script that it was made with. The list of versions, the headers and the redirects are the website's own."""
    js = (HERE / "reader.js").read_bytes()
    script = folder / "manual" / f"reader-{hashlib.sha256(js).hexdigest()[:16]}.js"
    page = folder / "manual" / "server" / LANGUAGE.lower() / version / "index.html"
    page.parent.mkdir(parents=True, exist_ok=True)
    script.write_bytes(js)
    page.write_text(guide(version, f"/manual/{script.name}"), encoding="utf-8")
    return [page, script]


def chromium() -> str:
    """One version, so that the PDF is the same each time; another only when it is named."""
    own = (Path.home() / "Library/Caches/ms-playwright").glob(f"chromium_headless_shell-{CHROMIUM}/*/chrome-headless-shell")
    if one := os.environ.get("CHROMIUM") or next(map(str, own), None):
        return one
    sys.exit(f"The PDF needs Playwright's Chromium {CHROMIUM}, or another one that CHROMIUM= names")


def too_full(browser: str, page: Path) -> list[str]:
    """The pages whose text does not fit on the paper, as the browser lays them out."""
    with tempfile.TemporaryDirectory() as folder:
        look = Path(folder) / "look.html"
        ask = (
            "<script>document.fonts.ready.then(()=>{document.body.innerHTML='FULL:'+[...document.querySelectorAll('.page')].filter(p=>{"
            "const t=p.querySelector('.text'),f=p.querySelector('footer');return t&&t.getBoundingClientRect().bottom>f.getBoundingClientRect().top"
            "||p.scrollWidth>p.clientWidth}).map(p=>p.id).join(' ')+':FULL'})</script>"
        )
        text = re.sub(r"<script>.*?</script>", lambda _: ask, page.read_text(encoding="utf-8"), flags=re.S)
        look.write_text(text.replace("<body>", '<body class="paper">'), encoding="utf-8")
        seen = subprocess.run([browser, "--headless", "--dump-dom", "--virtual-time-budget=5000", look.as_uri()], capture_output=True, text=True, check=True)
    found = re.search(r"FULL:(.*?):FULL</body>", seen.stdout)
    if not found:
        sys.exit("The browser did not say whether the pages fit")
    return found[1].split()


def main():
    ask = argparse.ArgumentParser(description="The user guide of the server and the web app: a web reader, and a PDF")
    ask.add_argument("--edition", default="development version", help="the server's version that it is for, as 27.7.0")
    ask.add_argument("--pdf", action="store_true", help="the PDF too")
    ask.add_argument("--site", type=Path, metavar="FOLDER", help="this edition for the website too, in this folder")
    asked = ask.parse_args()
    if asked.site and not re.fullmatch(r"\d{1,3}\.\d{1,3}\.\d{1,3}", asked.edition):
        ask.error("the website has an address for each version: --site needs --edition 27.7.0")
    edition = asked.edition
    OUT.mkdir(exist_ok=True)
    page = OUT / f"wax-player-server-guide{'-' + asked.edition if asked.edition[0].isdigit() else ''}.html"
    page.write_text(guide(edition), encoding="utf-8")
    print(page)
    if asked.site:
        print(*website(asked.site, asked.edition), sep="\n")
    if asked.pdf:
        browser = chromium()
        if full := too_full(browser, page):
            sys.exit(f"Too much text on {' '.join(full)}")
        pdf = page.with_suffix(".pdf")
        subprocess.run([browser, "--headless", "--no-pdf-header-footer", f"--print-to-pdf={pdf}", page.as_uri()], capture_output=True, check=True)
        print(pdf)


if __name__ == "__main__":
    main()
