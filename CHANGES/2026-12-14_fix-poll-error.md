# fix: a device that answers again no longer keeps its "unreachable" error

## Intent
The Evo was off the network for about a day and a half (deep standby). Once it was back, the page still said it was
unreachable.

Prompts summary:
- "right now it says evo unreachable?" then "check now", then "Yes, fix it".

## Design
`Player.poll_once` set `connected` back to true when the device answered, but left `error` as the failed poll had set it,
so `/api/player` kept "Evo unreachable: <urlopen error timed out>" next to `connected: true`. The page shows that error
in a toast when an action fails, so a later failure could show this old message instead of its own.
The player now remembers the error a failed poll set (`_poll_error`) and clears it when a poll answers. An error set by an
action (play, a queue change) is not the poll's and stays.

## Changes
- `server/player.py`: `_poll_error`; `poll_once` clears the poll's own error on success, under the lock.
- `tests/test_player_logic.py`: `test_connected_only_while_the_device_answers` checks the error is cleared, and that an
  action's error is kept.

## Verification
- The new assertions fail without the fix (`'Scripted unreachable' != ''`) and pass with it.
- Full Python suite: 280 OK. ruff format and check clean.
- Seen live before the fix: `connected: True` with `error: 'Evo unreachable: <urlopen error timed out>'`.

## Files modified
- `server/player.py`
- `tests/test_player_logic.py`
- `CHANGES/2026-12-14_fix-poll-error.md`
