"""Shorter titles of episodes: many publishers begin each one with the podcast's name, so that on a phone they all read the same. What nearly
all of them begin with is left out, only where a title is shown: the publisher's own stays beside it. Words in, words out."""

import re
from collections import Counter

LEAST = 5  # episodes: with fewer nobody can tell what is a habit
NEARLY_ALL = 0.8
LETTERS = 4  # of the podcast's name: "The" alone says nothing

_SIGN = re.compile(r"\s*[:|\u00b7\u2022]\s+|\s+[-\u2013\u2014/]\s+")  # what stands between two parts of a title: "A: b", "A - b", not "A-b"
_WORD = re.compile(r"\S+")
_NUMBER = re.compile(r"\s+[#(\[]?\d")


def _begins(title: str, first: str) -> bool:
    return bool(first) and title[: len(first)].casefold() == first.casefold()  # of the same length: what follows is cut there


def once(title: str) -> str:
    """ "A : A - b" says A twice: "A - b". Not a number: "7: 7 rules"."""
    for sign in reversed([*_SIGN.finditer(title)][:12]):
        first, rest = title[: sign.start()], title[sign.end() :]
        if any(x.isalpha() for x in first) and _begins(rest, first) and not rest[len(first) :][:1].isalnum():
            return rest
    return title


def _parts(title: str, name: str) -> dict[str, str]:
    """What this title may be said to begin with -> what stays of it then: words, never nothing or only a number. After a part that ends with a
    sign also the first words of the podcast's name: "Otto Brandt : Night Drive May" in "Night Drive with Otto Brandt"."""
    found: dict[str, str] = {}
    names = name.casefold().split()[:12]
    for sign in [*_SIGN.finditer(title)][:12]:
        first, rest = _SIGN.sub("\0", title[: sign.start()]).casefold(), title[sign.end() :]
        found.setdefault(first, rest)
        said = ""
        for word, own in zip(_WORD.finditer(rest), names, strict=False):  # as far as both go
            if word[0].casefold() != own:
                break
            said = f"{said} {own}".strip()
            if sum(x.isalpha() for x in said) >= LETTERS:
                found.setdefault(f"{first}\0{said}", _after(rest[word.end() :]))
    if _begins(title, name) and _NUMBER.match(title, len(name)):  # without a sign it may be a part of what is said: "Night Drive with Rain"
        found.setdefault(name.casefold(), title[len(name) :].lstrip())
    return {first: rest for first, rest in found.items() if first and any(x.isalpha() for x in rest)}


def _after(rest: str) -> str:
    sign = _SIGN.match(rest)
    return rest[sign.end() :] if sign else rest.lstrip()


def beginning(titles: list[str], name: str) -> str:
    """What nearly all of a podcast's titles begin with, or ""."""
    if len(titles) < LEAST:
        return ""
    seen = Counter(first for t in titles for first in _parts(once(t), name))
    return max((first for first, n in seen.items() if n >= NEARLY_ALL * len(titles)), key=len, default="")


def short(title: str, begins: str, name: str) -> str:
    said = once(title)
    return _parts(said, name).get(begins, said) if begins else said
