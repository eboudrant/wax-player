# Episodes of podcasts in playlists

**Date:** 2026-12-31
**Type:** feat

## Intent
Prompts summary: episodes of podcasts are to go into the queue and into playlists, beside music. This is the third step of four: the server's playlists take them. The page and the demo follow.

## Design
- An episode's number may stand among `track_ids` of a new playlist and of `add`. One that this profile does not follow, or that is gone, is counted in `missing`, as a track that is gone.
- A line names an episode by what it is in its feed, as a hash, not by its number, and never by an address. No new table and no new column: an older version shows such a line as a track whose file is gone, plays the others, and keeps it.
- What a line says goes by the following of the playlist's own profile. While it follows the podcast: all that the list of episodes says. No longer: title, name and length as they were last seen, `can_play` false, and `why`. After 30 days no number either, whoever else follows it.
- An episode that left its feed is kept while a playlist has it. A podcast that nobody follows for 30 days goes all the same, with its address.
- `tracks` counts all lines, the new `episodes` those that are episodes, and `duration` leaves out what cannot be played.
- No publisher is asked by making, reading or cleaning a playlist.

## Changes
- `podcasts.lines`, `as_line`, `for_lines`, `lists_with`, `name_them`; `playlists.py` reads and plays both kinds.
- `/api/hello` says `episodes_in_lists` while podcasts are on.
- A playlist of music only is read as before; new in its answer is only `episodes`: 0.

## Verification
- `tests/test_playlist_episodes.py` (new): two people, the podcast left, 30 days later, followed again, an episode that left its feed, podcasts off, an older version, 20,000 lines.
- `tests/test_playlists.py` and `shared/cases/playlists.json` are unchanged and pass.
- Not tried on a real device.

## Files modified
- `server/podcasts.py`, `server/playlists.py`, `server/hello.py`, `shared/api.json`, `shared/examples/`, `demo/fake-api.js` (`episodes`), `tests/test_playlist_episodes.py`, `tests/test_shared.py`
