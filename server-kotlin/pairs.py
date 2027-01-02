#!/usr/bin/env python3
"""Holds each Python file beside its Kotlin one: is every function, class, constant, test, text and comment there, in the same order?

  pairs.py [--texts] [name ...]      all pairs, or those named (player, upnp/ssdp, test_turns); --texts: shows each text that is missing

What it cannot tell is whether a line does the same: the tests and a reader do that.
"""

from __future__ import annotations

import ast
import io
import re
import sys
import tokenize
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent  # the Python server
KOTLIN = HERE / "server/src"
NOT = HERE / "not-converted.txt"
KEYWORDS = {"in", "is", "as", "object", "val", "var", "fun", "when", "typealias", "typeof", "interface", "this", "null", "package", "do", "throw", "super"}
GONE = re.compile(r"#\s*(nosec|noqa|fmt:|type: ignore)")


def camel(name: str) -> str:
    """`find_folder_image` -> `findFolderImage`. What begins with a capital, a constant or a class, stays."""
    bare = name.strip("_")
    if not bare or name.startswith("__") or bare[0].isupper() or name.startswith("test_"):
        return name
    lead, tail = name[: len(name) - len(name.lstrip("_"))], name[len(name.rstrip("_")) :]
    first, *rest = bare.split("_")
    out = first + "".join(w[:1].upper() + w[1:] for w in rest)
    return lead + out + tail if lead + out + tail not in KEYWORDS else out + "_"


def pairs() -> list[tuple[str, Path, Path]]:
    out = [("server.py", ROOT / "server.py", KOTLIN / "main/kotlin/main.kt")]
    for f in sorted((ROOT / "server").rglob("*.py")):
        if f.name != "__init__.py":
            name = str(f.relative_to(ROOT / "server").with_suffix(""))
            out.append((name, f, KOTLIN / f"main/kotlin/server/{name}.kt"))
    left_out = {x.split()[0] for x in NOT.read_text().splitlines() if x.strip() and x[0] != "#"} if NOT.exists() else set()
    for f in sorted((ROOT / "tests").glob("*.py")):
        if f.stem not in left_out:
            out.append((f.stem, f, KOTLIN / f"test/kotlin/{f.stem}.kt"))
    return out


def names(tree: ast.Module) -> list[tuple[str, str]]:
    """What a file defines, in its order: ("fun", name), ("class", name), ("val", name)."""
    out = []

    def go(body, inside):
        for n in body:
            if isinstance(n, ast.FunctionDef):
                out.append(("fun", n.name))
                go([x for x in ast.walk(n) if isinstance(x, ast.FunctionDef) and x is not n], True)
            elif isinstance(n, ast.ClassDef):
                out.append(("class", n.name))
                go(n.body, False)
            elif isinstance(n, (ast.Assign, ast.AnnAssign)) and not inside:
                for t in n.targets if isinstance(n, ast.Assign) else [n.target]:
                    out.extend(("val", x.id) for x in ast.walk(t) if isinstance(x, ast.Name) and isinstance(x.ctx, ast.Store))

    go(tree.body, False)
    return out


SPECIAL = {
    "__init__",
    "__enter__",
    "__exit__",
    "__str__",
    "__repr__",
    "__len__",
    "__call__",
    "__getitem__",
    "__slots__",
    "__contains__",
    "__iter__",
    "__eq__",
    "__hash__",
    "__getattr__",
    "_",
}


def flat(x: str) -> str:
    """Without what the two languages write differently: marks, blanks, letters beyond the keyboard, and the names between braces."""
    x = re.sub(r"\$\{'\$'\}", "$", x)
    x = re.sub(r"\\(u[0-9a-fA-F]{4}|x[0-9a-fA-F]{2}|.)", "", x)
    return re.sub(r"[^A-Za-z0-9]+", "", x)


def texts(source: str) -> list[tuple[int, str]]:
    """The texts and the comments that say something, each piece with its line."""
    out, line = [], 0
    for t in tokenize.generate_tokens(io.StringIO(source).readline):
        line = t.start[0]
        if t.type == tokenize.COMMENT and not GONE.search(t.string) and not t.string.startswith("#!"):
            out.append((line, t.string[1:]))
        elif t.type == tokenize.STRING:
            quote = re.match(r"[a-zA-Z]*('''|\"\"\"|'|\")", t.string)
            inside = t.string[quote.end() : -len(quote[1])]
            out += [(line + i, x) for i, x in enumerate(inside.split("\n"))]
        elif t.type == tokenize.FSTRING_MIDDLE:
            out += [(line + i, x) for i, x in enumerate(t.string.split("\n"))]
    return [(n, x) for n, x in out if len(flat(x)) >= 6]


def one(name: str, py: Path, kt: Path, show: bool) -> tuple[int, int, int, int]:
    source = py.read_text()
    if not kt.exists():
        print(f"{name:28} {len(source.splitlines()):6} lines, no Kotlin yet")
        return len(source.splitlines()), 0, 1, 0
    text = kt.read_text()
    at, missing, moved = 0, [], []
    wanted = [(k, n) for k, n in names(ast.parse(source)) if n not in SPECIAL]
    for k, n in wanted:
        word = {
            "fun": r"(?:fun|va[lr]|class)\s+(?:<[^>]*>\s*)?(?:\w+\.)?",
            "class": r"(?:class|object|interface)\s+",
            "val": r"(?:(?:va[lr]|typealias)\s+(?:\([^)]*)?|^\s*|,\s*|;\s*|\()",
        }[k]
        find = re.compile(rf"{word}`?{re.escape(camel(n))}_?`?(?!\w)", re.M)
        m = find.search(text, at) or None
        if m:
            at = m.start() if k == "class" else at if k == "val" else m.start()
        elif find.search(text):
            moved.append(n)
        else:
            missing.append(n)
    whole = flat(text)
    gone = [(n, x.strip()) for n, x in texts(source) if flat(x) not in whole and flat(camel(x)) not in whole]
    a, b = len(source.splitlines()), len(text.splitlines())
    bad = len(missing) + len(gone)
    print(
        f"{name:28} {a:6} {b:6} {100 * b / max(1, a):5.0f} %"
        + (f"   missing: {', '.join(missing)}" if missing else "")
        + (f"   another order: {', '.join(moved)}" if moved else "")
        + (f"   texts not found: {len(gone)}" if gone else "")
    )
    if show:
        for n, x in gone:
            print(f"    {n}: {x[:150]}")
    # what Kotlin calls an Error (no memory, an assertion) is an Exception in Python
    narrow = [n for n, x in enumerate(text.splitlines(), 1) if re.search(r"catch \(\w+: Exception\) \{(?!\s*if \(\w+ !is)", x)]
    narrow = [n for n in narrow if not re.match(r"\s*if \(\w+ !is", text.splitlines()[n])]
    if narrow and not name.startswith("test_") and re.search(r"^\s*except Exception\b", source, re.M):
        print(f"    {len(narrow)} catch (e: Exception) for Python's `except Exception`, which has to be Throwable (README.md): line {', '.join(map(str, narrow))}")
        bad += len(narrow)
    left = len(re.findall(r"\bPY\b|TODO\(|NotImplementedError", text))
    if left:
        print(f"    {left} places not settled")
    return a, b, bad + left, len(wanted)


def main() -> int:
    show = "--texts" in sys.argv
    asked = [a for a in sys.argv[1:] if a != "--texts"]
    rows = [one(*p, show) for p in pairs() if not asked or p[0] in asked]
    a, b, bad, n = (sum(r[i] for r in rows) for i in range(4))
    print(f"{'all':28} {a:6} {b:6}   {n} names, {bad} things missing")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
