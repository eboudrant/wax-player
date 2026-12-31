"""Taking turns: whose song comes next while several people add to one queue. One song for each person, round and round, in the order in which
they joined. Within one person's songs their own order stays. Who has nothing waiting is passed over. Nothing is kept here."""

from __future__ import annotations

from collections import deque
from collections.abc import Callable

HOUSE = 0  # whoever is at home: they are one person, and the first
GONE = -1  # somebody of a round that is over: nobody knows who it was


def order(waiting: list, whose: Callable, people: list[int], after: int) -> list:
    """The songs that wait, in the order in which they will play. `people`: in the order they joined. `after`: whose song comes before them."""
    songs: dict[int, deque] = {}
    for song in waiting:
        songs.setdefault(whose(song), deque()).append(song)
    round_ = [*people, *(p for p in songs if p not in people)]
    start = round_.index(after) + 1 if after in round_ else 0
    round_ = [p for p in round_[start:] + round_[:start] if p in songs]
    out = []
    while round_:
        out += [songs[p].popleft() for p in round_]
        round_ = [p for p in round_ if songs[p]]
    return out
