<p align="center"><img src="static/logo.svg" width="120" alt=""></p>

# Wax Player: your music library, played on your hi-fi

Wax Player plays the music you own (FLAC, MP3, WAV, AIFF) on your hi-fi. It runs at home, on your NAS or computer. You
browse your albums from any phone or computer, and the music plays on your streamer, amplifier or AV receiver, or in the
browser. Your files are neither changed nor uploaded, and there is no account.

**[Try the demo](https://eboudrant.github.io/wax-player/)**: the real interface with about 400 well-known albums (no sound).
**[Install it on a Synology](https://eboudrant.github.io/wax-player/install/)**, step by step.

![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)

<p align="center">
  <img src="tests/screenshots/desktop/album.png" width="820" alt="An album's page on a desktop browser">
</p>
<p align="center">
  <img src="tests/screenshots/mobile/library.png" width="200" alt="The library on a phone">
  <img src="tests/screenshots/mobile/now-playing.png" width="200" alt="The Now Playing screen">
  <img src="tests/screenshots/mobile/history.png" width="200" alt="History">
  <img src="tests/screenshots/mobile/settings.png" width="200" alt="Settings">
</p>

<sub>The albums and covers in the pictures are invented.</sub>

## Does it work with my player?

It should, if it is a **UPnP / DLNA** network player: most streamers, AV receivers and many amplifiers are, and some speakers
and TVs. Look for one of those words in its specifications. AirPlay-only, Chromecast-only and Bluetooth speakers do not
work. **The browser** you use can play too.

Two models were really tried so far, both mine: the **Cambridge Audio Evo 150 SE** and **CXN100**. The
[device test](#certified-devices) tells you about yours in 4 minutes.

- Your files are sent as they are, never converted.
- No gap between tracks when the player accepts the next one in advance (both of mine do).
- Covers and track names show on the player's own screen.

**Cambridge Audio** players (StreamMagic) do more: power on and off, sleep after 20 minutes with nothing playing, exact
volume, volume levelling between albums, and what the radio, Spotify or their own app plays shows in Wax Player.

### Certified devices

A model is certified once somebody who owns it ran Wax Player's device test and I read the report. It means "it works for them", not a
promise from the maker. The list is at [wax-player-certified](https://github.com/eboudrant/wax-player-certified), and those models have a mark in
the app. It starts with my own two players, and yours is welcome:

1. In **Settings > Devices**, open your player and press **Test this device**. It takes about 4 minutes: soft beeps, and questions about what
   you hear. Your music and volume come back afterwards.
2. Press **Send the report…**. You see all of it first: the model, the firmware and the results, never your device's name or your music.
3. GitHub opens with the report filled in, and you press Create. This needs a GitHub account, and the report is public.

A report that says something does not work helps as much. [How it works](docs/device-certification.md).

## Install

Put Wax Player on a machine that stays on while music plays: a NAS, a home server, a Raspberry Pi, a Mac mini. It must be
on the same network as your player.

- **Synology**: [the install guide](https://eboudrant.github.io/wax-player/install/), about 15 minutes. It has notes for QNAP, Unraid
  and TrueNAS too. Nobody has told me they tried those.
- **Another Linux machine or NAS**: Docker, below.
- **macOS or Windows**: from the source, below. Docker Desktop cannot find players on the network.
  I use it on a Mac; I have not tried Windows and know of nobody who has.
- **With Claude Code**: `/plugin marketplace add eboudrant/wax-player`, then `/plugin install wax-player@wax-player`, and ask
  "install Wax Player on my NAS". It asks before it changes anything. Another agent can follow
  [`skills/install-wax-player/SKILL.md`](skills/install-wax-player/SKILL.md).

Installed it on something other than a Synology, a Mac or plain Linux? [Tell me how it went](#help), also when all was well.

### Docker (Linux, NAS)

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
- `TZ`: your time zone.
- `wax-player-code:/code`: the updates you install. Keep the name: without it, removing the container brings back the image's version.

With Docker Compose, start from [`docker-compose.synology.yml`](docker-compose.synology.yml) and change the lines marked `<--`.
Images are for `linux/amd64` and `linux/arm64`; the tag `main` follows the main branch, for testers.

### From the source (macOS, Linux, Windows)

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

### First start

Open `http://<address>:8780`. A short wizard asks for your music folder, your player, and whether to look up album
information and missing covers online (album titles and artists are then sent to MusicBrainz, Wikipedia, Apple and Deezer).
Albums appear while the first scan reads them.

**There is no login at home.** Keep Wax Player on your home network; see [Away from home](#away-from-home).

## What it does

- **Library**: a wall of covers; artists, genres, tags, folders and tracks; search across all of them.
- **Playback**: the music goes on with your phone asleep. Repeat, shuffle, a waveform to seek in, a volume limit per player.
- **Queues**: one per player, or one that follows you from player to player.
- **Now Playing**: a big cover and analog VU meters that move with the music.
- **Playlists**: each person makes their own, from tracks and albums, at home and away.
- **History**: every listen, and Play resumes a track where it stopped. Likes, tags and statistics too. Incognito records nothing.
- **Profiles**: several people, one library. Each has their own likes, history, statistics and theme.
- **Album pages**: story, label, release date and missing covers, found online. Box sets are grouped as one album.
- **Edit an album**: title, artist, year, genres, cover. Your files keep their own tags.
- **Volume levelling**: albums play at about the same loudness.
- **New music**: shows up within minutes of being copied.
- **Duplicate albums**: listed, with the copy to keep.
- **Backups** every day, and **updates** from the page.
- **Away from home**, if you want it: a second port where people sign in with Google. Off until you turn it on ([how](#away-from-home)).
- **On a phone or iPad**: add it to the Home Screen and it opens like an app.

Wax Player only reads your music files. The one exception is a duplicate copy you choose to remove, which goes to a trash folder.

## What it does not do

- **Other formats**: AAC, Apple Lossless (`.m4a`), OGG and DSD files are not read. They do not show up in the library, and stay
  where they are. After a scan, Settings > Folders and scans says how many were left out, and of which kinds.
- **Playlists from `.m3u` files**: they are not read. Wax Player has playlists of its own, each person theirs.
- **The same music in several rooms**: Wax Player does not group players. Different players can play different music, but not
  the same music in step. Speakers that you grouped in the Sonos app should count as one player; I have not tried that on real ones.
- **A login at home**: there is none, so never open port 8780 to the internet ([Away from home](#away-from-home) says what to use instead). Profiles keep people's likes apart, and an
  admin's PIN protects settings, but neither keeps anybody out.

## Help

Something does not work, or you have a question? [Open an issue](https://github.com/eboudrant/wax-player/issues/new/choose): there is
a short form for a fault, for a player, and for a question. Issues are public, so leave out names, addresses and anything private.
An answer may take a few days.

**A security problem** is reported privately, not in an issue: [SECURITY.md](SECURITY.md) says how.

## Using it

### Playing music

Pick a player with the speaker button at the top, or **This browser**, then press **Play** on an album or tap a track.
Choosing another player takes the music along, unless that one is already playing.

The same list has the **sleep timer**: after 15 to 90 minutes, or at the end of the track or album. Cambridge players also
have a **power button** there; it needs their network standby setting on.

Tap the title in the bar to open **Now Playing**. For a tablet on a stand, bookmark `/?now`. The screen stays awake only over
https or on localhost (a browser rule).

**Settings > Devices**, per player:

- **Max volume**: Wax Player never goes louder. The player's own knob is not limited.
- **Levelling**: off at first. It moves the player's volume between albums, never within one.
- **Test this device**: finds what works on it, and [can get its model certified](#certified-devices).
- **Meters**: **Timing** matches the needles to what you hear, and **Calibrate…** measures it while you tap along.
  **Sensitivity** is how far they move. The volume does not change them.

### New versions and updates

Wax Player looks for a new version once a day and when you open Settings, and tells you what is new. It sends GitHub nothing
about you or your music. Turn it off in Settings > Updates or with `UPDATE_CHECK=0`.

- **In Docker, on any Linux machine**: press **Update**. The new version is downloaded, its signature is checked, and it starts. If it
  does not start, the version before comes back; **Go back** does that by hand. Not with `--user` or `PUID=0`.
- **At night, by itself**: **Install new versions at night** does it when nothing plays. Off until you turn it on. Large changes
  still wait for you.
- **From the source**: run `git pull` in the folder, then start Wax Player again.

Update works from your home network only, not through a remote address.

About once a year, a version needs a new **Base**: the Docker image Wax Player runs in. The page then names it and has the
steps for a Synology. Elsewhere:

With Docker Compose, write the new name in the file (`image: eboudrant/wax-player:base-2027.1`), then:

```bash
docker compose pull && docker compose up -d
```

With `docker run`, these, then your `docker run` command again, with the new name at its end:

```bash
docker pull eboudrant/wax-player:base-2027.1
docker stop wax-player && docker rm wax-player
```

Your music and your data are in your own folders, outside the container. How updates work:
[docs/self-update.md](docs/self-update.md), [docs/auto-update.md](docs/auto-update.md).

### Backups

Every day at 03:30, Wax Player saves your own data in a zip of a few MB: likes, tags, playlists, plays, history, chosen covers, settings
and queues. Never the music. The last 30 are kept in `data/backups`. Settings > Backup changes the hour, the number and the
folder, and has **Back up now** and **Restore**. Your current data is backed up before a restore and, in Docker, before a new version
opens it. That last one is in `data/backups` when the folder you chose is away just then.

### Backups to Google Drive

Backups can also go to your Google Drive, where Wax Player sees only the files it made. It takes a one-time setup on Google's
side: [docs/google-drive.md](docs/google-drive.md).

### Discogs

With a [personal access token](https://www.discogs.com/settings/developers) of your Discogs account, pasted in Settings >
Services, Wax Player finds more Discogs links and offers Discogs covers in **Change cover**. The token is never in a backup.
Discogs' images are for personal use: see its [API terms](https://support.discogs.com/hc/en-us/articles/360009334593).

### Fixing duplicate copies

Settings > Tidy up > Duplicate albums > **Review…** lists the albums found twice, and the copy to keep (lossless, then the
higher resolution, then the most tracks). Removing a copy needs the music mounted writable (no `:ro`).

- You confirm twice: you see the files, then type the album's title.
- The files go to a `.wax-trash` folder at the top of the music folder. Only **Empty trash…** deletes them for good.
- The copy to keep is never removed, and your likes, tags and plays move to it.
- It works from your home network only.

### Renaming or moving folders

Rename or move an album's folder when you like: Wax Player recognises it by its files, and your likes, tags, plays, cover and
corrections go with it. It works for 90 days, also when you copy the album first and delete the old folder later.
Settings > Tidy up lists the latest ones. An album is not recognised when:

- its files changed too (new tags, another format): do one, let Wax Player see it, then the other;
- your library has another copy that fits as well. What you added is kept, under the old folder's name.

### Away from home

Never open port 8780 to the internet: it has no login. Two ways instead:

- **Only you listen away from home:** Tailscale or a VPN, with nothing open.
- **Others too, or any browser:** Settings > Wax Everywhere opens a second port, 8782, for a proxy or a tunnel with https. Everybody signs in with Google there, and
  only people on your list get in. It is off until an admin with a PIN turns it on. It is new, and tried in one way so far: [read the guide first](docs/listen-from-outside.md).

Should somebody reach port 8780 from outside all the same, they can see your library and play. Wax Player then refuses only to change the music folders,
remove files, list, change or restore backups, install updates, and change the size of the history or a device's highest volume, and only when it can tell
where they come from. Once the second port has been used, it refuses them altogether, again when it can tell.

A name of your own works at home over https. Over plain http, use the IP address or a local name (`nas.local`), or set `ALLOWED_HOSTS`.
Once Settings > Wax Everywhere has been turned on, a name of your own has to be in `ALLOWED_HOSTS` over https too.

## Configuration

The wizard and Settings cover the usual choices. For the rest, set environment variables, or write them in `data/.env`.

| Variable | Default | Purpose |
|---|---|---|
| `PUID` / `PGID` | the owner of `/data` | Docker: the user and group the server runs as (`999` when root owns the folder) |
| `TZ` | `UTC` | Docker: your time zone (`Europe/Paris`), for the daily backup and the History |
| `MUSIC_DIR` | `/music` | Music folder to scan (more can be added in Settings) |
| `MUSIC_DIR_DISPLAY` | `MUSIC_DIR` | How folders are shown (in Docker: the host path, e.g. `/volume1/music`) |
| `DATA_DIR` | `./data` | The library cache, your own data, covers (see Data storage) |
| `BACKUP_DIR` | `DATA_DIR/backups` | Where backups go (Settings > Backup can choose another folder) |
| `HTTP_PORT` | `8780` | Web page, API and music for the players |
| `SCAN_INTERVAL_MIN` | `60` | Full rescan every so many minutes (0: at the start and on demand only) |
| `SCAN_CHECK_MIN` | `5` | Look for new music by the folders' dates (0: off, to let a NAS's disks sleep; also in Settings > Folders and scans) |
| `SCAN_WORKERS` | `8` | Files read at the same time |
| `METADATA_ONLINE` | `1` | Look up album information and missing covers online. `0` (as `--offline`): none of that, no check for new versions and no **Update** button. Backups to Google Drive and Wax Everywhere have their own switches |
| `METADATA_LANG` | `en` | Wikipedia's language for the album stories (English as the fallback) |
| `WAVEFORM` | `1` | The waveform seek bar (cached in `data/waveform`, up to `WAVEFORM_CACHE_MB`, default 100) |
| `METERS_CACHE_MB` | `100` | Room for the VU meters' levels in `data/meters` |
| `DLNA_TIME_SEEK` | `1` | Offer seeking by time (DLNA `OP=11`); `0` offers byte seeking only |
| `DEBUG_MEDIA` | | `1` logs every request a player makes for music: to see how it seeks |
| `UPDATE_CHECK` | `1` | `0`: never ask GitHub for new versions |
| `RENDERER_FILTER` | | List only the players whose maker, model or name contains this; empty lists every one |
| `RENDERER_HOSTS` | | Addresses of Cambridge StreamMagic players to ask directly, comma separated. Other players have to answer discovery |
| `BONJOUR` | `1` | Say on the local network where this server is, for clients on it to list it. `0`: say nothing |
| `ALLOWED_HOSTS` | | Names of your own that open Wax Player over plain http, comma separated (`music.example.com`). See [Away from home](#away-from-home) |
| `OUTSIDE` | | `0`: Settings > Wax Everywhere can never be turned on. Leave it out otherwise |
| `OUTSIDE_PORT` | `8782` | The port of Wax Everywhere, where everybody signs in |
| `PUBLIC_HOST` | auto | The address players fetch music and covers from (default: this machine's address on the network) |
| `FFPROBE` / `FFMPEG` | on the `PATH` | Where ffmpeg's tools are |

## How it is made

The browser only talks to Wax Player, and Wax Player talks to the players, the files and the online services.

```mermaid
graph LR
    Browser["Browser<br/><small>static/js: the page only</small>"]
    Server["Python server<br/><small>server/: library, queue, UPnP control</small>"]
    Files[("Music folders<br/><small>read only</small>")]
    Player["UPnP / DLNA player"]
    Online["MusicBrainz, Wikipedia,<br/>Apple, Deezer, Discogs<br/><small>optional</small>"]

    Browser <-->|HTTP| Server
    Server -->|ffprobe| Files
    Server -->|SOAP control, events| Player
    Player -->|fetches audio and covers| Server
    Server -.->|album info, covers| Online
```

- Server: Python's standard library, no packages. `ffmpeg` and `ffprobe` read the music.
- Page: Tailwind and plain JavaScript, no build step. Its script, icons and fonts are in the app: the page needs no internet. See its [design showcase](https://eboudrant.github.io/wax-player/design/).

### Data storage

```
data/                  # DATA_DIR
├── library.db         # cache of the music files: safe to delete, a scan makes it again
├── user.db            # your likes, tags, plays, history, chosen covers, album info: back this one up
├── settings.json      # music folders, players, queue setting, volume limits, setup choices
├── settings.json.bak  # its last good copy, used if it is ever damaged
├── queues/            # each player's queue, kept across restarts
├── backups/           # wax-player-backup-<date>.zip (BACKUP_DIR elsewhere)
├── google-drive.json  # the Google API client and access (never in a backup)
├── discogs.json       # the Discogs token (never in a backup)
├── admin.json         # the admin PIN (never in a backup)
├── google-signin.json # Wax Everywhere: its address, Google client and people (never in a backup)
├── signed-in.json     # Wax Everywhere: the browsers that are signed in (never in a backup)
├── devices.json       # Wax Everywhere: the devices let in (never in a backup)
├── art/               # covers in two sizes
├── waveform/          # waveforms
└── meters/            # VU meter levels
```

## Development

```bash
python3 -m venv .venv && . .venv/bin/activate
pip install ruff bandit
ruff format --check . && ruff check .
bandit -r server/ -ll --skip B104
python tools/run_tests.py
```

The tests need `ffmpeg`.

The page tests run Playwright in Docker against a mocked API with invented data
([`tests/screenshots/fixtures.js`](tests/screenshots/fixtures.js)), on a phone (390x844) and a desktop (1280x800):

- `npm run test:screenshots:build`: once, or after dependency changes.
- `npm run test:screenshots`: compares with `tests/screenshots/{mobile,desktop}`.
- `npm run test:screenshots:update`: after a change to the page. It makes them again: look at them, commit them.

Every change goes through a pull request with a note in [`CHANGES/`](CHANGES).

**The demo site** is made from [`demo/`](demo) by `python3 demo/build.py`, into `_site/`: the real page, with a pretend server in the
browser, an invented listener, and the albums of [`demo/albums.txt`](demo/albums.txt).

**Releases**: run the **Release** workflow with the short number (`26.6.0` for app-2026.6, see
[docs/version-names.md](docs/version-names.md)) and its kind: `normal`, `urgent`, or `manual` for a large change. The release's
notes come first ([docs/release-notes.md](docs/release-notes.md)), and signing needs a key
([docs/self-update.md](docs/self-update.md#making-the-key)).

The history of the plan is in [docs/PLAN.md](docs/PLAN.md).

## Built with

This project was vibe-coded with [Claude Code](https://claude.ai/code).

## License

Wax Player is under the [MIT](LICENSE) license.

The icon, and the letters of the title, were drawn by [@ahnyeshana](https://www.instagram.com/ahnyeshana/).

The page's script, icons and fonts are other people's work, kept in [`static/vendor/`](static/vendor/) with their licenses: Tailwind CSS and
Bootstrap Icons (MIT), and the fonts Barlow, Manrope, Michroma, Montserrat, Noto Serif, Press Start 2P and Saira (SIL Open Font License).

The recordings of the project's demo belong to their artists, under licenses of their own: [credits](demo/demo-music/v2/CREDITS.md).

The Docker image also holds [ffmpeg](https://ffmpeg.org/legal.html), a separate program with its own license: the GPL, as Debian
builds it, unmodified. Its license is in the image at `/usr/share/doc/ffmpeg/copyright`, and its source is at
[Debian](https://packages.debian.org/source/trixie/ffmpeg) (older versions: [snapshot.debian.org](https://snapshot.debian.org/package/ffmpeg/)).
