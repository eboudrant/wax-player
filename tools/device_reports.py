#!/usr/bin/env python3
"""Checks the device reports people send, and files the ones the owner accepted. Run by the workflow of eboudrant/wax-player-certified
(its files: tools/certified-repo/, how it works: docs/device-certification.md).

  device_reports.py --folder .            every open "Device report: ..." issue: check it, and file it when it has a label
  device_reports.py --folder . --dry-run  say what it would do

A report is an issue made with the form. Anybody can write one, so it is only data: checked by server/devicereport.py, never run, and
nothing of it is repeated but the checked fields. A good one is written again in a comment, and that comment is what gets filed: its author
can still edit the issue, only what this program wrote itself (AUTHOR) is read back.

The labels are the owner's decision (people with rights on the repository only can put one): "certified", "limits" or "rejected". Then the
model's file, devices/<maker>/<model>.json, is written, devices.json and the README's table are made again, and the issue is closed.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import subprocess  # nosec B404 - git, with a fixed list of arguments
import sys
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from server import devicereport  # noqa: E402

AUTHOR = "github-actions[bot]"
PREFIX = "Device report:"
DECISIONS = ("rejected", "limits", "certified")  # with several labels, the first of these
FIRMWARE = 3  # the last ones tested, latest first
_REPORT = re.compile(r"<!-- wax-report (\{.*\}) -->")
_TABLE = re.compile(r"(?<=<!-- devices -->\n).*?(?=<!-- /devices -->)", re.DOTALL)
STEP_NAMES = {
    "flac": "FLAC", "mp3": "MP3", "wav": "WAV", "aiff": "AIFF", "hires": "FLAC 24/96", "pause": "Pause", "seek": "Seek", "next": "Next track",
    "gapless": "Gapless", "stop": "Stop", "volume": "Volume", "screen": "Its screen", "standby": "Standby",
}  # fmt: skip
VERDICTS = {"pass": "all good", "limits": "works, with limits", "problems": "problems"}
SAID = {
    "ok": "ok", "failed": "does not work", "gap": "a short gap", "no": "not on this device", "off": "can be turned on or off",
    "skipped": "skipped", "untested": "not tried",
}  # fmt: skip
THANKS = {
    "certified": "Thank you. This report is in the list now: the model is certified for wax-player.",
    "limits": "Thank you. This report is in the list now: the model works with wax-player, with limits.",
    "rejected": "Thank you. This report was not added to the list.",
}


class GitHub:
    def __init__(self, repo: str, token: str, api: str = "https://api.github.com", dry: bool = False):
        self.repo, self.token, self.api, self.dry = repo, token, api, dry

    def call(self, method: str, path: str, body: dict | None = None):
        if self.dry and method != "GET":
            print(f"would {method} {path} {json.dumps(body, ensure_ascii=False)[:300]}")
            return {}
        req = urllib.request.Request(
            f"{self.api}/repos/{self.repo}/{path}",
            data=json.dumps(body).encode() if body is not None else None,
            method=method,
            headers={
                "Accept": "application/vnd.github+json",
                "User-Agent": "wax-player",
                "X-GitHub-Api-Version": "2022-11-28",
                **({"Authorization": f"Bearer {self.token}"} if self.token else {}),
            },
        )
        with urllib.request.urlopen(req, timeout=30) as r:  # nosec B310 - GitHub's API
            return json.loads(r.read() or b"null")

    def all(self, path: str, **query) -> list:
        out: list = []
        for page in range(1, 51):
            part = self.call("GET", f"{path}?{urllib.parse.urlencode({**query, 'per_page': 100, 'page': page})}")
            out += part
            if len(part) < 100:
                break
        return out


def mine(item: dict) -> bool:
    return (item.get("user") or {}).get("login") == AUTHOR


# ── the issues ────────────────────────────────────────────


def _code(text: str) -> str:
    return f"`{text}`" if text else ""


def comment(entry: dict) -> str:
    """A checked report, for the owner to read; it is filed from here."""
    r = entry["report"]
    lines = [
        f"The report can be read: {_code(r['maker'])} {_code(r['model'])}, **{VERDICTS[r['verdict']]}**. A person looks at it before it is added.",
        "",
        "| | |",
        "|---|---|",
        f"| Firmware | {_code(r['firmware']) or 'not given'} |",
        f"| wax-player | {_code(r['app'])} |",
        *(f"| {STEP_NAMES[s]} | {'off in its settings, not tested' if v == 'off' else SAID[v]} |" for s, v in r["steps"].items()),
        "",
        f"<!-- wax-report {json.dumps(entry, ensure_ascii=False, separators=(',', ':'))} -->",
    ]
    return "\n".join(lines)


def checked(comments: list[dict]) -> dict | None:
    """The report this program wrote on the issue, if it did."""
    for c in comments:
        if mine(c) and (m := _REPORT.search(c.get("body") or "")):
            entry = json.loads(m[1])
            return {**entry, "report": devicereport.check(entry["report"])}
    return None


def decision(issue: dict) -> str:
    labels = {label["name"] if isinstance(label, dict) else label for label in issue["labels"]}
    return next((d for d in DECISIONS if d in labels), "")


def look(gh: GitHub, issue: dict) -> dict | None:
    """The report of an issue, checked, and said there the first time. None when it cannot be read: said too, once."""
    n = issue["number"]
    comments = gh.all(f"issues/{n}/comments")
    if entry := checked(comments):
        return entry
    try:
        entry = {"by": issue["user"]["login"], "issue": n, "at": issue["created_at"][:10], "report": devicereport.read(issue.get("body") or "")}
    except devicereport.ReportError as e:  # its words are ours, never the report's
        text = f"This report cannot be read ({e}). Send it from wax-player, or edit it: it is checked again."
        if not any(mine(c) and c["body"] == text for c in comments):
            gh.call("POST", f"issues/{n}/comments", {"body": text})
        return None
    gh.call("POST", f"issues/{n}/comments", {"body": comment(entry)})
    return entry


# ── the files ─────────────────────────────────────────────


def model(key: str, reports: list[dict]) -> dict:
    """A model's file, from its reports, the last one last."""
    last = reports[-1]["report"]
    not_ok = {s: v for s, v in last["steps"].items() if v not in ("ok", "skipped", "untested", "off")}
    if any(r["report"]["steps"]["volume"] == "off" for r in reports) and "volume" not in not_ok:
        not_ok["volume"] = "off"  # one owner's setting, said as what the model can do: its volume can be turned on or off
    return {
        "key": key,
        "maker": last["maker"],
        "model": last["model"],
        "status": reports[-1]["status"],
        "people": len(reports),
        "firmware": list(dict.fromkeys(r["report"]["firmware"] for r in reversed(reports) if r["report"]["firmware"]))[:FIRMWARE],
        "not_ok": not_ok,
        "reports": reports,
    }


def _write(path: Path, data: dict) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, indent=1, ensure_ascii=False) + "\n", encoding="utf-8")


def file(folder: Path, entry: dict, status: str) -> None:
    """Put a report in its model's file, in place of an earlier one by the same person; "rejected" takes it out if it was there."""
    r = entry["report"]
    key = devicereport.key(r["maker"], r["model"], r["number"])  # letters, digits, - and / only
    path = folder / "devices" / f"{key}.json"
    before = json.loads(path.read_text(encoding="utf-8"))["reports"] if path.exists() else []
    if status == "rejected":
        reports = [b for b in before if b["issue"] != entry["issue"]]
    else:
        new = {"by": entry["by"], "issue": entry["issue"], "at": entry["at"], "status": status, "report": r}
        reports = [b for b in before if b["by"] != entry["by"]] + [new]
    if reports:
        _write(path, model(key, reports))
    elif path.exists():
        path.unlink()


def lists(folder: Path) -> None:
    """devices.json and the README's table, from the models' files."""
    models = sorted((json.loads(p.read_text(encoding="utf-8")) for p in (folder / "devices").rglob("*.json")), key=lambda d: d["key"])
    _write(folder / "devices.json", {"devices": [{k: v for k, v in d.items() if k != "reports"} for d in models]})
    rows = []
    for d in models:
        cells = (
            f"[{d['maker']} {d['model']}](devices/{d['key']}.json)",
            "Certified" if d["status"] == "certified" else "Works, with limits",
            ", ".join(f"{STEP_NAMES[s]}: {SAID[v]}" for s, v in d["not_ok"].items()),
            ", ".join(map(_code, d["firmware"])),
            f"{d['people']} {'person' if d['people'] == 1 else 'people'}: " + ", ".join(f"#{r['issue']}" for r in d["reports"]),
        )
        rows.append(f"| {' | '.join(cells)} |")
    table = "\n".join(["| Device | | Good to know | Firmware tested | Tested by |", "|---|---|---|---|---|", *rows]) if rows else "No device yet."
    readme = folder / "README.md"
    readme.write_text(_TABLE.sub(lambda m: table + "\n", readme.read_text(encoding="utf-8"), count=1), encoding="utf-8")


def publish(folder: Path, numbers: list[int]) -> bool:
    """Commit and push what changed; False when nothing did."""

    def git(*args: str, ok=(0,)) -> int:
        who = ("-c", f"user.name={AUTHOR}", "-c", "user.email=41898282+github-actions[bot]@users.noreply.github.com")
        done = subprocess.run(["git", "-C", str(folder), *who, *args], check=False)  # nosec B603 B607
        if done.returncode not in ok:
            raise RuntimeError(f"git {args[0]} failed")
        return done.returncode

    git("add", "--all")  # this repository beside it (.wax-player) is in its .gitignore
    if git("diff", "--cached", "--quiet", ok=(0, 1)) == 0:
        return False
    git("commit", "--quiet", "-m", f"Reports {', '.join(f'#{n}' for n in numbers)}" if numbers else "The lists, made again")
    git("push", "--quiet")
    return True


def run(gh: GitHub, folder: Path, push=publish) -> int:
    """Every open report. Returns how many were decided. The files go first: a run cut short after that says the rest next time."""
    decided = []
    for issue in gh.all("issues", state="open", sort="created", direction="asc"):
        if not issue["title"].startswith(PREFIX) or "pull_request" in issue or mine(issue):
            continue
        entry, status = look(gh, issue), decision(issue)
        if entry and status:
            print(f"#{issue['number']}: {status}")
            decided.append((issue["number"], entry, status))
    if gh.dry:
        return len(decided)
    for _, entry, status in decided:
        file(folder, entry, status)
    lists(folder)
    push(folder, [n for n, _, _ in decided])
    for n, _, status in decided:
        gh.call("POST", f"issues/{n}/comments", {"body": THANKS[status]})
        gh.call("PATCH", f"issues/{n}", {"state": "closed", "state_reason": "not_planned" if status == "rejected" else "completed"})
    return len(decided)


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--folder", type=Path, required=True, help="a checkout of wax-player-certified")
    ap.add_argument("--dry-run", action="store_true")
    ap.add_argument("--repo", default=os.environ.get("GITHUB_REPOSITORY") or devicereport.REPO)
    a = ap.parse_args()
    try:
        print(f"{run(GitHub(a.repo, os.environ.get('GITHUB_TOKEN', ''), dry=a.dry_run), a.folder)} decided")
    except urllib.error.HTTPError as e:
        print(f"GitHub answered {e.code} to {e.url}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
