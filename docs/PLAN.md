# wax-player plan

> **The first plan, of 2026-12-03, kept for its history.** Phases 0 to 4 are done and wax-player runs on the NAS; what it does
> today is in the [README](../README.md). The facts of Phase 0 are as found then. Still open below: GENA events (players are polled),
> a Home view. Since 2027 the server is being moved from Python to Kotlin ([`server-kotlin/`](../server-kotlin)). It plays on any UPnP / DLNA player, not only the Evo it was planned for.

A self-hosted music library and player. Files live on the Synology DS1621+, playback goes to the
Cambridge Evo 150 SE over UPnP, and the UI uses the More'Wax look and feel.

## Ground rules

- Separate repo and container from More'Wax. No shared code.
- The More'Wax design system is copied (Tailwind config, `styles.css` tokens, nav and modal patterns).
- Fat server, thin client: the browser only talks to wax-player, and wax-player talks to the renderer.
- Formats: FLAC, MP3, WAV, AIFF.

## Architecture

```
Phone / desktop browser
        |  HTTP at home (outside: port 8782)
        v
+------------- DS1621+ (Docker, network_mode: host) -------------+
| wax-player                                                     |
|  - Web UI (static, More'Wax look)                              |
|  - REST + SSE API  (/library, /albums, /queue, /state)         |
|  - Library scanner  -> SQLite                                  |
|  - Media + art HTTP (/media/{trackId}, /art/{albumId}.jpg)     |
|  - UPnP control point (SSDP, AVTransport, GENA events)         |
|        |                         ^                             |
|  /volume1/music (read-only)      | renderer pulls audio + art  |
+--------+-------------------------+-----------------------------+
         v  SOAP commands
      Cambridge Evo 150 SE (MediaRenderer)
```

## Stack

Same architecture and libraries as More'Wax (decided 2026-12-04):
- Python standard library only: `http.server.ThreadingHTTPServer` with a `BaseHTTPRequestHandler`, threads, `unittest`
- `sqlite3` (standard library) for the library; FTS5 for search later
- `ffprobe` / `ffmpeg` subprocesses for tags, durations and cover art thumbnails (More'Wax also shells out to ffmpeg)
- UPnP control point (Phase 2) in the standard library too: UDP sockets for SSDP, `urllib` for SOAP, the HTTP server for GENA
- The tests' pretend renderer uses `aiohttp`; nothing else needs a package
- Frontend: Tailwind (since 12/2026 as a ready file, `static/page-style.css`), vanilla JS modules, hash router (same as More'Wax)
- Docker image for linux/amd64 (DS1621+ is a Ryzen V1500B)

## Target layout

```
server.py        entry point (ThreadingHTTPServer)
server/
  handler.py     routes: UI, API, art, media (Range, DLNA headers)
  config.py
  database.py    sqlite3 schema + queries
  tags.py        ffprobe tags + cue / file name / folder fallbacks
  scanner.py     walk the music share, incremental by mtime, group albums
  art.py         folder image or embedded art, ffmpeg thumbnails, content-addressed
  upnp/
    discovery.py SSDP, renderer registry
    renderer.py  AVTransport + RenderingControl wrapper
    didl.py      DIDL-Lite builder
  player.py      queue, gapless next, state machine
  auth.py        Google OAuth + LAN bypass (rewritten, not imported)
static/          index.html, styles.css, js/ (router, api, state, library, album, nowplaying, queue, search)
tools/           scripts for the checks, the release and the demo
tests/           unittest (run with pytest), fake renderer, Playwright screenshots later
```

## Phases

### Phase 0: Evo spike (go/no-go)  <- done: GO

(The two tools of this phase did their work and are gone since December 2026: `git log -- tools/spike_evo.py` finds them.)

`tools/spike_evo.py` checks discovery, accepted formats, playback with DIDL metadata and cover art,
`SetNextAVTransportURI` gapless queueing, and event subscriptions. Run it from a laptop, then from
a container on the NAS. Output: `spike-report.json`.

Decisions that depend on it:
- `gapless_transition: true` -> queue the next track on the renderer (true gapless)
- `false` -> server advances on `STOPPED` events (small gap between tracks)
- `art_visible` -> confirms `upnp:albumArtURI` from our own server works
- `sink_formats` -> whether AIFF/WAV need transcoding

#### Findings, 2026-12-03 (Mac Mini, Evo 150 SE at <evo-ip>, firmware v142-b-008)

Test albums: Modeselektor, DJ-Kicks (AIFF 44.1 kHz, embedded art; its tracks are not mixed into each other,
so they cannot reveal a gap), then Ken Ishii, Mix-Up Volume 3 (EAC CD rip: untagged WAV + .cue + `Artist - Album.jpg`,
a continuous DJ mix split into 21 tracks). Tools: `tools/spike_evo.py`, then `tools/play_album.py` (whole album).

- **Discovery: the Evo does not answer SSDP M-SEARCH**, even when awake (the CXN100 next to it does).
  Its description URL works: `http://<evo>:8050/<udn>/description.xml`, with the UDN from the StreamMagic
  API (`GET http://<evo>/smoip/system/info`). wax-player must remember renderer locations and fall back
  to a StreamMagic probe (or a manually configured IP), not rely on M-SEARCH alone.
  Hosts with two interfaces on one subnet (the Mac Mini: Ethernet + Wi-Fi) also need the SSDP socket bound
  to a LAN IP, otherwise macOS fails with "No route to host".
- **Art: works.** `upnp:albumArtURI` served by us shows on the Evo screen and in StreamMagic. It is fetched
  by the Evo (`Mozilla/5.0 (X11; Linux aarch64)`) and by each StreamMagic app (iOS, `Stream Magic/...`).
  **Both cache art by URL**: a fixed `/art/cover.jpg` showed the previous album's cover. Art URLs must be
  content-addressed (`/art/{album_id}-{hash}.jpg`), never reused for different images.
- **Metadata:** the Evo shows exactly what DIDL-Lite carries. AIFF/WAV tags are ID3 frames that mutagen's
  `easy=True` does not map; the scanner must read `TIT2`/`TPE1`/`TPE2`/`TALB` directly.
  Untagged CD rips need fallbacks: `.cue` sheet (TITLE/PERFORMER per FILE, compared after NFC normalization,
  since SMB returns NFD file names), then `NN - Artist - Title` file names, then the folder name. EAC cues can
  hold `....` for non-Latin names, so a file name wins over a cue placeholder. Folder art may have any name
  (`Artist - Album.jpg`). An untagged file is falsy in mutagen: test `f is not None`, not `if f`.
- **Formats: no transcoding needed.** FLAC, MP3, WAV, AIFF (and DSF/DFF, AAC, Ogg) are all accepted.
  The Evo reports `0:00:00` duration for WAV, so durations come from our own scan, not from the renderer.
- **Gapless: works.** With `SetNextAVTransportURI` queued as each track starts, the Evo chains tracks on
  its own with **no audible gap** (Ken Ishii mix, WAV, by ear). The Evo prefetches: before the end of a track it
  re-requests the rest of the current file (ranged GET) and then GETs the next file, a few seconds ahead of the change.
  The first spike run heard a gap only because it seeked to 12 s before the end, which leaves no time to prefetch.
- **Events:** GENA subscription works; `CurrentTrackMetaData` is `NOT_IMPLEMENTED`, so now-playing
  metadata must come from our own queue, not from the renderer.
- **Requests:** the Evo sends HEAD then GET without a range, then a ranged GET when seeking.
  User-Agent `StreamMagic/v142-b-008 (Model 4013)`.
- **RenderingControl:** `SetVolume`/`SetMute` available (volume was 15); leave volume to the knob by default.

Decision: the player engine queues the next track with `SetNextAVTransportURI` each time the renderer reports
a new current track (the renderer chains on its own, no server round trip), with advance-on-`STOPPED` kept only
as a fallback for renderers without SetNext.

### Phase 1: Library server  <- done, but for a Home view
- [x] Scanner: full scan, then incremental by mtime and size; ffprobe in a thread pool; albums grouped by folder + album
  title, disc subfolders (`CD1`, `Disc 2`) merged into one album; Synology `@eaDir`/`#recycle` skipped
- [x] Art: folder image (any name), then embedded art, then placeholder; 300 and 800 px JPEGs, content-addressed
- [x] Media endpoint: Range, correct MIME, `contentFeatures.dlna.org` / `transferMode.dlna.org`
- [x] API: albums, album detail, status, rescan; UI: cover grid / wall, album detail with tracklist
- [x] Track search (SQLite FTS5: title, artist, album; prefixes, accents ignored), results above the album wall
- [x] Artists view
- [ ] Home view (recently added)

### Phase 2: Player engine  <- first version done
- [x] Renderer registry, standard library: SSDP M-SEARCH, SSDP NOTIFY listener (the Evo only announces itself),
  StreamMagic probe of the /24 (`/smoip/system/info`); every MediaRenderer, `RENDERER_FILTER` to list fewer; choice saved
- [x] Server-owned queue so playback continues with the phone asleep
- [x] Gapless: SetNextAVTransportURI as each track starts; server advance on STOPPED as the fallback
- [x] State from `GetTransportInfo`/`GetPositionInfo` polling (1 s); the UI polls `/api/player` (no SSE, like More'Wax)
- [x] Volume via RenderingControl (slider on desktop; the knob keeps working)
- [x] Queue: play next, add to queue (albums and tracks), Up next panel (reorder, remove, jump, clear upcoming);
  stable queue entry ids in media URLs, SetNext re-sent when the next entry changes
- [ ] GENA events instead of polling; detect a renderer that went away

### Phase 3: UI (More'Wax look)
- Home (recently added/played), Library (cover wall), Album (tracklist), Artist, Search
- Persistent now-playing bar, full-screen now playing, queue sheet, renderer picker
- PWA manifest; Playwright screenshots at 390x844 and 1280x800

### Phase 4: Deploy on the DS1621+
- `network_mode: host`, `/volume1/music:/music:ro`, `/volume1/docker/wax-player:/data`
- Port 8780 (avoid DSM 5000/5001 and Media Server DLNA ports)
- CI publishes the image (Docker Hub or GHCR)
- Remote: through a proxy or a tunnel to port 8782, with a Google sign-in, never to 8780: Settings > Wax Everywhere (`docs/listen-from-outside.md`).

### Personal data  <- first version done
- [x] Album tags (free text, autocomplete), likes on albums and tracks, filter chips (Liked, tags), liked tracks list
- [x] Play counting (half the track or 4 minutes), Stats page (totals, top albums / tracks / artists, recent; all time,
  30 days, 7 days)
- Stored in `data/user.db`, separate from the `library.db` cache, keyed by album key and track path

### Phase 5: Enrichment and loose More'Wax link
- [x] Album editorial after each scan: MusicBrainz match (date, type, genres, links to Discogs, AllMusic, reviews),
  Wikipedia introduction and prose sections via Wikidata (CC BY-SA, attributed), stored in `user.db`; Refresh per album.
  AllMusic is linked only: no public API, scraping is against its terms.
- [x] Discogs: a link on the album's page, and covers in the picker with the owner's token
- Optional MusicBrainz / Discogs enrichment (credits, labels, years)
- "On vinyl" badge via More'Wax HTTP API (read-only, matched on Discogs master ID)
- Listening history

### Phase 6: Nice-to-haves
Playlists and smart playlists, radio mode, multiroom with a second renderer, optional transcoding.

## Risks

| Risk | Mitigation |
|---|---|
| No gapless via `SetNext` on the Evo | Caught in Phase 0; server-side advance fallback |
| Discovery fails in Docker | `network_mode: host`; spike runs on the NAS |
| Some formats rejected | `GetProtocolInfo`; optional ffmpeg transcoding |
| Slow scan on a large share | Incremental by mtime; background scan with SSE progress |
