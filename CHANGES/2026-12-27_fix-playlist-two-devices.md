# A playlist changed on two devices is shown as it is

## Intent
**Prompts summary:** a fault found while the rules for playlists were read once more: two devices change the same playlist, and one of them goes on showing another list than the server has.

## Design
- Each change makes the playlist's `rev` one higher, and the page took the next `rev` for the sign that nobody else had changed anything. But a change that leaves nothing to do does not count: when another device had
  taken out the same track with one more, or had moved a track so that the move made here was nothing new, the next `rev` was the other device's.
- Now the page compares how many tracks the server says there are, and after a move it reads the playlist once more when all is quiet. Nothing is drawn again when it is the same.
- The same after a new name (the one it had already is no change either), and after an Undo whose answer was lost: it may have been done.

## Changes
- `static/js/playlists.js`: `_change`, `rename`, `_takeOut`

## Verification
- `tests/screenshots/views.spec.js`: the cases above, they fail on the code before.
- `tests/test_playlists.py`: `tracks` counts the lines whose files are gone too, which this rests on.

## Files modified
- `static/js/playlists.js`, `tests/screenshots/views.spec.js`, `tests/test_playlists.py`
