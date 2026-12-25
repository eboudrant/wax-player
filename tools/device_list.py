#!/usr/bin/env python3
"""Brings server/devices.json up to date with github.com/eboudrant/wax-player-certified (docs/device-certification.md). Run in a version's
pull request, where the owner sees what changed.

  device_list.py           write the list, and say what changed
  device_list.py --check   only say what would change (exit code 1 when something would)
"""

from __future__ import annotations

import argparse
import json
import sys
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from server import certified, devicereport  # noqa: E402

URL = f"https://raw.githubusercontent.com/{devicereport.REPO}/main/devices.json"


def fetch(url: str = URL) -> dict:
    with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "wax-player"}), timeout=30) as r:  # nosec B310 - GitHub
        return json.loads(r.read())


def changes(old: dict, new: dict) -> list[str]:
    was, now = ({d["key"]: d for d in x["devices"]} for x in (old, new))
    return [
        *(f"+ {k}: {now[k]['status']}, tested by {now[k]['people']}" for k in now if k not in was),
        *(f"- {k}: withdrawn" for k in was if k not in now),
        *(f"~ {k}: {', '.join(f for f in certified.FIELDS if was[k][f] != now[k][f])}" for k in now if k in was and was[k] != now[k]),
    ]


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--check", action="store_true")
    a = ap.parse_args()
    try:
        new = fetch()
    except (OSError, ValueError) as e:
        print(f"the list could not be read: {e}", file=sys.stderr)
        return 2
    if wrong := certified.problems(new):
        print("\n".join(wrong), file=sys.stderr)
        return 2
    diff = changes(json.loads(certified.LIST.read_text(encoding="utf-8")), new)
    print("\n".join(diff) or "nothing changed")
    if diff and not a.check:
        certified.LIST.write_text(json.dumps(new, indent=1, ensure_ascii=False) + "\n", encoding="utf-8")
    return 1 if diff and a.check else 0


if __name__ == "__main__":
    sys.exit(main())
