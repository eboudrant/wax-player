# Faults of the library and of what runs around it, found by reading all of it

**Date:** 2026-12-31
**Type:** fix

## Intent
Prompts summary: a review of the whole code of the server and the page, first only read, then the real faults corrected with a failing test each where it can be done. This is the part of the library, the backups and the statistics.

## Design
No new field and nothing new on disk. Two answers of the statistics have better values: the day and hour of a long track that went on, and the first genre of a list.

## Changes
- Tidy up: a copy whose discs are folders side by side: all of its tracks go to the trash. Before, only those of the first disc did.
- Tidy up: albums whose names say different years, and that have other songs, are no longer offered as copies.
- Tidy up: a title typed to confirm counts with straight and with curly quotes, as a phone types the curly ones.
- A music folder that is away during a scan does not take its albums' covers along.
- A large folder that was renamed: what is in a queue stays there.
- An album whose tracks went while a scan was cut off leaves with the next one.
- The search for covers asks the next place when one does not answer.
- Listening statistics: a long track that goes on counts for the day and hour in which it was heard, and a session is as long as it was. "Folk, Chamber pop" counts for Folk.
- Backups: one try a day also when the disk is full; a wrong value in the settings does not end them; what a killed one left goes after a day.
- Settings > Backup waits 10 seconds at most for each question to Google Drive, and does not ask again for a minute after a failure. Connecting it survives a hiccup of the network.
- A damaged `settings.json` on a full disk: the last good settings are not lost.
- A clock that was ahead for a while does not hold back backups, new versions and new episodes.
- A fault at the end of a calibration does not leave the device waiting for ever.
- An empty restore folder does not hold up updates at night.

## Verification
- A test for each, that fails on the code before.
- The music folders and services in the tests are pretend ones.

## Files modified
- `server/`: `trash.py`, `duplicates.py`, `scanner.py`, `moved.py`, `covers.py`, `listenstats.py`, `backup.py`, `gdrive.py`, `renderers.py`, `updates.py`, `podcasts.py`, `calibrate.py`, `autoupdate.py`, `episodeahead.py`, `player.py`
- `demo/fake-api.js`, `shared/examples/listening.json`, and the tests of each
