# A test of a refused pause failed on a busy machine

## Intent
`test_refused_right_after_the_radio_was_started` gives the server 0.1 seconds on the real clock for its second try. A busy machine used them up before.

## Design
The clock stands still in this test. The server then tries again as often as its own count allows.

## Changes
One test. The server is the same.

## Verification
With each look at the device 0.12 seconds longer, it failed with the same words as on GitHub before, and passes now.

## Files modified
- `tests/test_pause_play.py`
