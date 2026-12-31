# Install Wax Player

Wax Player is a small server of your own. Put it on a machine that stays on while music plays: a NAS, a home server, a Raspberry Pi, a Mac mini.
It must be on the same network as your player.

| Your machine | How | Tried? |
|---|---|---|
| Synology NAS | [The step-by-step guide](https://eboudrant.github.io/wax-player/install/), about 15 minutes | Yes |
| QNAP, Unraid, TrueNAS | [Notes in the same guide](install-synology.md#another-nas) | Nobody has told me they did |
| Linux, Raspberry Pi | [Docker](#docker-linux-nas) | On plain Linux |
| Mac | [From the source](#from-the-source-macos-linux-windows) | Yes |
| Windows | [From the source](#from-the-source-macos-linux-windows) | Not that I know of |

On a Mac or Windows, do not use Docker Desktop: from inside it, Wax Player cannot find players on the network.

Rather not do it alone? [An AI agent can do it with you](ai-agents.md).

Installed it on something other than a Synology, a Mac or plain Linux? [Tell me how it went](../README.md#help), also when all was well.

## Docker (Linux, NAS)

Change the two `/path/to/` folders and the time zone, then paste:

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

- `--network host`: required, or Wax Player cannot find your players.
- `PUID` / `PGID`: the user it runs as. Without them, the owner of the data folder.
- **The data folder**: that user must be able to write in it. If not, Wax Player says so in its log (`docker logs wax-player`), with the user's number, and
  waits. It starts by itself once it may.
- `TZ`: your time zone.
- `wax-player-code:/code`: the updates you install. Keep the name: without it, removing the container brings back the image's version.

With Docker Compose, start from [`docker-compose.synology.yml`](../docker-compose.synology.yml) and change the lines marked `<--`.
Images are for `linux/amd64` and `linux/arm64`; the tag `main` follows the main branch, for testers.

## From the source (macOS, Linux, Windows)

First Python 3.12 or later, and `ffmpeg`, a free tool that reads the music files:

- **macOS**, with [Homebrew](https://brew.sh): `brew install python ffmpeg`
- **Debian, Ubuntu**: `sudo apt install python3 ffmpeg`
- **Windows**: Python from [python.org](https://www.python.org/downloads/), then `winget install ffmpeg`

`python3 --version` says which Python you have. The one that comes with macOS can be too old, and so is Debian 12's. Then:

```bash
git clone https://github.com/eboudrant/wax-player.git
cd wax-player
python3 server.py --music ~/Music
```

This is the main branch, a little ahead of the last release. Other options: `--data DIR` (default
`./data`), `--port 8780`, `--offline` (no look-ups online, no check for new versions), `--version`. On macOS, allow the Terminal to find devices on the
local network when it asks.

## First start

Open `http://<address>:8780`. A short wizard asks for your music folder, your player, and whether to look up album
information and missing covers online (album titles and artists are then sent to MusicBrainz, Wikipedia, Apple and Deezer).
Albums appear while the first scan reads them.

**There is no login at home.** Keep Wax Player on your home network; see [Away from home](../README.md#away-from-home).

On a phone or tablet, add the page to the Home Screen, and it opens like an app.

## What next

- [Using Wax Player](using.md)
- [Updates and backups](updates-and-backups.md)
- [Configuration](configuration.md), for the settings that are not in the page
