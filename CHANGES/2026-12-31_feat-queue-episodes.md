# A request can put episodes into the queue

**Date:** 2026-12-31
**Type:** feat

## Intent
Prompts summary: episodes of podcasts are to go into the queue and into playlists, beside music. This is the second step of four: the requests of the player take episodes. Nothing in the page yet, and `/api/hello` does not say so before playlists take them too.

## Design
- `track_ids` of `POST /api/player/play` and `/api/player/queue/add` may hold tracks and episodes in any order.
- An episode that this profile does not follow, or that is gone, is left out, and `missing` in the answer counts them. Nothing left: 404. `index` means the list as it was asked: when that very one is left out, the next one that is there begins.
- With an episode among them, every number has to be a whole one. What counts is the number after its conversion, so an episode written as text or as 1.0 is refused and never taken for music.
- A request with music only is read and answered as before, without `missing`.
- No publisher is asked by adding.

## Changes
- `podcasts.to_queue`, `podcasts.shown`; the two requests in `server/handler.py`.
- `shared/api.json`: `position` and `played` of a queue's entry, sometimes.

## Verification
- `tests/test_mixed_queue.py`: the requests, with two profiles, a podcast that was left, and podcasts switched off.
- Music alone compared again with the code before: 1,200 random scripts, 47,500 steps, the same.
- Not tried on a real device.

## Files modified
- `server/handler.py`, `server/podcasts.py`, `shared/api.json`, `tests/test_mixed_queue.py`, `tests/test_podcast_play.py`
