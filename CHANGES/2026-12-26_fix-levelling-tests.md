# The tests of the volume between two albums no longer depend on a quick machine

## Intent
One of them failed once while the machine was very busy.
**Prompts summary:** find out which test it is and why.

## Design
Five tests gave a timer a twentieth of a second and looked at the volume after a fixed third of a second. With a timer that is late, or a test that is held up, by a fraction of
a second, all five can fail, while the server does the right thing each time. Now the test says when the album ends. One test still uses a real timer, and waits for what it does.

## Changes
- `tests/test_levelling.py` only.

## Verification
- With the timer made 0.35 seconds late, and with the test held up 0.15 seconds after each step, four and three of them failed before, none now.
- Each part of the timing in `server/levelling.py`, taken away, fails a test. The tests take one second instead of three.

## Files modified
- `tests/test_levelling.py`
