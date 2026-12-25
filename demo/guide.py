"""
The Synology guide as a web page: docs/install-synology.md (the one text, also read on GitHub) -> install/index.html of the
site, with the form that writes the project's file (demo/install.js). Only the Markdown that the guide uses: headings,
paragraphs, lists (nested, with code in them), tables, fenced code, folded parts (<details>, <summary>), images, links, bold,
italics and code.
Text between <!-- github --> and <!-- /github --> is not on the page; <!-- page: text --> is only on the page.
"""

from __future__ import annotations

import html
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
GUIDE = ROOT / "docs" / "install-synology.md"
REPO = "https://github.com/eboudrant/wax-player/blob/main/"

_ITEM = re.compile(r"( *)([-*]|\d+\.) +(.*)")


def slug(text: str) -> str:
    """A heading's id, as GitHub makes it."""
    return re.sub(r"[^\w\- ]", "", re.sub(r"[`*]", "", text).lower()).strip().replace(" ", "-")


def link(target: str) -> str:
    """A link of the guide: to a file of the repository, or as it is (another site, this page, a picture beside it)."""
    if re.match(r"https?://|#", target):
        return target
    file, _, part = target.partition("#")
    path = (GUIDE.parent / file).resolve()
    if not path.exists():
        raise SystemExit(f"{GUIDE.name}: {target} does not exist")
    if part and part not in {slug(h) for h in re.findall(r"^#+ (.*)$", path.read_text(), re.M)}:
        raise SystemExit(f"{GUIDE.name}: no heading for {target}")
    return REPO + path.relative_to(ROOT).as_posix() + (f"#{part}" if part else "")


def inline(text: str) -> str:
    kept: list[str] = []

    def keep(rendered: str) -> str:
        kept.append(rendered)
        return f"\x00{len(kept) - 1}\x00"

    text = re.sub(r"`([^`]+)`", lambda m: keep(f"<code>{html.escape(m[1])}</code>"), text)
    text = html.escape(text, quote=False)
    text = re.sub(r"\[([^\]]+)\]\(([^)\s]+)\)", lambda m: f'<a href="{html.escape(link(m[2]))}">{m[1]}</a>', text)
    text = re.sub(r"\*\*(.+?)\*\*", r"<strong>\1</strong>", text)
    text = re.sub(r"(?<![\w*])\*([^*\s][^*]*)\*", r"<em>\1</em>", text)
    while "\x00" in text:
        text = re.sub(r"\x00(\d+)\x00", lambda m: kept[int(m[1])], text)
    return text


def _cells(line: str) -> list[str]:
    return [c.strip() for c in line.strip().strip("|").split("|")]


def _dedent(lines: list[str], n: int) -> list[str]:
    return [line[n:] if line[:n].strip() == "" else line.lstrip() for line in lines]


def blocks(lines: list[str]) -> str:
    out: list[str] = []
    i = 0
    while i < len(lines):
        line = lines[i]
        if not line.strip():
            i += 1
        elif line.strip() in ("<details>", "</details>"):
            out.append(line.strip())
            i += 1
        elif m := re.fullmatch(r"<summary>(.*)</summary>", line.strip()):
            out.append(f"<summary>{inline(m[1])}</summary>")
            i += 1
        elif line.startswith("```"):
            end = next(j for j in range(i + 1, len(lines)) if lines[j].startswith("```"))
            out.append(f'<pre data-lang="{html.escape(line[3:].strip())}"><code>{html.escape(chr(10).join(lines[i + 1 : end]))}</code></pre>')
            i = end + 1
        elif m := re.match(r"(#{1,4}) +(.*)", line):
            out.append(f'<h{len(m[1])} id="{slug(m[2])}">{inline(m[2])}</h{len(m[1])}>')
            i += 1
        elif m := re.fullmatch(r"!\[([^\]]*)\]\((\S+)\)", line.strip()):
            if not (GUIDE.parent / m[2]).is_file():
                raise SystemExit(f"{GUIDE.name}: no picture {m[2]}")
            out.append(f'<figure><img src="{html.escape(m[2])}" alt="{html.escape(m[1])}" loading="lazy"></figure>')
            i += 1
        elif line.startswith("|"):
            end = next((j for j in range(i, len(lines)) if not lines[j].startswith("|")), len(lines))
            head, *rows = [_cells(x) for x in lines[i:end] if not re.fullmatch(r"[|\s:-]+", x)]
            body = "".join("<tr>" + "".join(f"<td>{inline(c)}</td>" for c in r) + "</tr>" for r in rows)
            out.append(f"<div class='table'><table><thead><tr>{''.join(f'<th>{inline(c)}</th>' for c in head)}</tr></thead><tbody>{body}</tbody></table></div>")
            i = end
        elif m := _ITEM.match(line):
            tag = "ul" if m[2] in "-*" else "ol"
            items = []
            while i < len(lines) and (m := _ITEM.match(lines[i])) and not m[1]:
                width = len(m[2]) + 1
                inside = [m[3]]
                i += 1
                while i < len(lines) and (not lines[i].strip() or lines[i].startswith(" ")):
                    inside.append(lines[i])
                    i += 1
                items.append(f"<li>{_tight(blocks([inside[0], *_dedent(inside[1:], width)]))}</li>")
            out.append(f"<{tag}>{''.join(items)}</{tag}>")
        else:
            end = i + 1
            while end < len(lines) and lines[end].strip() and not re.match(r"```|#|\||!\[", lines[end]) and not _ITEM.match(lines[end]):
                end += 1
            out.append(f"<p>{inline(' '.join(x.strip() for x in lines[i:end]))}</p>")
            i = end
    return "\n".join(out)


def _tight(body: str) -> str:
    """A list item that is one paragraph: without it."""
    m = re.fullmatch(r"<p>((?:(?!<p>).)*)</p>(.*)", body, re.S)
    return m[1] + m[2] if m and "<p>" not in m[2] else body


def page() -> str:
    text = re.sub(r"<!-- github -->.*?<!-- /github -->\n?", "", GUIDE.read_text(), flags=re.S)
    text = re.sub(r"<!-- page: (.*?) -->", r"\1", text, flags=re.S)
    body = blocks(text.splitlines())
    title = re.search(r"^# (.*)$", text, re.M)[1]
    contents = "".join(f'<li><a href="#{slug(h)}">{inline(h)}</a></li>' for h in re.findall(r"^## (.*)$", text, re.M))
    body = body.replace("</h1>", f'</h1>\n<nav class="contents" aria-label="Contents"><ul>{contents}</ul></nav>', 1)
    return (ROOT / "demo" / "install.html").read_text().replace("{{title}}", html.escape(title)).replace("{{body}}", body)
