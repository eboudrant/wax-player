# The place of an episode after the server started again

## Intent
Prompts summary: with an episode in the queue, the server showed 0:00 after each start, also after an update, until somebody pressed Play.

## Design
- After the start, the state shows the place where Play goes on in the queue's current episode, looked up anew each time, as somebody may have listened
  elsewhere meanwhile. It is only shown: Play, Back and the looks at the device go by what the device says, as before.
- Shown only where Play goes there: the device has stopped, has nothing, or sleeps. One that plays, or is paused at a place of its own, says where it is.
- Songs begin at their beginning, as before. A queue that came to its end shows no place.

## Changes
- `Player._shown_at`, for `position` in the state.

## Verification
- Tests with a device that has nothing, stopped, sleeps, is paused, plays on, or went on to the next track by itself; a place that moved elsewhere
  meanwhile; Back before Play; another source that is paused.
- Not tried: a real player.

## Files modified
`server/player.py`, `tests/test_podcast_play.py`
