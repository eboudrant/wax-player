# fix: another input on the device (the Evo on Aux) is seen over a paused wax-player track

## Intent
The Evo was playing a turntable on its Aux input, and wax-player showed its own last track as paused.

Prompts summary:
- "my evo is currently playing my vinyl on AUX ... can wax-player see that?", then "Yes, fix it"

## Design
- Read from the Evo (only read): `zone/state` said source ANALOGUE2, `zone/play_state` said state "play", metadata
  name "Aux", an input signal. Its UPnP side still had wax-player's paused track loaded, so wax-player never asked
  StreamMagic what it played: it asks only when the device's track is not one of ours.
- Now it also asks while our track is loaded but not playing (paused, stopped): when the device says another source
  plays ("play", not "pause"), that source is shown as for Spotify or radio (the player bar and the Now Playing screen:
  "Aux", the meters still, their note). Our own paused track reads "pause" there: it stays ours.
- Back on our track (paused or stopped), the other source is cleared.
- While our track plays, nothing more is asked: one request more per poll only while paused or stopped.

## Changes
- `server/player.py`: `_poll` asks StreamMagic when our track is loaded but idle, `taken_over`, the other source
  cleared when back on ours.
- `tests/test_player_logic.py`: `test_another_input_over_a_paused_track`.

## Verification
- The test (a scripted renderer, StreamMagic answers mocked): Aux playing over our paused track is another source; our
  own pause is not; back on our track, stopped, it is ours again; while ours plays StreamMagic is not asked. It fails on
  the code before this change.
- `python -m unittest discover -s tests`, ruff: pass.

## Files modified
- `server/player.py`, `tests/test_player_logic.py`, `CHANGES/2026-12-09_fix-other-source-over-paused.md`
