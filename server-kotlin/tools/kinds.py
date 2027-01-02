#!/usr/bin/env python3
"""Values of the wrong kind in every field of every request with a body: do two servers answer them the same, and go on?

    python3 kinds.py --one PORT --two PORT [--door-one PORT --door-two PORT] [--token FILE]     as raw.py, whose requests these are

A text where a list of numbers is expected, a number in a list of maps: in Python an error that is caught, or an answer. A program that takes the value for what
it is not reads its memory as something else. Here each field that raw.py posts gets each value of WRONG, and each path all the names that the server's source
reads from a body, with one such value each. As an admin at home; at the port for outside as a device.

Known differences, the two lines for each, and the last line: as raw.py."""

import json
import re
import sys
from pathlib import Path

import raw

KNOWN: tuple[tuple[str, str, str], ...] = (
    (
        r'home admin POST /api/browser/select \{"address": 10{30},',
        r'body: .*"connected": (true|false), .*"error": "(A browser is not answering[^"]*)?"\} \|\| .*"connected": (true|false), .*"error": "(A browser is not answering[^"]*)?"\}$',
        "timing: this browser closed about a second before, and the player polls its device every 0.9 to 1.1 s, at random, in both servers",
    ),
    (
        r'.*POST /api/like \{("kind": "x", "id"|"address"): 1(0{30}|e\+308)[,}]',
        r"first line: HTTP/1\.0 400 .* \|\| HTTP/1\.0 404 ",
        "a number beyond 2^63 for a kind that there is not: Python looks at the kind first, Kotlin at the number; both refuse it (server-kotlin/README.md, Large numbers)",
    ),
    (
        r'.*POST /api/player/seek \{"address": 1(0{30}|e\+308),',
        r'body: .*"position": 1e\+30?8?, .* \|\| .*"position": 9\.223372036854776e\+18, ',
        "a place in a track beyond 2^63 seconds: Kotlin says the nearest number that fits (server-kotlin/README.md, Large numbers)",
    ),
)
MIXED = ["x", 1, None, {}, [], 1.5, True, {"id": "x"}]
WRONG = (None, True, 0, -1, 1.5, 10**30, 1e308, "", "x", "1", [], [1], ["x"], [None], [[]], [{}], [[1, "x"]], [{"id": [], "album_id": {}, "keep_id": "x"}], MIXED, {}, {"a": 1}, {"1": MIXED},
         {"x": {"x": {"x": []}}})  # fmt: skip
KOTLIN = Path(__file__).resolve().parents[1]
SOURCE = KOTLIN.parent / "server"
LEFT_OUT = ("/api/backup/restore", "/api/update")  # with a good word these change the program or its data


def names() -> list[str]:
    """Every name that the server reads from a body."""
    found = sorted({n for p in SOURCE.glob("*.py") for n in re.findall(r"""body(?:\.get\(|\[)["'](\w+)["']""", p.read_text(encoding="utf-8"))})
    if not found:
        sys.exit(f"no server to read in {SOURCE}")
    return found


def bodies(song: int, album: int) -> list[tuple[str, dict]]:
    out, whole = [], names()
    for path, body in raw.POSTS:
        path = raw.filled(path, song, album)
        if isinstance(body, dict) and path not in LEFT_OUT:
            out += [(path, {**raw.filled(body, song, album), name: value}) for name in body for value in WRONG]
    for path in dict.fromkeys(path for path, _ in out):
        out += [(path, dict.fromkeys(whole, value)) for value in WRONG]
    seen: dict = {}
    return [x for x in out if seen.setdefault(json.dumps(x), x) is x]


def main() -> int:
    servers, keys = raw.start(__doc__)
    found = raw.Found(KNOWN)
    admin, device, client = f"X-Wax-Admin: {keys['admin']}", f"X-Wax-Key: {keys['device']}", f"X-Wax-Client: {raw.BROWSER}"
    for path, body in bodies(*raw.a_song(servers[0], keys)):
        text = json.dumps(body)
        for who, door, heads in (("home admin", False, (admin, client, "X-Wax-Profile: main")), ("door device", True, (device, client))):
            if door and not servers[0].door:
                continue
            found.counted += 1
            name = f"{who} POST {path} {text[:90]}"
            if told := raw.differs(servers, door, raw.request("POST", path, *heads, body=body)):
                found.note(name, *told)
                if "<nobody there>" in told[1] + told[2]:
                    print("one of them is gone after this request")
                    return found.tell()
    return found.tell()


if __name__ == "__main__":
    sys.exit(main())
