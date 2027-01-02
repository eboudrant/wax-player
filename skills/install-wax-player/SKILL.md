---
name: install-wax-player
description: Install, upgrade or troubleshoot Wax Player, the self-hosted music library that plays FLAC, MP3, WAV, AIFF and AAC (.m4a) files on UPnP / DLNA network players (streamers, amplifiers, AV receivers). Use when the user wants to set up Wax Player on a NAS (Synology, QNAP), a Linux box, a Raspberry Pi, a Mac or a Windows PC, run it as a service, upgrade it, or fix "no device found", "the player does not play", or permission problems after an install.
---

# Install Wax Player

Wax Player (https://github.com/eboudrant/wax-player) scans music folders, serves a web UI on port 8780 and plays on
UPnP / DLNA renderers of the local network. It is a Python standard library server plus `ffprobe` / `ffmpeg`, shipped
as a Docker image `eboudrant/wax-player` (linux/amd64, linux/arm64). There is no account, and no login on port 8780.

Work through the steps in order. Ask the user when something is unknown; do not guess paths or addresses.

## Rules while installing

- **Music files are only read.** Mount the music read-only in Docker (`:ro`), never move, rename, retag or delete them.
  The one exception is Wax Player's own fixing of duplicate albums (Settings > Tidy up > Review…), which needs a
  writable mount: drop `:ro` only if the user asks for it, after saying that Wax Player can then move duplicate copies
  to a `.wax-trash` folder when they confirm it twice in the page.
- **Ask before** installing system packages, changing firewall rules, creating services that start at boot, or
  using `sudo`. Say what the command does first.
- **Do not play music or change the volume** on the user's devices to test the install: a device may be at a loud
  level. Confirming the device is listed in the UI is enough; let the user press Play.
- **Do not expose port 8780 to the internet**, by a router, a proxy or a tunnel: it has no login. If the user wants to listen
  away from home, point them to "Away from home" in the README. It is not part of an install.
- Before an upgrade, back up the data folder (see Upgrade).

## 1. Gather the facts

Ask, or find out on the machine:

1. **Which machine will run it.** It must stay on while music plays (the queue lives in Wax Player, not in the
   phone). Good hosts: a NAS, a home server, a Raspberry Pi 4 or 5, a Mac mini. A laptop works for a try.
2. **Where the music is**: a local folder, or a NAS share (`/volume1/music` on Synology, an SMB mount on a Mac such
   as `/Volumes/music`). Formats read: FLAC, MP3, WAV, AIFF, AAC in `.m4a` (with `.cue` sheets).
3. **What plays it**: a UPnP / DLNA "MediaRenderer" (most network streamers, AV receivers, some speakers and TVs).
   Brand and model help with troubleshooting. Cambridge Audio StreamMagic devices are found even when they ignore
   discovery. AirPlay-only, Chromecast-only and Bluetooth speakers are **not** supported.
4. **The network**: the host and the player must be on the same LAN and subnet, with multicast allowed (no guest
   Wi-Fi, no "client isolation" or "AP isolation" between them). The player fetches the music from the host on
   TCP 8780; discovery uses SSDP (UDP 1900, multicast 239.255.255.250).

## 2. Check the requirements

| | Docker (Linux, NAS) | Native Python (macOS, Linux, Windows) |
|---|---|---|
| Runtime | Docker with **host networking** (`network_mode: host`) | Python 3.12 or later, no pip packages |
| FFmpeg | in the image | `ffprobe` and `ffmpeg` on the PATH |
| Disk | about 800 MB for the image | the repo is small |
| Data | a writable folder for `/data` (database, covers, settings) | `./data` in the repo, or `--data DIR` |

Data size: the library cache is a few MB per 10,000 tracks plus cover art (a few hundred KB per album); the listening
history grows about 5 MB a year.

Commands to check:

```bash
uname -sm                                          # OS and CPU (x86_64/amd64 or aarch64/arm64)
docker version --format '{{.Server.Os}}/{{.Server.Arch}}' 2>/dev/null
python3 --version
ffprobe -version | head -1
lsof -nP -iTCP:8780 -sTCP:LISTEN 2>/dev/null || ss -ltn 'sport = :8780' 2>/dev/null   # port 8780 must be free
```

If port 8780 is taken, pick another one with `HTTP_PORT` (Docker) or `--port` (native) and use it everywhere below.
On a Synology, avoid DSM's 5000/5001.

## 3. Choose the install method

- **Linux or a NAS with Docker** (Synology Container Manager, QNAP Container Station, Unraid, a Pi with Docker):
  Docker, step 4A or 4B.
- **macOS or Windows**: native Python, step 4C. Docker Desktop does not give containers real host networking, so
  discovery fails there.
- **Linux without Docker**: native Python, step 4C.

## 4A. Docker Compose (Synology and other NAS)

The user-facing guide is `docs/install-synology.md` in the repository (also QNAP, Unraid, TrueNAS): follow it, and
point the user to it for the Container Manager steps.

**A Synology, with a browser you can control**: use the `install-on-synology` skill of this plugin, which works in DSM's pages.
The rest of this step is for SSH, and for other NAS.

Create a folder for the data **as the NAS user who can read the music**, not with `sudo`: the container runs the server as the
owner of that folder. When that is not possible, give the ids with `PUID` and `PGID` (`id <user>`; on Synology often
`uid=1026 gid=100`). A folder owned by root is given to the image's own user, 999:999.

```bash
mkdir -p /volume1/docker/wax-player /volume1/docker/wax-player-data
```

Write `/volume1/docker/wax-player/docker-compose.yml` (adapt the time zone and the volume paths; `MUSIC_DIR_DISPLAY` is how
folders are shown in the UI):

```yaml
services:
  wax-player:
    image: eboudrant/wax-player:base-2026.1    # what it runs in, with the last release
    container_name: wax-player
    network_mode: host
    restart: unless-stopped
    environment:
      - TZ=America/New_York
      - MUSIC_DIR_DISPLAY=/volume1/music
      - HTTP_PORT=8780
    volumes:
      - /volume1/music:/music:ro
      - /volume1/docker/wax-player-data:/data
      - wax-player-code:/code
volumes:
  wax-player-code:
```

The repo's `docker-compose.synology.yml` is the same file. Start it:

```bash
sudo docker compose up -d          # Synology over SSH; or create a Project in Container Manager with this file
sudo docker logs -f wax-player     # the server prints its address and the scan progress
```

On Synology, Container Manager's Project UI does the same: Project, Create, paste the file, Build.

## 4B. Docker run (any Linux)

```bash
docker run -d --name wax-player \
  --network host \
  -e PUID=$(id -u) -e PGID=$(id -g) -e TZ=Europe/Paris \
  -v /path/to/music:/music:ro \
  -v /path/to/wax-player-data:/data \
  -v wax-player-code:/code \
  --restart unless-stopped \
  eboudrant/wax-player:latest
```

With `PUID`/`PGID` the container gives the data folder to that user at start; no `chown` by hand. Ask for the
user's time zone for `TZ` (the daily backup runs at 03:30 local time).

## 4C. Native Python (macOS, Windows, Linux without Docker)

```bash
python3 --version    # 3.12 or later
git clone https://github.com/eboudrant/wax-player.git
cd wax-player
python3 server.py --music "/path/to/music"
```

The `python3` that comes with macOS, or with an older Linux, can be too old: on a Mac `brew install python`, elsewhere a newer Python beside
the system's (ask first). Install FFmpeg first if it is missing: `brew install ffmpeg` (macOS), `sudo apt install ffmpeg` (Debian, Ubuntu,
Raspberry Pi OS), `winget install ffmpeg` (Windows). On Windows use `py server.py` if `python3` is not found.

Options: `--music DIR` (more folders can be added later in Settings), `--data DIR` (default `./data`),
`--port N`, `--offline` (never look anything up online). The same settings exist as environment variables, or in
`<data>/.env`; see `docs/configuration.md`.

**macOS**: the first time the server looks for devices, macOS asks whether the app that started it (Terminal,
iTerm, the IDE) may find devices on the local network. It must be allowed (System Settings, Privacy & Security,
Local Network), otherwise no device shows and connections fail with "No route to host". A music folder on a NAS is
an SMB mount such as `/Volumes/music`; it must be mounted before the server starts.

**Windows** is not tested by the author, and nobody is known to have tried it: say so to the user. If devices are not found, allow Python through Windows Defender Firewall
for private networks (inbound TCP 8780 and UDP 1900).

### Keep it running (optional, ask first)

Linux, systemd (`/etc/systemd/system/wax-player.service`, then `sudo systemctl enable --now wax-player`):

```ini
[Unit]
Description=wax-player
After=network-online.target
Wants=network-online.target

[Service]
User=<user>
WorkingDirectory=/home/<user>/wax-player
ExecStart=/usr/bin/python3 server.py --music /path/to/music
Restart=on-failure

[Install]
WantedBy=multi-user.target
```

`/usr/bin/python3` has to be 3.12 or later too; else write the path of the one that is.

macOS, launchd (`~/Library/LaunchAgents/io.github.wax-player.plist`, then
`launchctl load ~/Library/LaunchAgents/io.github.wax-player.plist`): a LaunchAgent with `ProgramArguments`
`/usr/bin/env python3 /Users/<user>/wax-player/server.py --music /path/to/music`, `WorkingDirectory` set to the
repo, `RunAtLoad` and `KeepAlive` true, and `EnvironmentVariables` with a `PATH` that contains Homebrew
(`/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin`) so `ffprobe` is found. The Local Network permission applies
to this process too: check that devices show after a reboot.

### Backups (suggest it, ask first)

Wax Player backs up the user's own data (likes, tags, playlists, plays, history, settings, queues) every day at 03:30 into
`data/backups`, keeping 30 (Settings > Backup changes the time, the count and the folder, and restores). On a NAS,
offer to put backups on another share: in the compose file, `- /volume1/backup/wax-player:/backups` under `volumes`
and `BACKUP_DIR=/backups` under `environment` (the container gives the folder to the server's user).
Google Drive is another destination: it needs the user's own Google API client (type "TVs and Limited Input
devices", the app published so its access does not expire after 7 days); `docs/google-drive.md`
has the steps. The user pastes the client in Settings and enters a code at google.com/device: never ask for their
Google password or handle the client secret yourself.

## 5. Check the install

```bash
curl -s http://localhost:8780/api/status       # JSON with "tracks", "albums", "scan" and "version"
```

Then open `http://<host-ip>:8780` from a phone or computer on the same network. On first launch a setup wizard
asks for the music folder (in Docker it is `/music`, the mounted folder), the device to play on, and whether album info and
missing covers are looked up online (MusicBrainz, Wikipedia, Apple, Deezer: album titles and artists are sent to
them; say so to the user). The first scan reads every file with `ffprobe`; a large library on a NAS share takes a while,
and albums appear as they are read.

Discogs covers and more Discogs links need the user's own token, pasted by them in Settings > Services ("Discogs" in `docs/using.md`); never ask for it in the conversation.

On an iPad or a phone, suggest Safari > Share > Add to Home Screen: Wax Player then opens as an app, without the
browser's bars (it keeps its own settings: choose the device again there once).

The install is done when the library shows albums and the user's device is listed under the speaker button in the
header. Let the user press Play. For what comes after, use the `set-up-wax-player` skill.

## 6. Troubleshooting

| Symptom | Likely cause and fix |
|---|---|
| No device in the list | Not the same subnet, multicast blocked (guest Wi-Fi, AP isolation, a VLAN), Docker without host networking, macOS Local Network permission denied, or a firewall on UDP 1900. `RENDERER_HOSTS=<device-ip>` asks a Cambridge StreamMagic device directly; it does nothing for other brands. Check the device is a UPnP MediaRenderer. |
| Device listed, but it does not play or skips at once | The device cannot reach Wax Player on TCP 8780: a firewall on the host, or the wrong address. Set `PUBLIC_HOST=<host-lan-ip>` (the address the device fetches music and covers from), especially on hosts with several network interfaces, VPNs or Docker bridges. |
| Too many devices (TVs, other apps) | `RENDERER_FILTER=<brand or model>` lists only matching devices. |
| New music takes a while to show | Between scans Wax Player looks at the folders' dates every 5 minutes (Settings > Folders and scans > Look for new music, or `SCAN_CHECK_MIN`); a file is added once its copy is done, and Rescan now looks at once. Off (`0`): only the hourly scan finds it. |
| Library stays empty, or albums are missing | Files of another format (M4A, OGG, DSD...) are not read: Settings > Folders and scans says how many were left out. Or: wrong music path, the folder is not readable by the server's user (in Docker the data folder's owner, or `PUID`; the log says `cannot read the music folder`), or an SMB share not mounted yet. `docker logs wax-player` or the server output says which folder it scans. |
| `may not write in its data folder`, `unable to open database file`, permission denied on `/data` | Set `PUID`/`PGID` to the folder's owner (`id <user>`), or `chown -R <PUID>:<PGID> <data folder>`; the log says when the container could not change the owner (some network shares). On a Synology neither: the user's own Read/Write on the shared folder that holds the data, also for an administrator (docs/install-synology.md). |
| `ffprobe` not found (native) | Install FFmpeg, or set `FFPROBE=/full/path/to/ffprobe` and `FFMPEG=...`. |
| Port already in use | Another service on 8780: set `HTTP_PORT` / `--port`. |

## Upgrade

In Docker, Wax Player backs the data up by itself at the first start of a new version. A native install does not. Otherwise back up
first: Settings > Backup > **Back up now** (or a plain copy of the data folder with the server stopped; while it runs, `sqlite3 user.db ".backup user-backup.db"`). `user.db` holds the likes, tags, plays and history;
`library.db` is a cache that a scan rebuilds.

**In Docker**: the user presses **Update** in Settings > Updates (from the local network). It downloads the signed
release, restarts, and goes back by itself when the new version does not start; **Go back** returns to the version before. The image and
its name in the file stay as they are. Keep the `wax-player-code` volume: the new versions are in it.
**Install new versions at night** is a switch there, off at first: the user's choice.

**A new Base** (the image), when Settings > Updates says a version needs one ("needs base-2027.1") or that a fix is out ("base-2026.1.1 is out"); and a native install:

```bash
# Docker Compose: first change the name in the file (image: eboudrant/wax-player:base-2027.1), then
sudo docker compose pull && sudo docker compose up -d
# Docker run: docker pull eboudrant/wax-player:latest, then remove and re-create the container with the same command
# Native
git pull && <restart the server or the service>
```

Image tags: `base-2026.1` is the last release for that Base, `latest` the last release, `X.Y.Z` a fixed release (`26.1.1` is what the page calls app-2026.1.1, `26.1.0` is app-2026.1), `main` follows every merge (for testers).

A notice comes when a release is newer (Wax Player asks GitHub once a day; `UPDATE_CHECK=0` or offline mode turns it off). Updates from the
page are off with `--user` or `PUID=0`: the server could then change the code it runs.

## Uninstall

Stop and remove the container (`docker compose down`, or `docker rm -f wax-player`) or the service. The music is never
touched. The data folder (or the `wax-player-data` volume) holds the user's history and likes: delete it only if the
user confirms they do not want them.
