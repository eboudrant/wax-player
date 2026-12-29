# fix: the pretend servers' steps are timed by a clock that nobody sets

## Intent
Prompts summary: a test failed now and then on a machine whose clock is set while the tests run. The clock jumped by almost 3 seconds, and a step that takes 2.5 was never seen.

## Design
- The pretend updates, backups and device test (`tools/fake_*.js`) counted their steps with `Date.now()`, which jumps when a machine sets its clock. They now use the time of day as it was at the start, plus what has passed since.
- It is in one place, `tools/steady.js`. Who gives a clock of their own goes on doing so.
- Only for tests: nothing of the server or the page changes.

## Changes
- `tools/steady.js`; `tools/fake_updates.js`, `tools/fake_care.js`, `tools/fake_devicetest.js`

## Verification
- `tests/shared.test.js`: with `Date.now()` set ahead by half a minute, all three are still at the step they were. It fails with the clock from before.

## Files modified
- the files above
