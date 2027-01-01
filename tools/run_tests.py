#!/usr/bin/env python3
"""The unit tests, several files at a time, each in a process of its own: the same tests as `python -m unittest discover -s tests`, in about a
fifth of the time, as most of them wait (a renderer, a server, a trial) rather than work.

  run_tests.py [-j JOBS] [words...]     the words choose files, classes or tests by a part of their name

A file runs whole, in its order. A class that says `apart = True` (slow, and each test stands alone) is dealt out a few tests at a time.
The run fails if a test fails, or if fewer tests ran than were found. Standard library only.
"""

from __future__ import annotations

import argparse
import os
import re
import subprocess
import sys
import tempfile
import time
import unittest
from concurrent.futures import ThreadPoolExecutor, as_completed
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
TESTS = ROOT / "tests"
APART = 3  # tests at a time, of a class whose tests stand alone
EXTRA = [p for p in [os.environ.get("TESTS_PATH", "")] if p]  # tools/covered.py: what looks on
LIMIT = 600  # seconds: a file that hangs does not hold the run for hours
RAN = re.compile(r"^Ran (\d+) tests? in ", re.M)


def found() -> list[unittest.TestCase]:
    def flat(suite):
        for t in suite:
            yield from flat(t) if isinstance(t, unittest.TestSuite) else (t,)

    sys.path[:0] = [str(ROOT), str(TESTS)]
    return list(flat(unittest.TestLoader().discover(str(TESTS), top_level_dir=str(TESTS))))


def units(tests: list[unittest.TestCase]) -> list[list[str]]:
    """What one process runs: the names of its tests, the slow ones first, as the last to start is the last to end."""
    apart: dict[str, list[str]] = {}
    whole: dict[str, list[str]] = {}
    for t in tests:
        module, name = type(t).__module__, unittest.TestCase.id(t)  # a test class may have an id() of its own
        if module.startswith("unittest."):  # a file that does not load: unittest's own stand-in for it
            whole.setdefault(name, []).append(name.rsplit(".", 1)[-1])
        elif getattr(type(t), "apart", False):
            apart.setdefault(f"{module}.{type(t).__qualname__}", []).append(name)
        else:
            whole.setdefault(module, []).append(name)
    first = [names[i::n] for names in apart.values() for n in [-(-len(names) // APART)] for i in range(n)]
    return first + sorted(whole.values(), key=len, reverse=True)


def run(names: list[str]) -> tuple[list[str], int, str, float]:
    began = time.monotonic()
    with tempfile.TemporaryDirectory(prefix="wax-tests-") as data:
        env = {**os.environ, "PYTHONPATH": os.pathsep.join([*EXTRA, str(ROOT), str(TESTS)]), "PYTHONUNBUFFERED": "1", "DATA_DIR": data}
        try:
            r = subprocess.run(
                [sys.executable, "-m", "unittest", "-v", *names], cwd=ROOT, env=env, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT, timeout=LIMIT, check=False,
            )  # fmt: skip
            code, out = r.returncode, r.stdout.decode("utf-8", "replace")
        except subprocess.TimeoutExpired as e:
            code, out = 1, (e.stdout or b"").decode("utf-8", "replace") + f"\nnot over after {LIMIT} s\n"
    return names, code, out, time.monotonic() - began


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("-j", "--jobs", type=int, default=max(4, (os.cpu_count() or 4) * 2))
    p.add_argument("words", nargs="*")
    a = p.parse_args()
    tests = [t for t in found() if not a.words or any(w in unittest.TestCase.id(t) for w in a.words)]
    if not tests:
        print("no test has such a name")
        return 1
    began, ran, failed = time.monotonic(), 0, []
    with ThreadPoolExecutor(a.jobs) as pool:
        for job in as_completed([pool.submit(run, names) for names in units(tests)]):
            names, code, out, seconds = job.result()
            print(f"\n── {names[0] if len(names) == 1 else names[0].split('.')[0]} ({len(names)} tests, {seconds:.1f} s)\n{out.rstrip()}", flush=True)
            m = RAN.findall(out)
            ran += int(m[-1]) if m else 0
            if code:
                failed.append(names[0].split(".")[0])
    print(f"\n{'=' * 70}\n{ran} of {len(tests)} tests in {time.monotonic() - began:.1f} s, {a.jobs} at a time")
    if failed:
        print(f"FAILED: {', '.join(sorted(set(failed)))}")
    elif ran != len(tests):
        print(f"FAILED: {len(tests) - ran} tests did not run")
    else:
        print("OK")
    return 1 if failed or ran != len(tests) else 0


if __name__ == "__main__":
    sys.exit(main())
