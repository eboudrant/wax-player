# Three tests that failed on a busy machine

## Intent
Three Python tests failed now and then in the checks of pull requests that have no Python in them.

## Design
Each depended on time that the test does not rule:
- `test_in_a_song_of_unknown_length_a_jump_counts_from_where_it_is`: the test's own clock also moved when a thread of an earlier test slept. Now only
  the test's own sleep moves it.
- `test_switched_on_again_while_it_waits_is_open_at_once`: the port could be opened by the thread that waits, a moment before the switch did it. In this
  test that thread still finds the port taken.
- `test_play_soon_after_a_pause`: 2.9 seconds on top of the real clock, where 3 count. The clock stands still now but for the wait.

## Changes
Tests only. The server is the same.

## Verification
- The first one: the sleeps of that thread were counted, 38 in a run of the file before, none now. The failure itself (9 seconds too late) was seen on GitHub only.
- The second one failed with a pause of 0.3 seconds in it, the third with a device that answers 0.12 seconds later. Both pass now, also with 9 and 0.2 seconds.
- All 4,042 Python tests.

## Files modified
- `tests/test_player_decisions.py`, `tests/test_outside_switch.py`, `tests/test_pause_play.py`
