"""Runs base's own cases, built as a program without Java: run_cases.py PROGRAM [--box WORDS] [--times SECONDS] [--expected Class.test ...]

Each class in a program of its own, as what one remembers must not reach the next one. Last line: how many, and how many failed. Exit code 1 when one failed that
is not expected to."""

import argparse
import os
import re
import shlex
import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("program")
    p.add_argument("--box", default="", help="words before each program: a sandbox")
    p.add_argument("--times", type=float, default=600, help="how long one class may take (seconds)")
    p.add_argument("--expected", nargs="*", default=[], help="cases that cannot pass here")
    a = p.parse_args()
    env = {**os.environ, "CASES": str(HERE.parent / "base/src/test/resources/re_cases.json")}
    good = bad = expected = 0
    for name in subprocess.run([a.program, "-l"], capture_output=True, text=True, check=True).stdout.split():
        try:
            r = subprocess.run([*shlex.split(a.box), a.program, name], capture_output=True, text=True, errors="replace", timeout=a.times, env=env)
            said, code = r.stdout + r.stderr, r.returncode
        except subprocess.TimeoutExpired as e:
            said, code = f"{(e.stdout or b'').decode(errors='replace')}\n  FAIL {name}.?: no end in {a.times:.0f} s", 1
        failed = re.findall(r"^  FAIL (\S+?):", said, re.M) or ([f"{name}.?"] if code else [])
        last = re.search(rf"{name}: (\d+) good", said)
        good += int(last[1]) if last else 0
        unknown = [x for x in failed if x not in a.expected]
        bad += len(unknown)
        expected += len(failed) - len(unknown)
        print(f"{'FAIL' if unknown else 'ok  '} {name}: {last[1] if last else 0} good, {len(failed)} failed{' (as expected here)' if failed and not unknown else ''}", flush=True)
        if unknown:
            print("\n".join("      " + x[:500] for x in said.splitlines() if x.strip() and not re.search(r"(kexe|tests) +0x", x))[-5000:])
    print(f"{good + bad + expected} counted, {bad + expected} differ, {expected} of them known")
    return 1 if bad or not good else 0


if __name__ == "__main__":
    sys.exit(main())
