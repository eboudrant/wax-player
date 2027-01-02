"""Which routes only ever refused, in all tests of a run together? Two servers that both say 404 agree, and nothing of the route was compared.

The tests note here what each route answered: both.py all of its steps, raw.py only what was answered. With ROUTES=FILE in the environment they add it to that file at
their end, and proof.py judges: a route that both.py asked and that no test ever got an answer below 400 from is red, unless refused.txt names it with a reason.
A line of refused.txt that was not needed in a whole run is told.

    python3 routes.py FILE      shows what the file says"""

import collections
import json
import os
import re
import sys
from pathlib import Path

FILE = Path(__file__).with_name("refused.txt")
ASKED: dict[str, set[int]] = collections.defaultdict(set)  # "GET /api/albums/<id>" -> statuses
_ids = re.compile(r"(?<=/)\d+(?=/|\.|$)")


def note(route: str, one: int, two: int) -> None:
    """What both answered. A 200 of one alone is no answer: that is told as a difference elsewhere."""
    ASKED[route].add(max(one, two) if one and two else 0)


def note_bytes(request: bytes, one: bytes, two: bytes) -> None:
    """The same for what goes over the line, and only when it was answered: raw.py asks much that is not there."""
    m = re.match(rb"([A-Z]+) (/[\w/.-]*)", request)
    said = [re.match(rb"HTTP/1\.[01] ([1-3]\d\d) ", x) for x in (one, two)]
    if m and all(said):
        ASKED[f"{m[1].decode()} {_ids.sub('<id>', m[2].decode())}"].add(max(int(x[1]) for x in said))


def keep() -> None:
    if where := os.environ.get("ROUTES"):
        with open(where, "a", encoding="utf-8") as f:
            f.write(json.dumps({r: sorted(s) for r, s in ASKED.items()}) + "\n")


def read(where: Path) -> dict[str, set[int]]:
    out: dict[str, set[int]] = collections.defaultdict(set)
    for line in where.read_text(encoding="utf-8").splitlines() if where.exists() else ():
        for route, statuses in json.loads(line).items():
            out[route] |= set(statuses)
    return out


def answered(statuses: set[int]) -> bool:
    return any(0 < s < 400 for s in statuses)


def only_refused(asked: dict[str, set[int]]) -> list[str]:
    """Without those that are there for another method only: a GET of what is posted has to be refused."""
    paths = {r.partition(" ")[2] for r, s in asked.items() if answered(s)}
    return sorted(r for r, s in asked.items() if r[:1] == r[:1].upper() != "(" and not answered(s) and not (r.partition(" ")[2] in paths and s <= {404, 405, 501}))


def reasons() -> list[tuple[re.Pattern, str]]:
    out = []
    for n, line in enumerate(FILE.read_text(encoding="utf-8").splitlines(), 1):
        if not line.strip() or line.startswith("#"):
            continue
        route, _, why = line.partition(" | ")
        if not re.match(r"(?:GET|POST|HEAD|\[A-Z\]\+|\(\?:GET\|(?:HEAD|POST)\)) /", route) or not why.strip():
            raise ValueError(f"{FILE.name}, line {n}: a route, ' | ' and a reason: {line}")
        out.append((re.compile(route.strip()), why.strip()))
    return out


def judge(asked: dict[str, set[int]]) -> tuple[list[str], list[str], int]:
    """(routes without a reason, lines that no route needs, routes with a reason)"""
    refused, known = only_refused(asked), reasons()
    bare = [r for r in refused if not any(p.fullmatch(r) for p, _ in known)]
    return [f"{r} ({', '.join(map(str, sorted(asked[r])))})" for r in bare], [p.pattern for p, _ in known if not any(p.fullmatch(r) for r in refused)], len(refused) - len(bare)


if __name__ == "__main__":
    everything = read(Path(sys.argv[1]))
    bare, idle, known = judge(everything)
    print(f"{len(everything)} routes; only refused, without a reason in refused.txt:", *(bare or ["none"]), sep="\n  ")
    print(f"with a reason: {known}; lines that were not needed:", *(idle or ["none"]), sep="\n  ")
    sys.exit(1 if bare else 0)
