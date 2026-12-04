# wax-player

Self-hosted music library and UPnP player. Your files stay on the NAS, playback goes to a UPnP
renderer (built for the Cambridge Audio Evo), and the UI shares the look of
[More'Wax](https://github.com/eboudrant/more-wax).

Status: **Phase 1**, library and cover wall. Phase 0 (Evo spike) is done: art, formats and gapless playback work.
See [docs/PLAN.md](docs/PLAN.md) for the full plan.

Same architecture as More'Wax: Python standard library only (`http.server`, `sqlite3`), plus `ffprobe`/`ffmpeg`
for tags and cover art. No pip install needed to run the server.

## Run the server

### Locally (macOS, music share mounted)

```bash
brew install ffmpeg
MUSIC_DIR=/Volumes/music python3 server.py
```

Open http://localhost:8780. The first scan reads every file once (about 0.2 s per file over SMB, 8 in parallel);
later scans only read new or changed files. Library data goes to `data/` (`DATA_DIR` to change it).

### On the DS1621+

```bash
# The image is private on GHCR. One-time login with a GitHub PAT that has read:packages:
sudo docker login ghcr.io -u eboudrant
sudo docker compose -f docker-compose.synology.yml pull
sudo docker compose -f docker-compose.synology.yml up -d
```

Web UI at `http://<nas-ip>:8780`. Edit the music volume in `docker-compose.synology.yml` if your share is not `/volume1/music`.

### Settings (environment variables, or `data/.env`)

| Variable | Default | Purpose |
|---|---|---|
| `MUSIC_DIR` | `/music` | Music folder to scan |
| `MUSIC_DIR_DISPLAY` | `MUSIC_DIR` | How album folders are shown in the UI (in Docker: the host path, e.g. `/volume1/music`) |
| `DATA_DIR` | `./data` | `library.db` (cache of the files, safe to delete), `user.db` (your tags, likes and plays: back it up), cover art |
| `HTTP_PORT` | `8780` | Web UI, API and media port |
| `SCAN_INTERVAL_MIN` | `60` | Rescan period (0 = startup and on demand only) |
| `SCAN_WORKERS` | `8` | Parallel ffprobe calls |
| `METADATA_ONLINE` | `1` | Fetch album editorial from MusicBrainz and Wikipedia after scans (sends album titles and artists to them) |
| `WAVEFORM` | `1` | Waveform seek bar: compute each played track's outline with ffmpeg (cached in `data/waveform`, about 4 KB a track, `WAVEFORM_CACHE_MB` caps it, default 100) |
| `METADATA_LANG` | `en` | Wikipedia language for the editorial (English, then other languages, as fallbacks) |
| `RENDERER_FILTER` | `cambridge` | Devices listed in the picker (match on manufacturer, model or name; empty = every UPnP renderer) |
| `RENDERER_HOSTS` | | Extra device IPs to probe, comma separated, if discovery is blocked on your network |
| `PUBLIC_HOST` | auto | Address the device uses to fetch music and covers from wax-player (default: this machine's LAN IP) |

## Playing music

Pick a device with the speaker button in the header: wax-player lists the Cambridge devices it finds on the network
(SSDP search, SSDP announcements, and a StreamMagic probe of the local /24, so devices that ignore searches, like the
Evo 150 SE, still show up). Then press **Play** on an album, or click a track to play from there. The queue lives in
wax-player, so playback continues with your phone asleep; the next track is queued on the device for gapless playback.
The server must reach the device and the device must reach the server on port 8780 (host networking in Docker).

## Phase 0 tools: probe a renderer

The tools need the dev dependencies: `pip install -r requirements.txt`. To play a whole album with gapless chaining,
use `tools/play_album.py --location <description URL> --album-dir <folder>`.

The spike discovers the renderer, plays two tracks with cover art from a small built-in HTTP server,
and tests gapless queueing (`SetNextAVTransportURI`) and event subscriptions. It writes `spike-report.json`.

### From a laptop on the same LAN

```bash
python3 -m venv .venv && . .venv/bin/activate
pip install -r requirements.txt

python tools/spike_evo.py --list                                  # find renderers
python tools/spike_evo.py --name Evo --album-dir "/path/to/Album"  # full probe
```

The spike asks two questions during playback: whether the cover art shows on the Evo and in
StreamMagic, and whether the track change was gap-free. Use an album that is truly gapless
(a live album or a DJ mix) to judge the second one.

### Useful flags

| Flag | Purpose |
|---|---|
| `--location URL` | Skip SSDP and use the renderer's description URL directly |
| `--host-ip IP` | Force the IP the renderer uses to reach the spike |
| `--port / --event-port` | Media and event callback ports (default 8780 / 8781) |
| `--yes` | Non-interactive |
| `--keep-playing` | Do not stop playback at the end |

## Images

CI publishes a private `linux/amd64` image (DS1621+) to `ghcr.io/eboudrant/wax-player` on every push to `main`.

## Development

```bash
pip install -r requirements.txt ruff bandit   # requirements.txt: tools only
ruff format --check . && ruff check .
bandit -r server/ server.py -ll --skip B104
python -m unittest discover -s tests   # tags, library scan + HTTP API, spike vs fake renderer (needs ffmpeg)

# Screenshot tests (Playwright in Docker, fake data only)
npm run test:screenshots:build
npm run test:screenshots            # compare with tests/screenshots/{mobile,desktop}
npm run test:screenshots:update     # after a UI change: regenerate, review, commit the PNGs
```

## License

MIT
