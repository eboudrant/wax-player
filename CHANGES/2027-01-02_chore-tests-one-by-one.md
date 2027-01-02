# One more test that failed by chance, and a red check ends no other

## Intent
A search in `test_jam_guests` was told "too much at once" on a busy machine, and GitHub then cancelled the two other Python checks, which said nothing.

## Design
- Guests have two places for searches. An answer arrives a moment before its place is free again, so a test that searches many times in a row could find none.
  It waits for the place now.
- The three Python versions are checked to their end, whatever the others say, as the page tests already are.

## Changes
Tests and the checks only. The server is the same.

## Verification
With each place given back 0.05 seconds later, the test failed with the same words before, and passes now.

## Files modified
- `tests/test_jam_guests.py`, `.github/workflows/ci.yml`
