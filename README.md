# wax-player

Self-hosted music library and UPnP player. Your files stay on the NAS, playback goes to a UPnP
renderer (built for the Cambridge Audio Evo), and the UI shares the look of
[More'Wax](https://github.com/eboudrant/more-wax).

Status: **Phase 0**, probing the renderer. See [docs/PLAN.md](docs/PLAN.md) for the full plan.

## Phase 0: run the Evo spike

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

### On the DS1621+ (host networking)

```bash
git clone https://github.com/eboudrant/wax-player.git && cd wax-player
# The image is private on GHCR. One-time login with a GitHub PAT that has read:packages:
sudo docker login ghcr.io -u eboudrant
sudo docker compose -f docker-compose.synology.yml pull
sudo docker compose -f docker-compose.synology.yml run --rm spike --list
sudo docker compose -f docker-compose.synology.yml run --rm spike --name Evo --album-dir "/music/Artist/Album"
```

The report lands in `/volume1/docker/wax-player/spike-report.json`. Edit the music volume in
`docker-compose.synology.yml` if your share is not `/volume1/music`.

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
pip install -r requirements.txt pytest ruff
ruff check .
pytest -q   # runs the spike against tests/fake_renderer.py (needs ffmpeg)
```

## License

MIT
