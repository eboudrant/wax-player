"""Is this program the server? Called by proof.sh, which has shut the network. proof.py PROGRAM [TESTS]

PARTS="cases start pair both jam device crowd episodes restore memory resets nolog launcher starter" (all of them): with fewer the last line says so, and the exit code is 3 when they are good.
SHARE=2/8: of `pair` the part of the second of eight machines. Never the whole either, whatever PARTS says: told in the last line, exit code 3.
EXPECTED="Class.test ...": of base's cases those that cannot pass on this machine, as it lacks what they call (ps, kill). They are told at the end."""

import collections
import hashlib
import importlib.util
import os
import platform
import re
import shlex
import subprocess
import sys
import tempfile
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import new_features  # noqa: E402
import routes  # noqa: E402

HERE = Path(__file__).resolve().parent
KOTLIN = HERE.parent
ROOT = KOTLIN.parent  # the Python server
STEPS = ("jam", "device", "crowd", "episodes")  # both.py runs these only when they are named
ALL = ("cases", "start", "pair", "both", *STEPS, "restore", "memory", "resets", "nolog", "launcher", "starter")
KNOWN = [line.split(None, 1) for line in (HERE / "known.txt").read_text().splitlines() if line.strip() and not line.startswith("#")]


CAME: collections.Counter = collections.Counter()  # what new.txt names and Kotlin's answers had, in all parts together


def known(part: str) -> list[str]:
    return [words.strip() for p, words in KNOWN if p == part]


def run(name: str, *words: str) -> tuple[int, str]:
    """A tool, and what it said, which is shown as it comes."""
    if not (KOTLIN / name).is_file():
        print(f"  {name} is missing")
        return 1, ""
    p = subprocess.Popen([sys.executable, "-B", str(KOTLIN / name), *words], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors="replace")
    said = []
    for line in p.stdout:
        print("  " + line, end="", flush=True)
        said.append(line)
        if m := re.match(r"\s*new, (\d+) times: (.+)", line):
            CAME[m[2]] += int(m[1])
    return p.wait(), "".join(said)


def result(said: str) -> tuple[int, int, int] | None:
    """(counted, differ, known): the lines that say so, added up."""
    all_ = [(int(a), int(b), int(c or 0)) for a, b, c in re.findall(r"(\d+) counted, (\d+) differ(?:, (\d+) of them known)?", said)]
    return tuple(map(sum, zip(*all_, strict=True))) if all_ else None


def unittests(said: str) -> tuple[int, int, int] | None:
    """The same of Python's own tests; those left out are not counted."""
    ran, left = re.search(r"^Ran (\d+) tests?", said, re.M), re.search(r"skipped=(\d+)", said)
    return (int(ran[1]) - int(left[1] if left else 0), sum(map(int, re.findall(r"(?:failures|errors)=(\d+)", said))), 0) if ran else None


def both(program: str, python: str, work: Path, *more: str) -> tuple[int, int, int] | None:
    code, said = run("both.py", "--one", python, "--two", program, "--work", str(work), *more)
    last = re.search(r"(\d+) steps, \d+ routes, (\d+) differences", said)
    if not last or code not in (0, 1):
        return None
    shown = re.split(r"^(?=DIFF step )", said, flags=re.M)[1:]
    return int(last[1]), int(last[2]), sum(any(w in x for w in known("both")) for x in shown)


def music(work: Path) -> Path:
    spec = importlib.util.spec_from_file_location("both", KOTLIN / "both.py")
    tool = importlib.util.module_from_spec(spec)
    sys.dont_write_bytecode = True
    spec.loader.exec_module(tool)
    return tool.music(work)


def main(words: list[str]) -> int:
    if not words:
        print(__doc__)
        return 2
    sys.stdout.reconfigure(line_buffering=True)
    program = Path(words[0]).resolve()
    tests = Path(words[1]).resolve() if len(words) > 1 else program.parent / "tests"
    parts = os.environ.get("PARTS", "").split() or list(ALL)
    if set(parts) - set(ALL):
        print(f"no such part: {set(parts) - set(ALL)}")
        return 2
    if code := subprocess.run([sys.executable, "-I", str(HERE / "shut.py"), "--look"]).returncode:
        return code
    lacking = os.environ.get("EXPECTED", "").split()
    command, python = shlex.quote(str(program)), f"{shlex.quote(sys.executable)} server.py"
    table, bad = [], False
    with tempfile.TemporaryDirectory(prefix="proof-") as t:
        work = Path(os.environ.get("PROOF_WORK") or t)
        songs = str(music(work))
        os.environ["ROUTES"] = asked = str(work / "routes.jsonl")  # the tests add to it what each route answered
        Path(asked).unlink(missing_ok=True)
        for part in parts:
            print(f"\n== {part}")
            began, code, got, said = time.monotonic(), 1, None, ""
            if part == "cases" and not os.access(tests, os.X_OK):
                print(f"  {tests} is missing")
            elif part == "cases":
                code, said = run("tools/run_cases.py", str(tests), "--expected", *known("cases"), *lacking)
            elif part == "launcher" and not os.access(program.parent / "launcher-try", os.X_OK):
                print(f"  {program.parent / 'launcher-try'} is missing")
            elif part == "launcher":
                code, said = run("launcher/src/native/try_launcher.py", str(program.parent / "launcher-try"))
                got = unittests(said)
            elif part == "starter":
                code, said = run("starter/try_starter.py", str(program), str(ROOT))
            elif part == "start":
                code, said = run("tools/start.py", "--music", songs, "--python", python, command)
            elif part == "restore":
                code, said = run("tools/restore.py", "--work", str(work), "--one", python, "--two", command)
            elif part == "pair":
                code, said = run("tools/pair.py", "--one", python, "--two", command)
            elif part == "resets":
                code, said = run("tools/resets.py", "--work", str(work), "--python", python, command)
            elif part == "nolog":
                code, said = run("tools/nolog.py", "--music", songs, "--cwd", str(ROOT), str(program))
            elif part == "both" or part in STEPS:
                got = both(command, python, work, *(["--steps", part] if part in STEPS else []))
                code = 0 if got else 1
            else:
                code, _ = run("tools/memory.py", "--music", songs, "--cwd", str(ROOT), "--limit", os.environ.get("LIMIT", "512"), str(program))
                got = (1, code, 0)
                print("  Python's beside it:")
                run("tools/memory.py", "--music", songs, "--cwd", str(ROOT), sys.executable, "server.py")
            got = got or result(said)
            # what counts nothing proves nothing
            good = got is not None and got[0] > 0 and got[1] <= got[2] and (code == 0 or got[1] > 0)
            bad |= not good
            told = f"{got[0]} counted, {got[1]} differ" + (f", {got[2]} of them known" if got[2] else "") if got else "did not run to its end"
            table.append(f"{part:<7} {'GOOD' if good else 'RED '}  {told}, {time.monotonic() - began:.0f} s")
        bare, idle, reasoned = routes.judge(routes.read(Path(asked)))
    whole_run = {"pair", "both", *STEPS} <= set(parts)
    if whole_run:  # a route that both only refuse was not compared
        bad |= bool(bare)
        table.append(f"routes  {'RED ' if bare else 'GOOD'}  {len(bare) + reasoned} only refused, {len(bare)} of them without a reason in refused.txt")
        print("\n== routes", *(f"  only refused by both, so nothing of it was compared: {r}" for r in bare), *(f"  a line of refused.txt that is not needed: {r}" for r in idle), sep="\n")
    if whole_run:  # all that new.txt names has to have come
        fields = new_features.expected()
        never = sorted(fields - set(CAME))
        bad |= bool(never)
        table.append(f"new     {'RED ' if never else 'GOOD'}  {len(fields)} counted, {len(never)} differ" + (f": never came: {', '.join(never)}" if never else ""))
    print("\n" + "\n".join(table))
    print(f"program SHA-256 {hashlib.sha256(program.read_bytes()).hexdigest()}  {program.stat().st_size} bytes, {platform.machine()}, {' '.join(platform.libc_ver())}")
    if lacking:
        print(f"said beforehand that they cannot pass here: {' '.join(lacking)}")
    share = os.environ.get("SHARE", "1/1")
    whole = not set(ALL) - set(parts) and share == "1/1"
    only = "good, but only a part of it was asked for" + (f", SHARE={share}" if share != "1/1" else "")
    print(f"proof: {'RED' if bad else 'GOOD' if whole else only}")
    return 1 if bad else 0 if whole else 3


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
