# feat: seeks land where asked (also in a long silence), the time on hover, no snap back

**Date:** 2026-12-08
**Type:** Feature

## Intent

Seeking in Nirvana's "Something in the Way / Endless, Nameless" (20:35: 4 minutes of song, 10 of silence, the hidden
track) did not work, the seek bar snapped back, and the owner wanted the time shown on hover.

### Prompts summary

1. "Seek is broken, take Nirvana track Something in the Way / Endless, Nameless... I can't seek to like 3/4 of the
   track, when I hover to seek I want the time displayed... seek experience is clunky."
2. Test seeks on the Evo were allowed ("Yes, test seeks"), the plan approved ("Yes, build it"), then a test of the
   branch on the Evo ("Yes, test on Evo").

## Design

- **What the Evo does** (seen with the new `DEBUG_MEDIA` log): it ignores DLNA time seeking and picks the byte of a
  seek itself from the FLAC seek table, right in music, lost inside the long silence (a seek to 10:17 asked for the
  bytes of 15:55, then reported a frozen 15:59), and a few seconds early elsewhere (15:26 asked for 15:20).
- **Correction**: `Player.seek` leaves a hint (track, time) for network devices; the next range request for that file
  within 8 s whose start lands more than 3 s from the time asked is answered from the frame of that time
  (`Content-Range` says which bytes). The Evo reads its position from the frames, so it plays and shows the time asked.
- **Where a time is** (`server/seektime.py`, files only read): FLAC by a bisection on frame headers (CRC-8 checked,
  with or without a seek table, exact to the frame); MP3 by its Xing/Info table or proportionally, then the next frame
  sync; WAV and AIFF exactly from the data chunk.
- **DLNA time seek** (`OP=11`, `TimeSeekRange.dlna.org`) is offered and answered from the same frames, for renderers
  that use it; `DLNA_TIME_SEEK=0` goes back to byte seeking only.
- **No snap back**: the server answers a seek with its target and keeps it (moving on with time) until the device
  reports a place within 3 s of it, 6 s at most; the precise clock waits for real readings. The page holds the same
  way, the thumb pulsing while it waits.
- **Time on hover**: a label above the player bar and the Now Playing seek bar, at the pointer, while dragging, and
  while a finger is down.

## Changes

- `server/seektime.py` (new), `server/handler.py` (time seek, the correction, the debug log), `server/upnp/didl.py`
  (`dlna_features`), `server/player.py` (`SEEK_HOLD`, `_held_position`, the hint), `server/config.py`
  (`DLNA_TIME_SEEK`, `DEBUG_MEDIA`).
- `static/js/player.js` (`attachSeekTip`, the hold until confirmed), `static/js/nowplaying.js`, `static/styles.css`.
- README (feature, settings), CLAUDE.md.

## Verification

- `tests/test_seektime.py`: a FLAC with 40 s of silence between noise (each time on its frame; a byte guessed from the
  file size would be far off), MP3 CBR and VBR, WAV and AIFF exact, the correction of a lost request (once, only when
  far off, only for that track). `tests/test_library.py`: a time seek over HTTP. `tests/test_player_logic.py`: the
  seek hold and its end.
- Screenshot tests: `seek-hover.png`, the label while dragging, the seeking state.
- On the Evo with the real file (branch run as the server, debug log on): before, the seek to 10:17 asked for 15:55 and
  froze; with the correction, 10:17, 12:30 (in the silence), 15:26 and 18:31 all played and reported the right time.
- `ruff`, `bandit`, the full unittest suite.

## Files modified

- `server/seektime.py`, `server/handler.py`, `server/player.py`, `server/config.py`, `server/upnp/didl.py`
- `static/js/player.js`, `static/js/nowplaying.js`, `static/styles.css`
- `tests/test_seektime.py`, `tests/test_library.py`, `tests/test_player_logic.py`, `tests/screenshots/views.spec.js`,
  `tests/screenshots/{desktop,mobile}/seek-hover.png`
- `README.md`, `CLAUDE.md`
