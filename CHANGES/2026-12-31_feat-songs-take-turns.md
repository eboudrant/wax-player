# Songs take turns: the order

**Date:** 2026-12-31
**Type:** feat

## Intent
Prompts summary: a jam, where friends add songs to what plays at home. The songs take turns, one per person. It is to be an experimental feature, off at first.

This is the first of four parts: the order of the songs. **Nothing turns it on yet**, so nothing changes for anybody.

## Design
- One song for each person, round and round, in the order in which they joined; whoever is at home is one of them, and the first. Within one person's songs their own order stays. Who has nothing waiting is passed over.
- The order is made by one function without a memory (`server/turns.py`). The player asks it after each change of the queue, for the songs that wait only.
- In the last 20 seconds of a song the next one stays, as the device has it already.
- Playing something else takes the place of the house's songs; the others' stay. A tap on a later song loses none of theirs. Moving a song counts among one's own.
- Repeat and shuffle rest meanwhile, and come back as they were.
- A song that somebody else added counts in nobody's history or statistics.
- **Stored data:** a saved queue says which songs those were (`guests`), without a name, so that they do not count after a restart either. An older version passes that over.

## Changes
- `server/turns.py`, new; `server/player.py`: `begin_turns`, `end_turns`, `joins`, `leaves`, `guest_adds`, `guest_takes_back`.

## Verification
- `tests/test_turns.py`: the order, also with 300 random queues, and the player on a pretend device that is told the next song beforehand. Each rule was taken out once to see its test fail.
- The queue's shared cases and the tests of the player, zones, groups, levelling, history, sleep timer and podcasts pass as they were, none was changed.
- Not tried: a real device, where the next song changes often.

## Files modified
- `server/turns.py`, `server/player.py`, `tests/test_turns.py`, `CLAUDE.md`
