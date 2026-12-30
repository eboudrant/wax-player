"""Shorter titles of episodes: many publishers begin each one with the podcast's name, so that on a phone they all read the same. What nearly
all of them begin with is left out, only where a title is shown: the publisher's own stays beside it. Words in, words out."""

import re
from collections import Counter

LEAST = 5  # episodes: with fewer nobody can tell what is a habit
NEARLY_ALL = 0.8

_SIGN = re.compile(r"\s*[:|\u00b7\u2022]\s+|\s+[-\u2013\u2014/]\s+")  # what stands between two parts of a title: "A: b", "A - b", not "A-b"


def once(title: str) -> str:
    """ "A : A - b" says A twice: "A - b"."""
    for sign in reversed([*_SIGN.finditer(title)][:12]):
        first, rest = title[: sign.start()], title[sign.end() :]
        if first and rest.casefold().startswith(first.casefold()) and not rest[len(first) :][:1].isalnum():
            return rest
    return title


def _parts(title: str, name: str) -> dict[str, str]:
    """What this title may be said to begin with -> what stays of it then: words, never nothing or only a number."""
    found = {title[: s.start()].casefold(): title[s.end() :] for s in [*_SIGN.finditer(title)][:12]}
    if name and title.casefold().startswith(name.casefold()) and title[len(name) :][:1].isspace():
        found.setdefault(name.casefold(), title[len(name) :].lstrip())
    return {first: rest for first, rest in found.items() if first and any(x.isalpha() for x in rest)}


def beginning(titles: list[str], name: str) -> str:
    """What nearly all of a podcast's titles begin with, or ""."""
    if len(titles) < LEAST:
        return ""
    seen = Counter(first for t in titles for first in _parts(once(t), name))
    return max((first for first, n in seen.items() if n >= NEARLY_ALL * len(titles)), key=len, default="")


def short(title: str, begins: str, name: str) -> str:
    said = once(title)
    return _parts(said, name).get(begins, said) if begins else said
