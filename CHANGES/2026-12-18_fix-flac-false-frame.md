# fix: a FLAC seek no longer trusts audio bytes that look like a frame

## Intent
Now and then `test_flac_lands_on_the_frame_of_that_time` failed in CI: a seek to 3 s answered 9.07e-05 s, which is sample 4. The
same mistake could send a real seek to the wrong place in a song.

Prompts summary:
- Fix the rare false frame match in `server/seektime.py`, with a test that reproduces it every time (a crafted false header in the
  audio bytes, not random noise).

## Design
- **The cause.** A frame header is found by its sync code, its fields and a CRC-8, which lets one made-up header in 256 through.
  Noise spells one now and then. Its number is made up too: 4, in the failure, read as a sample because the "variable block size"
  bit was set. The binary search took it as a frame from before the time asked for, and never looked before it again.
- **A frame counts only with the next one after it.** Each header says its number and its block size, so the number of the next
  frame is known. A header is kept only if a frame with that number follows within the longest a frame can be, or if it ends the
  stream exactly at its last sample, at the end of the file.
- **Why not only the block size bit.** Refusing a header whose bit differs from the first frame's fixes the failure seen, but a
  false header of the right kind does the same harm (the new tests show it). Checking against the search's own bounds would still
  let one inside them through, and it would then mislead every later step.
- **What changes for odd files.** In a file cut short, or one that does not say its length, the last frame has nothing to confirm it:
  a seek there lands one frame earlier (a tenth of a second).
- Files are still only read. A seek takes about 0.13 ms instead of 0.06 ms (in memory, on a Mac).

## Changes
- `server/seektime.py`: `_flac_headers` (everything that looks like a header), `_flac_block_samples` (the block size a header
  says), `_flac_next_follows` (the check); `_flac_first_frame_after` uses them.
- `tests/test_seektime.py`: small FLAC files built in the test, with a false header in their audio bytes: of the other kind, of the
  same kind (numbers too early and too late), and in a variable block size stream; every frame is asked for. A test of the block
  sizes. The test of a header past the last sample now has two frames, as one alone no longer counts.

## Verification
- The new false header tests fail with the old code, the first one with the 9.07e-05 s seen in CI, and pass with the new code.
- `python -m unittest discover -s tests -p test_seektime.py` 60 times in a row: all pass.
- 18,000 seeks in 60 files of seeded noise, against the frames' true places (found with the frames' CRC-16): the old code got 2
  wrong, one by 22 s; the new code none.
- The whole test suite, `ruff` and `bandit` pass.

## Files modified
- `server/seektime.py`
- `tests/test_seektime.py`
- `CHANGES/2026-12-18_fix-flac-false-frame.md`
