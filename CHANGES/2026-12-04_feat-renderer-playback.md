# feat: pick a Cambridge device and play from the web UI

**Date:** 2026-12-04
**Type:** Feature

## Intent

Phase 2, first version: choose any Cambridge Audio device on the network and play albums on it from the web UI,
with the queue on the server and gapless playback as proven in Phase 0.

### Prompts summary

1. Asked for the next features: select any Cambridge device on the same network, and playback in the web UI.

## Design

- **Standard library only**, like the rest of the server: UDP sockets for SSDP, `urllib` for SOAP and descriptions,
  `xml.etree` for parsing (documents with a DTD or entities are refused), a thread for polling.
- **Discovery** (`server/renderers.py`), three ways because devices differ:
  1. SSDP M-SEARCH for MediaRenderers (the CXN100 answers);
  2. an SSDP NOTIFY listener: the Evo 150 SE ignores M-SEARCH but announces itself every few seconds;
  3. a StreamMagic probe of the local /24 (`GET /smoip/system/info` gives the UDN, so the description URL is
     `http://<ip>:8050/<udn>/description.xml`), at startup and on "Search again".
  Devices are listed when their manufacturer, model or name matches `RENDERER_FILTER` (default `cambridge`).
  `RENDERER_HOSTS` adds IPs to probe. Sockets bind to the LAN IP (dual-interface hosts, Phase 0 finding).
  The chosen device is saved in `data/settings.json` and reselected after a restart.
- **Player** (`server/player.py`): the queue is on the server. Playing sends `SetAVTransportURI` + `Play`; as soon as
  the renderer plays a track from the queue, the following one goes out with `SetNextAVTransportURI`, so the device
  chains tracks without a gap. If the device has no SetNext, or stops anyway, the server starts the next track on
  `STOPPED`. Media URLs carry the queue position (`/media/<id>.flac?q=<n>`), so the current track maps back to the
  queue even when the same track appears twice. A thread polls `GetTransportInfo`/`GetPositionInfo` (and volume) every
  second. When the device plays something else (StreamMagic app, radio), the state says `external` and the queue
  stays put. Durations fall back to the scanned value (the Evo reports 0:00:00 for WAV).
- **DIDL-Lite** carries title, artist, album, duration and the 800 px content-addressed cover.
- **API:** `/api/renderers` (+ `search`, `select`), `/api/player` and `POST /api/player/{play,pause,resume,stop,next,
  previous,seek,volume}`. The UI polls (1 s while playing), like More'Wax, no SSE.
- **UI:** speaker button in the header opens a "Play on" picker (More'Wax modal) with "Search again"; the album page
  gets a Play button and click-to-play tracks with the current track highlighted; a now-playing bar (cover, title,
  progress with click-to-seek, previous / play-pause / next, volume on desktop) sits above the mobile bottom nav.

## Changes

### `server/upnp/` (new)
- `ssdp.py` (M-SEARCH, NOTIFY listener), `device.py` (description, SOAP, SCPD actions), `didl.py`.

### `server/renderers.py`, `server/player.py` (new)
- Registry, discovery, saved selection; queue, gapless chaining, fallback advance, commands, state.

### `server/handler.py`, `server.py`, `server/config.py`
- Renderer and player routes, JSON bodies; start discovery and the player; `RENDERER_FILTER`, `RENDERER_HOSTS`, `PUBLIC_HOST`.

### `static/`
- `js/player.js` (new): picker, commands, now-playing bar, polling. `index.html`, `album.js`, `init.js`, `styles.css`.

### `tests/test_player.py` (new)
- Against `tests/fake_renderer.py`: gapless chaining through SetNext over three tracks, server-side advance without
  SetNext, and pause / resume / next / stop / volume / saved selection.

### Docs
- `docs/PLAN.md` (Phase 2 status), `README.md` (playing music, new settings), `CLAUDE.md` (code map).

## Verification

- `python -m unittest discover -s tests`: 21 tests pass; ruff check and format, bandit, `node --check` clean.
- On the real network from the Mac: discovery lists the Evo 150 SE and the CXN100 within 8 s; selecting the Evo
  works; while the Evo played another source, the bar showed "Playing from another source" and the queue was untouched.
- Playing an album on the Evo from the UI is left to the owner to try (it would have interrupted what was playing).

## Files modified

| File | Change |
|------|--------|
| `server/upnp/*.py` | New: SSDP, device/SOAP, DIDL-Lite |
| `server/renderers.py`, `server/player.py` | New: discovery and player engine |
| `server/handler.py`, `server.py`, `server/config.py` | Routes, startup, settings |
| `static/js/player.js`, `static/index.html`, `static/js/album.js`, `static/js/init.js`, `static/styles.css` | Picker, play buttons, now-playing bar |
| `tests/test_player.py` | New player tests with the fake renderer |
| `docs/PLAN.md`, `README.md`, `CLAUDE.md` | Phase 2 status, usage, code map |
