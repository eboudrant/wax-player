# feat: Phase 0 Evo spike and results (GO)

**Date:** 2026-12-03
**Type:** Feature (backfilled note: this work landed on `main` directly, before the PR workflow)

## Intent

Before building wax-player, prove that a self-hosted server can drive the Cambridge Audio Evo 150 SE over UPnP:
play files served by our own HTTP server, show cover art and track info, and chain tracks without a gap.

### Prompts summary

1. Planned a Roon replacement on the Synology with the More'Wax look, in a separate private repo.
2. Asked for a Phase 0 spike to test the Evo before writing the player.
3. Ran the spike from the Mac Mini, first on two tracks, then on whole albums, and judged art and gaps by eye and ear.
4. Asked to play a full unmixed album (Ken Ishii, Mix-Up Volume 3) to confirm gapless playback.

## Design

- `tools/spike_evo.py` is a one-shot probe: discovery, AVTransport actions, accepted formats, playback with DIDL-Lite
  metadata and `upnp:albumArtURI`, `SetNextAVTransportURI`, GENA events. It writes `spike-report.json`.
- `tools/play_album.py` plays a whole folder the way the Phase 2 player engine will: each time the renderer reports a
  new current track, the next one is queued with `SetNextAVTransportURI`, so the renderer chains on its own.
- `tests/fake_renderer.py` is a minimal MediaRenderer so the spike runs in CI without hardware.

## Findings

- The Evo plays gapless when the next track is queued with `SetNextAVTransportURI` (confirmed by ear on a continuous mix).
- Art served by us shows on the Evo and in StreamMagic. Both cache art by URL, so art URLs are content-addressed.
- No transcoding needed: FLAC, MP3, WAV and AIFF are accepted.
- The Evo does not answer SSDP M-SEARCH; its description URL works (`http://<evo>:8050/<udn>/description.xml`).
- Details and the gapless decision are in `docs/PLAN.md`, Phase 0 "Findings".

## Changes

### `tools/spike_evo.py`
- SSDP search bound to the LAN IP (macOS with Ethernet and Wi-Fi on one subnet failed with "No route to host").
- Reads ID3 frames for AIFF/WAV (mutagen `easy=True` does not map them); fixed duration for untagged files.
- Content-addressed art URLs (`/art/cover-<sha1>.jpg`); folder art with any file name.
- `--seek-lead` (0 = play through, no seek); timestamped renderer requests in the report.

### `tools/play_album.py` (new)
- Whole-album playback with SetNext chaining; track order from tags; tags from `.cue` sheets and `NN - Artist - Title`
  file names for untagged CD rips (NFC-normalized, since SMB returns NFD names).

### `tests/`
- Fake renderer and two end-to-end tests (with and without SetNext); art URL assertion matches the content-addressed form.

### `docs/PLAN.md`, `CLAUDE.md`
- Phase 0 findings and decision; context file for Claude Code sessions.

## Verification

- Real Evo 150 SE (firmware v142-b-008): art visible, metadata correct after the AIFF fix, gapless by ear on
  Ken Ishii, Mix-Up Volume 3 (WAV) played through with SetNext chaining.
- Art caching: with the fixed `/art/cover.jpg`, the Ken Ishii album showed the previous album's cover on the Evo and in
  StreamMagic. After the switch to content-addressed URLs, the replay showed the right cover on both (2026-12-04).
- `pytest -q`: 2 passed (needs ffmpeg). `ruff check .`: clean.

## Files modified

| File | Change |
|------|--------|
| `tools/spike_evo.py` | Phase 0 probe, fixes from the real-device runs |
| `tools/play_album.py` | New whole-album player with SetNext chaining |
| `tests/fake_renderer.py`, `tests/test_spike_e2e.py` | Fake renderer and e2e tests |
| `docs/PLAN.md` | Phase 0 findings and gapless decision |
| `CLAUDE.md` | Context for Claude Code |
| `Dockerfile`, `docker-compose.synology.yml`, `.github/workflows/ci.yml` | Image, NAS compose, CI with GHCR publish |
