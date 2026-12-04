# wax-player plan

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
        |  HTTPS (LAN, or Cloudflare Tunnel)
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

- Python 3.12: `aiohttp` (API, SSE, media), `async-upnp-client` (SSDP, SOAP, events), `mutagen` (tags, art), `Pillow` (thumbnails)
- SQLite with FTS5 for search
- Frontend: Tailwind CDN, vanilla JS modules, hash router, no build step (same as More'Wax)
- Docker image for linux/amd64 (DS1621+ is a Ryzen V1500B)

## Target layout

```
server/
  app.py         aiohttp app, routes, SSE
  config.py
  db.py          SQLite schema + queries
  scanner.py     walk the music share, read tags, extract art
  media.py       file serving: Range, MIME, DLNA headers
  art.py         embedded / folder.jpg / sized thumbnails
  upnp/
    discovery.py SSDP, renderer registry
    renderer.py  AVTransport + RenderingControl wrapper
    didl.py      DIDL-Lite builder
  player.py      queue, gapless next, state machine
  auth.py        Google OAuth + LAN bypass (rewritten, not imported)
static/          index.html, styles.css, js/ (router, api, state, library, album, nowplaying, queue, search)
tools/           spike_evo.py
tests/           pytest, fake renderer, Playwright screenshots
```

## Phases

### Phase 0: Evo spike (go/no-go)  <- current

`tools/spike_evo.py` checks discovery, accepted formats, playback with DIDL metadata and cover art,
`SetNextAVTransportURI` gapless queueing, and event subscriptions. Run it from a laptop, then from
a container on the NAS. Output: `spike-report.json`.

Decisions that depend on it:
- `gapless_transition: true` -> queue the next track on the renderer (true gapless)
- `false` -> server advances on `STOPPED` events (small gap between tracks)
- `art_visible` -> confirms `upnp:albumArtURI` from our own server works
- `sink_formats` -> whether AIFF/WAV need transcoding

### Phase 1: Library server
- Scanner: full scan, then incremental by mtime; group by album artist + album + disc
- Art: embedded, then folder.jpg/cover.jpg, then placeholder; cached 300 and 800 px JPEGs
- Media endpoint: Range, correct MIME, `contentFeatures.dlna.org` / `transferMode.dlna.org`
- API: albums, artists, album detail, search

### Phase 2: Player engine
- Renderer registry (Evo first; other DLNA renderers, such as an AV receiver, should also appear)
- Server-owned queue so playback continues with the phone asleep
- Gapless strategy from Phase 0
- State from events plus `GetPositionInfo` polling, pushed to the UI over SSE
- Volume via RenderingControl

### Phase 3: UI (More'Wax look)
- Home (recently added/played), Library (cover wall), Album (tracklist), Artist, Search
- Persistent now-playing bar, full-screen now playing, queue sheet, renderer picker
- PWA manifest; Playwright screenshots at 390x844 and 1280x800

### Phase 4: Deploy on the DS1621+
- `network_mode: host`, `/volume1/music:/music:ro`, `/volume1/docker/wax-player:/data`
- Port 8780 (avoid DSM 5000/5001 and Media Server DLNA ports)
- CI publishes the image (Docker Hub or GHCR)
- Remote: Cloudflare Tunnel ingress `player.example.com -> http://<nas-ip>:8780`.
  Requests then come from the tunnel host, so the LAN bypass must use Cloudflare headers.

### Phase 5: Enrichment and loose More'Wax link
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
