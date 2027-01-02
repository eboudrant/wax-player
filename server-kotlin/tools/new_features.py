"""What only the Kotlin server has, from new.txt, for the tests that compare it with Python's.

python3 new_features.py      reads the file and shows it; an error when a line is wrong"""

import collections
import json
import re
import sys
import urllib.parse
from pathlib import Path
from typing import NamedTuple

FILE = Path(__file__).with_name("new.txt")
METHODS = ("GET", "POST")
Route = tuple[str, re.Pattern]


class Feature(NamedTuple):
    name: str
    word: str  # "": hello says nothing of it
    routes: list[Route]
    commit: str
    about: str


class Field(NamedTuple):
    feature: str
    side: str  # home, door or both
    routes: list[Route] | None  # None: any
    path: tuple[str, ...]  # "[]": each one of a list
    values: tuple[str, ...]  # (): whatever it is

    def __str__(self) -> str:
        return f"{self.feature}: {'.'.join(self.path)}"


def _routes(text: str) -> list[Route]:
    out = []
    for route in text.split(","):
        method, _, path = route.strip().partition(" ")
        # a whole path, written out at its beginning: a pattern such as /api/.* would hide what differs elsewhere
        if method not in METHODS or not re.match(r"/(?:api|auth|jam|static|media)/[a-z_]+", path) or re.search(r"\.[*+]", path):
            raise ValueError(f"no route, or one that takes in others: {route.strip()}")
        out.append((method, re.compile(path)))
    return out


def _fields(name: str, side: str, routes: str, where: str) -> list[Field]:
    if side not in ("home", "door", "both"):
        raise ValueError(f"home, door or both: {side}")
    out = []
    for one in where.split(","):
        path, _, values = one.strip().partition("=")
        parts = tuple(path.replace("[]", ".[]").split("."))
        if not all(re.fullmatch(r"[a-z][a-z0-9_]*|\[\]", x) for x in parts) or parts[-1] == "[]":
            raise ValueError(f"no field: {one.strip()}")
        if routes == "any" and not (values and side == "door"):
            raise ValueError("any route is for the door only, and for a field whose values are named")
        out.append(Field(name, side, None if routes == "any" else _routes(routes), parts, tuple(values.split("|")) if values else ()))
    return out


def read(text: str) -> tuple[list[Feature], list[Field], dict[str, str]]:
    """ValueError for a line that is not as the file's head says. Last: the files, each with its feature."""
    features: list[Feature] = []
    fields: list[Field] = []
    files: dict[str, str] = {}
    for n, line in enumerate(text.splitlines(), 1):
        if not line.strip() or line.startswith("#"):
            continue
        kind, _, rest = line.partition(" ")
        parts = [x.strip() for x in rest.split(" | ")]
        try:
            if len(parts) != {"feature": 5, "field": 4, "file": 2}.get(kind) or not all(parts):
                raise ValueError("it begins with feature and has five parts, with field and has four, or with file and has two, with ' | ' between them")
            if kind != "feature" and parts[0] not in (f.name for f in features):
                raise ValueError(f"no feature of that name above it: {parts[0]}")
            if kind == "field":
                fields += _fields(*parts)
                continue
            if kind == "file":
                if not re.fullmatch(r"[a-z][a-z0-9-]*\.[a-z]+", parts[1]) or parts[1] in files:  # one name, no folder and no pattern
                    raise ValueError(f"no name of a file, or there twice: {parts[1]}")
                files[parts[1]] = parts[0]
                continue
            name, word, routes, commit, about = parts
            if not re.fullmatch(r"[a-z][a-z0-9_]*", name) or name in (f.name for f in features):
                raise ValueError(f"no name, or there twice: {name}")
            if word != "-" and (not re.fullmatch(r"[a-z][a-z0-9_]*", word) or word in (f.word for f in features)):
                raise ValueError(f"no word, or there twice: {word}")
            if commit != "-" and not re.fullmatch(r"[0-9a-f]{7,40}", commit):
                raise ValueError(f"no commit: {commit}")
            features.append(Feature(name, "" if word == "-" else word, [] if routes == "-" else _routes(routes), commit, about))
        except ValueError as e:
            raise ValueError(f"{FILE.name}, line {n}: {e}") from None
    for f in features:
        if not f.word and not f.routes and f.name not in (x.feature for x in fields):
            raise ValueError(f"{FILE.name}: {f.name} has no word, no route and no field")
    return features, fields, files


FEATURES, FIELDS, FILES = read(FILE.read_text(encoding="utf-8"))
TAKEN: collections.Counter = collections.Counter()  # how often each of `expected` came, in this program


def _path(request: bytes) -> tuple[str, str]:
    """Method and path of a request as both servers read them. HEAD is asked as GET is."""
    method, _, rest = request.partition(b"\r\n")[0].decode("latin-1").partition(" ")
    try:
        path = urllib.parse.urlparse(rest.split(" ")[0]).path.rstrip("/")
    except ValueError:
        path = ""
    return "GET" if method == "HEAD" else method, path


def _is_one(routes: list[Route], method: str, path: str) -> bool:
    return any(m == method and route.fullmatch(path) for m, route in routes)


def asked(request: bytes) -> Feature | None:
    """The feature whose own route this request asks for."""
    return next((f for f in FEATURES if _is_one(f.routes, *_path(request))), None)


_decode = json.JSONDecoder().raw_decode
_blank = re.compile(r"[ \t\r\n]*")


def _next(text: str, at: int) -> int:
    return _blank.match(text, at).end()


def _members(text: str, at: int) -> list[tuple[str, int, int, int]]:
    """Of the object at this place: each name, where its member begins, where the value does, and where both end."""
    out, at = [], _next(text, at + 1)
    while text[at] != "}":
        name, end = _decode(text, at)
        value = _next(text, _next(text, end) + 1)
        _, over = _decode(text, value)
        out.append((name, at, value, over))
        at = _next(text, over)
        if text[at] == ",":
            at = _next(text, at + 1)
    return out


def _places(text: str, at: int, path: tuple[str, ...], values: tuple[str, ...], theirs) -> list[tuple[int, int]]:
    """What has to go for this field to be gone, with the comma beside it. Of a name that is there twice in one object only the first.

    `theirs`: what Python's answer has at the same place. Where it has the field too, it stays, and is compared."""
    if path[0] == "[]":
        out: list[tuple[int, int]] = []
        if text[at] != "[":
            return out
        at, n = _next(text, at + 1), 0
        while text[at] != "]":
            out += _places(text, at, path[1:], values, theirs[n] if isinstance(theirs, list) and n < len(theirs) else None)
            at, n = _next(text, _decode(text, at)[1]), n + 1
            if text[at] == ",":
                at = _next(text, at + 1)
        return out
    if text[at] != "{":
        return []
    all_ = _members(text, at)
    n = next((n for n, m in enumerate(all_) if m[0] == path[0]), None)
    if n is None:
        return []
    _, begin, value, end = all_[n]
    there = isinstance(theirs, dict) and path[0] in theirs
    if len(path) > 1:
        return _places(text, value, path[1:], values, theirs[path[0]] if there else None)
    if there or values and _decode(text, value)[0] not in values:
        return []
    return [(all_[n - 1][3], end) if n else (begin, all_[1][1] if len(all_) > 1 else end)]


def _read(text: str):
    try:
        return json.loads(text)
    except ValueError:
        return None


def _cut(text: str, fields: list[Field], theirs: str) -> str:
    answer = _read(theirs)
    for f in fields:
        if f'"{f.path[-1]}"' not in text:
            continue
        for begin, end in reversed(_places(text, _next(text, 0), f.path, f.values, answer)):
            TAKEN[str(f)] += 1
            text = text[:begin] + text[end:]
    return text


_EVENT = re.compile(r"(?m)^(data: )(\{.*\})$")  # a line of /api/events


def without(answer: bytes, request: bytes = b"", door: bool = False, theirs: bytes = b"") -> bytes:
    """Kotlin's answer without the words and fields of new.txt. What is left keeps every byte.

    `request`: its first line is enough. `theirs`: Python's answer to the same one: a field that it has too is not taken out."""
    if m := re.search(rb'"can": \[([^\]]*)\]', answer):
        words = m[1].split(b", ")
        for f in FEATURES:
            if f.word and (word := f'"{f.word}"'.encode()) in words:
                words.remove(word)
                TAKEN[f"{f.name}: {f.word} in hello"] += 1
        answer = answer[: m.start(1)] + b", ".join(words) + answer[m.end(1) :]
    method, path = _path(request)
    mine = [f for f in FIELDS if f.side in ("both", "door" if door else "home") and (f.routes is None or _is_one(f.routes, method, path))]
    if not mine or not answer:
        return answer
    try:
        text, other = answer.decode("utf-8", "surrogateescape"), theirs.decode("utf-8", "surrogateescape")
        if text.lstrip()[:1] in ("{", "["):
            text = _cut(text, mine, other)
        else:
            others = iter(_EVENT.findall(other))
            text = _EVENT.sub(lambda m: m[1] + _cut(m[2], mine, next(others, ("", ""))[1]), text)
        return text.encode("utf-8", "surrogateescape")
    except (ValueError, IndexError):  # no JSON: compared as it is
        return answer


def plain_routes() -> list[tuple[str, str]]:
    """(feature, path) of the routes that can be asked as they stand in the file: GET, and no pattern in the path."""
    return [(f.name, route.pattern) for f in FEATURES for method, route in f.routes if method == "GET" and re.fullmatch(r"[\w/]+", route.pattern)]


def expected() -> set[str]:
    """What has to come in a whole run, as TAKEN has it: what the file names and Kotlin doesn't have is a line that lies."""
    return {f"{f.name}: {f.word} in hello" for f in FEATURES if f.word} | {f"{name}: GET {path}" for name, path in plain_routes()} | {str(f) for f in FIELDS}


def wrong(one: list[str], two: list[str]) -> list[str]:
    """Where the words are not as the file says. `one`, `two`: what Python's hello and Kotlin's can do. That a word never comes is for a whole run to say: some are
    only there with something turned on."""
    words = [f.word for f in FEATURES if f.word]
    out = [f"{word} is in new.txt, and Python's hello says it too: the line has to go" for word in words if word in one]
    return out + [f"Kotlin's hello says {word}, and neither Python's nor new.txt does" for word in two if word not in one and word not in words]


if __name__ == "__main__":
    for f in FEATURES:
        print(f"{f.name} ({f.commit}): {f.about}\n    hello: {f.word or '-'}; routes: {', '.join(f'{m} {r.pattern}' for m, r in f.routes) or '-'}")
        for x in FIELDS:
            if x.feature == f.name:
                print(
                    f"    field {'.'.join(x.path)}{' = ' + ' or '.join(x.values) if x.values else ''}, {x.side}, {'any route' if x.routes is None else ', '.join(f'{m} {r.pattern}' for m, r in x.routes)}"
                )
    sys.exit(0)
