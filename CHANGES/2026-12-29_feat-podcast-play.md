# An episode of a podcast plays, and its place is kept

## Intent
The fourth step to podcasts on the server: an episode can be started, goes on where one stopped, and is played or not. The page shows nothing of podcasts yet.

Prompts summary: podcasts, one step after the other: play, go on where one stopped, played or not. With an invented podcast only.

## Design
- `POST /api/player/play` takes `{"episode": number}`, and `"from_start": true`. Only for a profile that follows the podcast; for others it is not there (404).
- In the player an episode has the shape of a track, so devices, browser and queue work as they are. Only the player knows it: what reads a file by a
  track's number (waveform, levels, loudness, compressed copies) finds nothing, so no program is ever started for one.
- It is alone in the queue and the music stops after it, also when the queue repeats. It is never sent ahead as the next track: it begins at its place.
- The place is written every 30 seconds, and at a pause, a stop, a jump, a change of device, when something else plays and when the server stops. For the profile it plays
  for, and only in what that profile follows. Never in private listening.
- Until the device has reached the place where it is to go on, nothing is written: a device that begins at 0:00 does not lose the place.
  One that is slow, was paused at once or refuses is sent there again, a few times. The same holds when it moves to another device or that one sleeps before it got there.
- Played: less than a minute is left, or for one under five minutes its end. Played by hand while it plays stays so.
- Not in the history of music, nor in its statistics. The volume is the listener's own, without an album's correction.
- A saved queue names an episode by its number. An older server leaves it out. What kind of file it is stays with it, as a device
  that plays on has it in its address.

## Verification
- `python3 tools/run_tests.py podcast`: a scripted device, a pretend internet, an invented podcast.
- Not tried with a real podcast, nor with a real device.

## Files modified
- `server/player.py`, `server/podcasts.py`, `server/otherserver.py`, `server/calibrate.py`, `server/podcastrelay.py`, `server/levelling.py`, `server/handler.py`, `server/upnp/didl.py`, `server.py`
- `shared/api.json`, `shared/README.md`, `shared/cases/podcasts.json` (new), `CLAUDE.md`
- `tests/test_podcast_play.py` (new), `tests/test_podcastrelay.py`, `tests/test_player_logic.py`
