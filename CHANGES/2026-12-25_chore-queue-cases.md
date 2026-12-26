# The queue's rules as shared cases

## Intent
What repeat, shuffle, next, the end of the queue and the sleep timer do is written down once, so that a client can keep to the same rules.
**Prompts summary:** the queue's rules as cases in `shared/cases/`, run by the server's own tests; the server's behaviour does not change.

## Design
- A case is a list of steps on one queue, and after a step what must be seen: the tracks, the place, whether it plays, the second, what follows by itself. No device and no address in it.
- Chance is part of the case (`dealt`: the order that is dealt), so nothing is random.
- The server runs them on its real player with a pretend renderer, twice: one that is told the next track beforehand, and one that cannot be.
- A change of the queue is compared at once, and again after the player has looked at the device: that look mends a wrong place, and would hide a mistake.
- Left out: Previous in the first 3 seconds of the first track, which goes back into the listening history.

## Changes
- `shared/cases/queue.json`: 63 cases.
- `tests/test_queue_cases.py`: runs them.
- `CLAUDE.md`, `shared/README.md`: where they are.

## Verification
- Every case says what the server does today: no code of the server was changed.
- 31 deliberate mistakes in a copy of the player and the timer, one at a time: each one is caught. Sixteen of them are among those that got through when an agent that did
  not write it reviewed the first 47 cases.
- The Python and JavaScript tests, ruff and bandit.

## Files modified
- `shared/cases/queue.json`, `tests/test_queue_cases.py`, `shared/README.md`, `CLAUDE.md`
