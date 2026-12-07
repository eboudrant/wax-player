# chore: plugin version 0.5.0 for the release

**Date:** 2026-12-07
**Type:** Chore

## Intent

Release 0.5.0: meters in dB with full scale at the max volume and a range switch, the player bar's cover opening the
full player (PR 59, 61), and the CI time limit for installing ffmpeg (PR 60).

### Prompts summary

1. "looks like it's working, ship it".

## Design and changes

- `.claude-plugin/plugin.json`: 0.5.0 (bumped at each release, CLAUDE.md). Reviewed since 0.4.0 before the release:
  the volume step and its dB come from one StreamMagic answer, settings kept from older versions are harmless, the range
  switch with no levels or without following the volume stays at 0; nothing to fix.

## Verification

- The PR's CI.

## Files modified

- `.claude-plugin/plugin.json`, `CHANGES/2026-12-07_chore-release-0.5.0.md`
