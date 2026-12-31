# The player can play a queue of music and episodes

**Date:** 2026-12-31
**Type:** feat

## Intent
Prompts summary: episodes of podcasts are to go into the queue and into playlists, beside music. This is the first step of four: the player itself. Nothing in the page and no new request yet: an episode is still played alone.

## Design
- Music stays as it is. A queue without an episode takes the same way through the code as before.
- An episode's publisher is asked only when the episode's turn has come, in a thread, with no lock held. The episode is the current one from the moment it was chosen, as a track is that the device still loads, and what played before it stops: so Pause, Stop, Next, a seek, sleep and another device are about it, also before the publisher has answered.
- An episode that cannot be had is passed over, and that is said. After five in a row only music is looked for.
- An episode begins where its listener left it. Repeat begins again only when there is music in the queue, and one episode is never repeated by itself.
- Whoever presses Play and does not follow the podcast hears the episode, and nothing is kept of that, for nobody. The entry says so (`ear`), and it is saved with the queue.
- How far somebody is in an episode is shown in the queue only to them.

- While all places for publishers are taken, the episode waits for one: busy is not gone.
- One that the device refuses, or that was the last and could not be had, stays the current one, and Play tries it again.
- Another source that is put on at the device in these seconds is stopped by the episode, as by a track that still loads.

## Changes
- `Player._play_at` asks first (`_ask_first`, `_ask`, `_answered`, `_not_had`, `_unasked`); `_to_be_had`, `_after`; `_over_again` and `_first_there` know a mixed queue.
- Somebody who follows the podcast and takes an episode over from somebody who does not goes on at their own place.
- `podcasts.as_tracks`, `there`, `followed`, `places`: many episodes at once, not one question each.

## Verification
- `tests/test_mixed_queue.py` (new), with one test for each thing that can be pressed before the publisher has answered: which entry is on, for whom, and what is kept.
- Music alone was compared with the code before: 1,200 random scripts of commands with two people, 47,500 steps, on a pretend device with and without gapless. Each command to the device, each answer to the page and the history are the same.
- `queue.json`, the tests of zones and of levelling are unchanged and pass.
- Not tried on a real device.

## Files modified
- `server/player.py`, `server/podcasts.py`, `server/calibrate.py`, `server/devicetest.py`, `server.py` (a comment), `tests/test_mixed_queue.py`, `tests/test_podcast_play.py`
