# The waveform of a new episode before its first play

## Intent
Prompts summary: "as soon as a podcast is available, compute the waveform on server" and "if the user listen to the podcast in the last 40 days". Until now the waveform and the levels for the VU meters came some minutes after an episode was first played.

## Design
- For an episode that is new in the feed, of a podcast that one of its followers listened to in the last 40 days: half a minute of an episode, or more. Private listening does not count and leaves no trace.
- Never the episodes from before somebody followed it, three of a podcast at most, and none that every such listener has played.
- Only while nothing plays and the server has nothing else to do. A play ends it at once; if it is that very episode, the work goes on for it.
- At most 1 GB a day and 10 GB in 30 days, three episodes of a podcast a day, three tries for each. What was begun counts, whatever became of it. One that failed waits a day, one that was cut off or had to wait an hour. Three failures in a row end it for that podcast until somebody plays it at home.
- The publisher's counters see one download for each such episode. Settings > Experimental says so.
- Kept for this: the last day that each profile listened to each podcast. No answer of the API has it.

## Changes
- `server/episodeahead.py` (new): which, when and how much.
- `server/episodewave.py`: a job that gives way, and a limit to the memory of ffmpeg.
- `server/podcasts.py`, `server/outbox.py`, `server/player.py`: the day somebody listened.
- `server/podcastrelay.py`: asks for a file without taking the place of a paused player.
- `server/database.py`: `podcast_ahead`; in user.db `podcast_heard`, filled once from the places in episodes.

## Verification
- `tests/test_episodeahead.py`: a pretend publisher and the real ffmpeg: failing files, new keys each hour, a server that dies in the middle, a play and a private play meanwhile, all places at the publisher taken.
- `tests/test_podcast_play.py`, `tests/test_episode_lines.py`: what counts as listening.

## Files modified
- `server/`: `episodeahead.py` (new), `episodewave.py`, `podcasts.py`, `podcastrelay.py`, `player.py`, `outbox.py`, `database.py`; `server.py`
- `static/js/settings.js`, `docs/configuration.md`, `CLAUDE.md`, tests
