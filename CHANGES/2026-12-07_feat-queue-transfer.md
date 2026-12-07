# feat: the queue moves with the device

**Date:** 2026-12-07
**Type:** Feature

## Intent

Switching devices (the Evo, this browser, another player) used to empty the queue. Now the queue goes along, like a
transfer: move from the living room to headphones and the music goes on.

### Prompts summary

1. Asked whether the queue is tied to the device and saved.
2. Chose to carry the queue over when switching (not one queue per device, for now), then to ship a version.

## Design

- `Player.select()` keeps the queue and the current position.
- **Playing**: the previous device gets Stop, the new one plays the same track and seeks to where it was (from 5 s
  on), through the same "seek once playing" path as Resume.
- **Paused or stopped**: the track is loaded on the new device without playing, so the next Play resumes there, from
  the resume point of the history, and the device's old content is not taken for another source.
- **Another source** on the previous device (radio, Spotify): left alone; the queue is kept.
- The listen on the previous device is closed as stopped; the new device starts a new listen of the same track.
- The demo already kept the queue on a device change: a test now holds it.
- The plugin version goes to 0.3.0 for the release (`.claude-plugin/plugin.json`).

## Changes

- `server/player.py`: `select()`.
- `static/js/player.js`: "Now playing on ..." when the music moved.
- `tests/test_player_logic.py`: moving while playing, while paused, away from another source; `tests/demo.test.js`.
- README, `.claude-plugin/plugin.json`.

## Verification

- Unit tests (3 new), demo tests (12), ruff, bandit.

## Files modified

- `server/player.py`, `static/js/player.js`
- `tests/test_player_logic.py`, `tests/demo.test.js`
- `README.md`, `.claude-plugin/plugin.json`, `CHANGES/2026-12-07_feat-queue-transfer.md`
