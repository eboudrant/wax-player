# Two more tests that failed by chance, and a red check ends no other

## Intent
A search in `test_jam_guests` was told "too much at once" on a busy machine, and GitHub then cancelled the two other Python checks, which said nothing.

## Design
- Guests have two places for searches. An answer arrives a moment before its place is free again, so a test that searches many times in a row could find none.
  It waits for the place now.
- `test_it_is_watched_until_nothing_is_left` took any thread that watches a jam for its own. One of an earlier test can begin late, when that test has taken
  its stand-ins away, and then sleeps for five seconds. Now it takes only those that it began.
- The three Python versions are checked to their end, whatever the others say, as the page tests already are.

## Changes
Tests and the checks only. The server is the same.

## Verification
With each place given back 0.05 seconds later, the first failed with the same words before, and passes now. The second failed with such a late thread beside it,
and passes now.

## Files modified
- `tests/test_jam_guests.py`, `tests/test_jam.py`, `.github/workflows/ci.yml`
