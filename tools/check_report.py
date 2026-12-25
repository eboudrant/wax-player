"""
wax-player: failed CI checks as a page on the pull request (GitHub's pull request artifacts, the "Artifacts" tab).

  check_report.py screenshots <report.json, or a folder of them> <out.html>   the failed screenshot tests: expected, actual, diff
  check_report.py retried <report.json, or a folder of them>         the tests that failed, then passed on their retry, as Markdown
  check_report.py python <unittest output> <out.md>                  the failed and broken unit tests, with their tracebacks
  check_report.py publish <name> <file>                              puts the page on the pull request (HTML or Markdown)
  check_report.py remove <name>                                      takes it away once the check passes again

publish and remove read GH_TOKEN, GITHUB_REPOSITORY, PR_NUMBER and HEAD_SHA (set by the workflow). Standard library only.
The pictures go inside the page (data: URLs): it does not depend on the run's files, which expire. No script: GitHub does
not run any in an artifact.
"""

from __future__ import annotations

import base64
import html
import json
import os
import re
import sys
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

MAX_SHOWN = 8  # failures with pictures in one page (about 150 KB each), the rest are only named
API = "https://api.github.com"
API_VERSION = "2026-03-10"
ANSI = re.compile(r"\x1b\[[0-9;]*m")


# ── screenshot tests (Playwright's JSON reporter) ──────────


def _tests(suite: dict, path: tuple = ()):
    """Every test of the report, with the titles of its suites."""
    for spec in suite.get("specs", []):
        for test in spec.get("tests", []):
            yield [*path, spec["title"]], test
    for child in suite.get("suites", []):
        yield from _tests(child, (*path, child["title"]) if child.get("title") and not child["title"].endswith(".js") else path)


def failures(report: dict) -> list[dict]:
    """The tests that failed in the end (a test that passed on its retry is not one), with their last try."""
    out = []
    for suite in report.get("suites", []):
        for titles, test in _tests(suite):
            if test.get("status") != "unexpected" or not test.get("results"):
                continue
            last = test["results"][-1]
            errors = [ANSI.sub("", e.get("message", "")) for e in last.get("errors", []) if e.get("message")]
            pictures: dict[str, dict[str, str]] = {}
            for a in last.get("attachments", []):
                m = re.fullmatch(r"(.+)-(expected|actual|diff)\.png", a.get("name", ""))
                if m and a.get("path"):
                    pictures.setdefault(m.group(1), {})[m.group(2)] = a["path"]
            out.append({"title": " › ".join(titles), "project": test.get("projectName", ""), "errors": errors, "pictures": pictures})
    return out


def short_error(message: str) -> str:
    """Playwright's message without its call log: what failed, then the lines of the test around it."""
    head, _, rest = message.partition("Call log:")
    code = [ln for ln in rest.splitlines() if re.match(r"^\s*>?\s*\d+ \|", ln) or ln.strip().startswith("at ")]
    return (head.strip() + ("\n\n" + "\n".join(code) if code else ""))[:3000]


def _local(path: str, root: Path) -> Path:
    """An attachment's path, written inside the test container (/app/...), as a path here."""
    p = Path(path)
    if p.exists():
        return p
    parts = p.parts
    rel = parts[parts.index("test-results") :] if "test-results" in parts else parts[2:] if parts[:2] == ("/", "app") else (p.name,)
    return next((b.joinpath(*rel) for b in (root, Path.cwd()) if b.joinpath(*rel).exists()), root.joinpath(*rel))


def _data_url(path: Path) -> str:
    try:
        return "data:image/png;base64," + base64.b64encode(path.read_bytes()).decode()
    except OSError:
        return ""


PAGE = """<!DOCTYPE html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>{title}</title>
<style>
  body {{ background: #131313; color: #e5e2e1; font: 14px/1.5 system-ui, sans-serif; margin: 0; padding: 24px; }}
  h1 {{ font-size: 20px; margin: 0 0 4px; color: #fddcb1; }}
  h2 {{ font-size: 15px; margin: 0; }}
  .muted {{ color: #9a8f83; }}
  .fail {{ background: #201f1f; border: 1px solid #4e453c; border-radius: 12px; padding: 16px; margin: 16px 0; }}
  .tag {{ display: inline-block; border: 1px solid #4e453c; border-radius: 999px; padding: 0 8px; font-size: 12px; color: #e1c198; margin-left: 6px; }}
  pre {{ background: #2a2a2a; border-radius: 8px; padding: 10px; overflow: auto; font-size: 12px; white-space: pre-wrap; }}
  .row {{ display: grid; grid-template-columns: repeat(auto-fit, minmax(240px, 1fr)); gap: 12px; margin-top: 12px; }}
  figure {{ margin: 0; }}
  figcaption {{ font-size: 12px; color: #9a8f83; margin-bottom: 4px; text-transform: uppercase; letter-spacing: .06em; }}
  img {{ width: 100%; border-radius: 8px; border: 1px solid #4e453c; display: block; }}
  ul {{ padding-left: 20px; }}
</style></head><body>
<h1>{title}</h1>
<p class="muted">{summary}</p>
{body}
</body></html>
"""


def retried(report: dict) -> str:
    """The tests that passed on their second try only: the run is green, and nobody would know that they are not steady."""
    found = []
    for suite in report.get("suites", []):
        for titles, test in _tests(suite):
            if test.get("status") == "flaky" and test.get("results"):
                error = next((ANSI.sub("", e["message"]) for e in test["results"][0].get("errors", []) if e.get("message")), "")
                found.append(f"- **{' › '.join(titles)}** ({test.get('projectName', '')}): `{(error.splitlines() or [''])[0].replace('`', chr(39))}`\n")
    return "### Passed on the second try only\n\n" + "".join(found) if found else ""


def screenshots_page(report: dict, root: Path, run_url: str = "") -> str:
    found = failures(report)
    blocks = []
    for f in found[:MAX_SHOWN]:
        rows = []
        for name, pics in f["pictures"].items():
            urls = {k: _data_url(_local(v, root)) for k, v in pics.items()}
            figs = []
            if urls.get("expected") and urls.get("actual"):
                figs.append(f'<figure><figcaption>Actual</figcaption><img src="{urls["actual"]}" alt="{html.escape(name)}, actual"></figure>')
                figs.append(
                    f'<figure><figcaption>Expected</figcaption><img class="expected" src="{urls["expected"]}" alt="{html.escape(name)}, expected"></figure>'
                )
            elif urls.get("actual"):
                figs.append(f'<figure><figcaption>Actual (no expected picture yet)</figcaption><img src="{urls["actual"]}" alt=""></figure>')
            if urls.get("diff"):
                figs.append(f'<figure><figcaption>Difference</figcaption><img src="{urls["diff"]}" alt="{html.escape(name)}, difference"></figure>')
            rows.append(f'<p class="muted">{html.escape(name)}.png</p><div class="row">{"".join(figs)}</div>')
        errors = "".join(f"<pre>{html.escape(short_error(e))}</pre>" for e in f["errors"][:2])
        blocks.append(f'<div class="fail"><h2>{html.escape(f["title"])}<span class="tag">{html.escape(f["project"])}</span></h2>{errors}{"".join(rows)}</div>')
    if len(found) > MAX_SHOWN:
        more = "".join(f"<li>{html.escape(f['title'])} ({html.escape(f['project'])})</li>" for f in found[MAX_SHOWN:])
        blocks.append(f'<div class="fail"><h2>{len(found) - MAX_SHOWN} more</h2><ul>{more}</ul></div>')
    if not found:
        blocks.append("<p>No test failed in the end, but the job did: look at its log.</p>")
    link = f' <a href="{html.escape(run_url)}" style="color:#e1c198">The run on GitHub</a>.' if run_url else ""
    summary = f"{len(found)} test{'s' if len(found) != 1 else ''} failed.{link} If the change is wanted, update the pictures and commit them."
    return PAGE.format(title="Screenshot tests failed", summary=summary, body="\n".join(blocks))


# ── unit tests (python -m unittest -v) ──────────────────────

BLOCK = re.compile(r"^={50,}\n(FAIL|ERROR): (.+?)\n-{50,}\n(.*?)(?=^={50,}\n|^-{50,}\nRan \d+ tests?)", re.S | re.M)


def python_page(log: str, title: str = "Python tests failed", run_url: str = "") -> str:
    found = BLOCK.findall(log)
    tail = next((ln for ln in reversed(log.splitlines()) if ln.startswith(("FAILED", "OK"))), "")
    out = [f"# {title}", ""]
    out.append(
        f"{len(found)} failure{'s' if len(found) != 1 else ''}{f' ({tail})' if tail else ''}." + (f" [The run on GitHub]({run_url})." if run_url else "")
    )
    for kind, name, trace in found[:30]:
        out += ["", f"## {kind}: {name}", "", "```", trace.strip()[-4000:], "```"]
    if len(found) > 30:
        out += ["", f"And {len(found) - 30} more: see the run."]
    if not found:
        out += ["", "No failing test was found in the output (a crash or a setup step?): see the run."]
    return "\n".join(out) + "\n"


# ── the pull request's artifacts ────────────────────────────


def _request(method: str, name: str, payload: dict | None = None) -> int:
    repo, pr, token = os.environ["GITHUB_REPOSITORY"], os.environ["PR_NUMBER"], os.environ["GH_TOKEN"]
    url = f"{API}/repos/{repo}/pulls/{pr}/artifacts/{urllib.parse.quote(name)}"
    data = json.dumps(payload).encode() if payload is not None else None
    req = urllib.request.Request(url, data=data, method=method)  # noqa: S310 - a fixed https URL
    req.add_header("Authorization", f"Bearer {token}")
    req.add_header("Accept", "application/vnd.github+json")
    req.add_header("X-GitHub-Api-Version", API_VERSION)
    if data is not None:
        req.add_header("Content-Type", "application/json")
    try:
        with urllib.request.urlopen(req, timeout=60) as r:  # nosec B310 - a fixed https URL
            return r.status
    except urllib.error.HTTPError as e:
        print(f"{method} {name}: {e.code} {e.read()[:500].decode(errors='replace')}")
        return e.code


def publish(name: str, file: Path) -> bool:
    kind = "embedded_html" if file.suffix == ".html" else "generic"
    payload = {"type": kind, "body": file.read_text()}
    if os.environ.get("HEAD_SHA"):
        payload["commit_oid"] = os.environ["HEAD_SHA"]
    status = _request("PUT", name, payload)
    print(f"published {name!r}: {status}")
    return status in (200, 201)


def remove(name: str) -> bool:
    status = _request("DELETE", name)
    print(f"removed {name!r}: {status}" if status == 204 else f"nothing to remove for {name!r} ({status})")
    return status in (204, 404)


def main(argv: list[str]) -> int:
    run_url = os.environ.get("RUN_URL", "")
    if len(argv) == 4 and argv[1] == "screenshots":
        report = Path(argv[2])
        # a folder: the parts of one run (ci.yml), a report each
        parts = sorted(report.glob("report*.json")) if report.is_dir() else [report] if report.exists() else []
        data = {"suites": [s for p in parts for s in json.loads(p.read_text()).get("suites", [])]}
        if report.is_dir():
            report = report / "report.json"
        Path(argv[3]).write_text(screenshots_page(data, report.parent.parent if report.parent.name == "test-results" else Path.cwd(), run_url))
        return 0
    if len(argv) == 3 and argv[1] == "retried":
        report = Path(argv[2])
        parts = sorted(report.glob("report*.json")) if report.is_dir() else [report] if report.exists() else []
        print(retried({"suites": [s for p in parts for s in json.loads(p.read_text()).get("suites", [])]}), end="")
        return 0
    if len(argv) in (4, 5) and argv[1] == "python":
        title = argv[4] if len(argv) == 5 else "Python tests failed"
        Path(argv[3]).write_text(python_page(Path(argv[2]).read_text(errors="replace"), title, run_url))
        return 0
    if len(argv) == 4 and argv[1] == "publish":
        return 0 if publish(argv[2], Path(argv[3])) else 1
    if len(argv) == 3 and argv[1] == "remove":
        return 0 if remove(argv[2]) else 1
    print(__doc__)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv))
