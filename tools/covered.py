#!/usr/bin/env python3
"""Which lines of the server the tests run, and which ways out of a decision (`if`, `and`, `or`, `while`). Standard library only, Python 3.14 or newer.

  covered.py [-j JOBS] [--missing] [--json FILE] [words...]     the words choose tests, as for run_tests.py

A line counts when it ran at least once in any test, also in a server that a test started as a program of its own. That a line ran does not say
that a test would notice if it were wrong: this finds what no test looks at, no more.
"""

from __future__ import annotations

import argparse
import dis
import json
import os
import subprocess
import sys
import tempfile
from pathlib import Path
from types import CodeType

ROOT = Path(__file__).resolve().parent.parent


def codes(code: CodeType):
    """All that can run in a file, without what Python makes of the types written at a function: only a tool would ask for those."""
    yield code
    for c in code.co_consts:
        if isinstance(c, CodeType) and c.co_name != "__annotate__":
            yield from codes(c)


def there(file: Path) -> tuple[set[int], dict[tuple, int]]:
    """The lines of a file that can run, and each way out of its branches with its line."""
    lines: set[int] = set()
    ways: dict[tuple, int] = {}
    for c in codes(compile(file.read_text(), str(file), "exec")):
        at = {start: line for start, end, line in c.co_lines()}
        # a function's first line, where it begins, is no line of its body: its caller's def ran it
        lines |= {n for s, n in at.items() if n and not (n == c.co_firstlineno and c.co_name != "<module>" and c.co_name[0] != "<")}
        starts = sorted(at)
        before, chosen = ["", ""], set()  # the jumps that somebody wrote: an `if`, `and`, `or`, `while`
        for i in dis.get_instructions(c):
            if i.opname.startswith("POP_JUMP_IF") and not {"WITH_EXCEPT_START", "CHECK_EXC_MATCH", "CHECK_EG_MATCH"} & set(before):
                chosen.add(i.offset)
            if i.opname not in ("NOT_TAKEN", "CACHE"):
                before = [before[1], i.opname]
        for origin, left, right in c.co_branches():
            if origin not in chosen:  # the end of a loop, an error of another kind, the way out of a `with`: no decision
                continue
            line = at[max(s for s in starts if s <= origin)] or c.co_firstlineno
            for to in (left, right):
                ways[(c.co_qualname, c.co_firstlineno, origin, to)] = line
    return lines, ways


def told(folder: Path) -> tuple[dict[str, set], dict[str, set]]:
    lines: dict[str, set] = {}
    ways: dict[str, set] = {}
    for f in folder.glob("*.txt"):
        for row in f.read_text().splitlines():
            kind, file, *rest = row.split("\t")
            if kind == "L":
                lines.setdefault(file, set()).add(int(rest[0]))
            else:
                ways.setdefault(file, set()).add((rest[0], *map(int, rest[1:])))
    return lines, ways


def spans(numbers: list[int]) -> str:
    out: list[list[int]] = []
    for n in numbers:
        if out and n == out[-1][1] + 1:
            out[-1][1] = n
        else:
            out.append([n, n])
    return ", ".join(f"{a}-{b}" if b > a else str(a) for a, b in out)


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("-j", "--jobs", default="")
    p.add_argument("--missing", action="store_true", help="name the lines that did not run, and the lines with a way out never taken")
    p.add_argument("--json", metavar="FILE", help="write the numbers of each file there")
    p.add_argument("words", nargs="*")
    a = p.parse_args()
    if sys.version_info < (3, 14):
        sys.exit("needs Python 3.14 or newer")
    with tempfile.TemporaryDirectory(prefix="wax-covered-") as to:
        env = {**os.environ, "WAX_COVERED_ROOT": str(ROOT), "WAX_COVERED_TO": to, "TESTS_PATH": str(ROOT / "tools" / "covering")}
        r = subprocess.run([sys.executable, str(ROOT / "tools/run_tests.py"), *(["-j", a.jobs] if a.jobs else []), *a.words], env=env, check=False)
        lines, ways = told(Path(to))
    files = ["server.py", *sorted(str(f.relative_to(ROOT)) for f in (ROOT / "server").rglob("*.py"))]
    numbers, sums = {}, [0, 0, 0, 0]
    print(f"\n{'':32} {'lines':>7} {'ran':>7} {'%':>6}   {'ways':>6} {'taken':>6} {'%':>6}")
    for file in files:
        can, out = there(ROOT / file)
        if not can:
            continue
        ran, took = can & lines.get(file, set()), out.keys() & ways.get(file, set())
        row = [len(can), len(ran), len(out), len(took)]
        sums = [x + y for x, y in zip(sums, row, strict=True)]
        never = sorted(can - ran)
        half = sorted({line for way, line in out.items() if way not in took and line not in never})
        numbers[file] = {"lines": row[0], "ran": row[1], "ways": row[2], "taken": row[3], "never": never, "half": half}
        print(f"{file:32} {row[0]:7} {row[1]:7} {100 * row[1] / row[0]:6.1f}   {row[2]:6} {row[3]:6} {100 * row[3] / max(1, row[2]):6.1f}")
        if a.missing and (never or half):
            print(f"    never ran: {spans(never) or '-'}\n    one way only: {spans(half) or '-'}")
    print(f"{'all':32} {sums[0]:7} {sums[1]:7} {100 * sums[1] / sums[0]:6.1f}   {sums[2]:6} {sums[3]:6} {100 * sums[3] / max(1, sums[2]):6.1f}")
    if a.json:
        Path(a.json).write_text(json.dumps(numbers, indent=1))
    return r.returncode


if __name__ == "__main__":
    sys.exit(main())
