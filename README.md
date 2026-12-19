# wax-player: your music library, played on your hi-fi

wax-player is a self-hosted music library and player. It scans your music folders (FLAC, MP3, WAV, AIFF), shows
them as a cover wall you browse from any browser, desktop or phone, and plays them on the UPnP / DLNA players of
your network: network streamers, amplifiers, AV receivers, some speakers and TVs. Think of a small, private Roon:
your files stay where they are, nothing is uploaded, and no account is needed.

It shares its look with [More'Wax](https://github.com/eboudrant/more-wax), the vinyl collection app.

**[Try the demo](https://eboudrant.github.io/wax-player/)**: the real interface in your browser, with about 400 well-known
albums across every genre and two pretend devices (nothing plays out loud).
**[See the design system](https://eboudrant.github.io/wax-player/design/)**: wax-design's tokens, themes and components.

![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)

<p align="center">
  <img src="docs/screenshot-desktop.png" width="820" alt="Album page on a desktop browser">
</p>
<p align="center">
  <img src="docs/screenshot-library.png" width="200" alt="Library">
  <img src="docs/screenshot-album.png" width="200" alt="Album">
  <img src="docs/screenshot-queue.png" width="200" alt="Up next">
  <img src="docs/screenshot-setup-folder.png" width="200" alt="Setup wizard">
</p>

<sub>Screenshots use invented albums and covers.</sub>

## Features

- **Library**: cover grid or full-screen wall; browse by artist, genre, tag, folder, or a sortable list of every track (by
  title, artist, year, length, date added, plays, quality); search tracks, albums, artists and folders
  (an artist's name shows their albums first, then their own tracks).
- **Playback on your network players**: gapless (the next track is queued on the device), no transcoding, cover art on
  the device's screen and app. The queue lives in wax-player, so playback continues with your phone asleep.
- **History, Album, Up next**: one timeline in a side drawer. Up next is the future (play next, add to queue, reorder);
  History is every listen, newest first, with how it ended (played, skipped, stopped at 2:13); Album is what plays now:
  its tracklist and its story. Back and Forward on the player walk that timeline, into yesterday's listens if you like;
  Play resumes a track where it stopped.
- **Player**: repeat (the whole queue or one track) and shuffle, kept per device with its queue; waveform seek bar with the time under the pointer, seeks that land on the exact frame (also in a long
  silence, where a device's own pick can be minutes off), volume with an optional limit per device.
- **Now Playing screen**: big cover and big buttons, the track's waveform as the seek bar (above the volume), a stereo pair of analog level meters in dB, the album at a glance, volume
  with the mouse wheel or a slider. Made for a tablet on a stand, a phone in the car or a screen across the room: it
  fits any screen in either orientation and keeps it awake. The needles move like an amp's: with the sound (the levels
  measured in the file, at the position the device plays, worked out to a few hundredths of a second) and with the
  volume (the device's volume in dB, on Cambridge StreamMagic devices and in the browser), at the standard VU speed.
  Two looks, per device (Settings > Devices): **Warm**, a backlit cream VU face, and **Blue
  glow**, the power meters of a classic high-end amplifier: an electric blue window in black glass, a watts scale over
  decibels down to -60 dB (set the amplifier's rated power per channel in Settings); with it the whole screen turns to
  black glass, the cover's colours as a faint tint, the controls in light blue.
- **Volume levelling between albums** (album gain, like ReplayGain): each album plays at about the same loudness. The
  files are never changed: the device's volume is turned up or down between albums, never within one (gapless albums
  and mixes are untouched), never above the device's max volume. Loudness comes from ReplayGain tags or is measured
  with ffmpeg (EBU R128) in the background, the album about to play first.
- **A queue per device, or one for all**: by default each device has its own queue (like Roon) and each browser
  chooses the device it plays on, so the living room and your laptop play different music at the same time. Settings
  switches to one queue that follows you from device to device (like Spotify).
- **Play in the browser**: "This browser" in the device list plays on the computer or phone you are using, with
  the same history and statistics. A browser playing for itself is seen only there. Files are sent as they are, never converted: AIFF, which only Safari plays,
  is read by the page itself in the other browsers. Through a tunnel, this also plays away from home.
- **Album pages**: release date, label, album story and genres from MusicBrainz and Wikipedia, box sets and
  multi-disc releases grouped as one album (CD1/, CD 2/, Disc 3/ subfolders too, when their titles differ only by a
  disc marking or punctuation; discs with titles of their own stay apart), missing covers found online (or chosen by hand).
- **Sets you group yourself**: several albums become one multi-disc album, from an album's page, by selecting covers on
  the wall (the Select button, or a long press on a phone), or from the likely sets listed in Settings > Library. Order
  and name the discs, choose the title and cover, play the set or one disc. No music file changes; ungrouping gives every
  album back with its tags, likes, cover and plays.
- **Edit an album**: correct its title, artist, year and genres, or use a picture of your own as the cover. What you write
  sits over the files' tags, which are never changed: each field also offers what the files and MusicBrainz say, and goes
  back to the files with one tap. Likes, tags, plays and history stay with the album, and it is looked up online again
  under its new name.
- **Your own data**: likes, tags, play counts and time listened per track and album, a detailed listening history
  (about 5 MB a year of regular listening, with a size limit in Settings) and listening statistics, kept apart from the
  library cache and keyed by file path, so they survive rescans.
- **Listening statistics**: time heard per day, week, month or year, streaks and sessions, a weekday by hour map
  of when you listen, genres, decades, formats and how old the music was when you played it, skip rate, completion and
  albums played start to finish.
- **Incognito**: one click in the top bar and nothing you play is recorded (history, play counts, resume points)
  until you turn it off.
- **Duplicate albums**: Settings lists the albums found twice (an error when one folder's tags disagree, a warning for
  a copy in another folder) and suggests the copy to keep: lossless, the higher resolution, the most tracks.
  Fix them from that list, one by one or several at once; see "Fixing duplicate copies" below.
- **New music, while you copy it**: every few minutes (5 by default, Settings > Library) wax-player looks at the
  folders' dates, not every file, and reads the files of a folder that changed. A file still being copied is never
  read: each track is added once its own copy is done, so an album fills in during the copy, marked "Arriving" until
  nothing has come for 30 seconds. Album info, loudness and the duplicate check wait for the album to be complete.
- **A Home Screen app** on an iPad or a phone: in Safari, Share > Add to Home Screen (Chrome: Install). It opens with no
  browser bars, nothing to swipe out of; in a browser, the full-screen button in the top bar (an iPad: only the button
  leaves full screen, a pull down at the top of the page is held).
- **Several music folders**, a NAS share included; files are only read, never moved or retagged (except a duplicate
  copy you remove yourself, into a trash folder).
- **New versions**: a notice when a release is out, with what is new; on a NAS, an Update button once a small task is set up
  (no Docker access for wax-player, and the old version back by itself if the new one does not start).
- **Setup wizard** on first launch: music folder, device, and whether album info is looked up online.

## Requirements

- A UPnP / DLNA renderer on the same network (a "MediaRenderer": most network streamers and AV receivers are).
  Tested with a Cambridge Audio Evo 150; Cambridge StreamMagic devices that ignore discovery are found anyway.
- [FFmpeg](https://ffmpeg.org/) (`ffprobe` reads tags and covers; it is in the Docker image).
- Python 3.12 or later, or Docker on Linux. No pip packages: the server uses the Python standard library only.

wax-player and the player must reach each other: the player fetches the music from wax-player (port 8780).

## Install with your AI agent

The repo ships an agent skill, [`skills/install-wax-player`](skills/install-wax-player/SKILL.md), that walks a coding
agent through the install: it asks where your music is and what plays it, checks the requirements, picks Docker or
Python for your machine, writes the config, checks the result and knows the usual network problems. It never touches
your music files, and it leaves the first Play to you.

In Claude Code:

```
/plugin marketplace add eboudrant/wax-player
/plugin install wax-player@wax-player
```

then ask "install wax-player on my NAS". On a **Synology**, a second skill,
[`skills/install-on-synology`](skills/install-on-synology/SKILL.md), works in DSM's own pages in a browser the agent controls:
you sign in yourself, it shows you every setting before it creates anything, and it also does updates. With another agent, point it at the file:
"Follow https://raw.githubusercontent.com/eboudrant/wax-player/main/skills/install-wax-player/SKILL.md to install
wax-player on this machine."

## Quick start

### Option A: run it from the command line (macOS, Linux)

```bash
git clone https://github.com/eboudrant/wax-player.git
cd wax-player
brew install ffmpeg          # macOS; Debian/Ubuntu: sudo apt install ffmpeg
python3 server.py
```

Open http://localhost:8780 (or the network address the server prints). A setup wizard asks for your music folder,
the device to play on, and whether album info and covers are looked up online. Press Ctrl+C to stop the server.

Options:

```
python3 server.py --music ~/Music      # music folder (more can be added in Settings)
                  --data ~/wax-data    # where the library and your likes, tags and plays are kept (default ./data)
                  --port 8780          # web UI and media port
                  --offline            # never look anything up online
                  --version
```

### Option B: Docker (Linux, NAS)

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

`PUID` / `PGID`: the user the server runs as (the container gives it the data folder at start; never root). Without them, the
user who owns the data folder.
`TZ`: your time zone, for the daily backup's time.

Host networking is required: device discovery (SSDP) and device events do not cross Docker's bridge network. Docker
Desktop on macOS and Windows does not offer it reliably: use option A there.

### Option C: Docker Compose (Synology and other NAS)

**Synology, step by step: [the install guide](https://eboudrant.github.io/wax-player/install/)**, with pictures and a form that
writes the project's file. Its text is [docs/install-synology.md](docs/install-synology.md) (Container Manager, first
start, updating, backups, remote access, and notes for QNAP, Unraid and TrueNAS).

[`docker-compose.synology.yml`](docker-compose.synology.yml) is the file: change the lines marked `<--` (your
user's ids, time zone and shares). Web UI at `http://<nas-ip>:8780`.

Images are published for `linux/amd64` and `linux/arm64`: `latest` is the last release, `main` follows the main branch.

## Configuration

The setup wizard and the Settings page cover the usual choices (music folders, device, volume limit). Everything can
also be set with environment variables, or in `data/.env`; the environment wins over the wizard.

| Variable | Default | Purpose |
|---|---|---|
| `PUID` / `PGID` | the owner of `/data` | Docker: the user and group the server runs as, given the data folder at start (`999` when root owns it) |
| `TZ` | `UTC` | Docker: your time zone (`Europe/Paris`), for the daily backup's time and the History |
| `MUSIC_DIR` | `/music` | Music folder to scan (more can be added in Settings) |
| `MUSIC_DIR_DISPLAY` | `MUSIC_DIR` | How album folders are shown in the UI (in Docker: the host path, e.g. `/volume1/music`) |
| `DATA_DIR` | `./data` | `library.db` (cache of the files, safe to delete), `user.db` (your tags, likes and plays: back it up), cover art |
| `BACKUP_DIR` | `DATA_DIR/backups` | Where backups go (Settings > Backup can choose another folder); in Docker, mount a share there |
| `HTTP_PORT` | `8780` | Web UI, API and media port |
| `SCAN_INTERVAL_MIN` | `60` | Rescan period (0 = startup and on demand only) |
| `SCAN_CHECK_MIN` | `5` | Look for new music between scans: the folders' dates only (0 = off, e.g. to let a NAS's disks sleep; Settings > Library changes it: 1, 5, 15, 60) |
| `SCAN_WORKERS` | `8` | Parallel ffprobe calls |
| `METADATA_ONLINE` | `1` | Look up album info (MusicBrainz, Wikipedia) and missing covers (Apple, Deezer, MusicBrainz; Discogs if you gave a token): album titles and artists are sent to them |
| `METADATA_LANG` | `en` | Wikipedia language for album stories (English, then other languages, as fallbacks) |
| `WAVEFORM` | `1` | Waveform seek bar, computed with ffmpeg on first play (cached in `data/waveform`, about 4 KB a track, `WAVEFORM_CACHE_MB` caps it, default 100) |
| `METERS_CACHE_MB` | `100` | Room for the VU meter levels of the Now Playing screen, measured with ffmpeg when a track is shown there (`data/meters`, about 30 KB for 5 minutes) |
| `DLNA_TIME_SEEK` | `1` | Offer seeking by time (DLNA `OP=11`); `0` offers byte seeking only, as before |
| `DEBUG_MEDIA` | | `1` logs every media request a device makes (byte ranges, time seeks): to see how a device seeks |
| `UPDATE_CHECK` | `1` | Ask GitHub once a day for the latest release, for the "new version" notice (nothing else is sent; never in offline mode). `0` turns it off for good; Settings > Updates also can |
| `RENDERER_FILTER` | | Only list devices whose manufacturer, model or name contains this (e.g. `cambridge`); empty lists every UPnP renderer |
| `RENDERER_HOSTS` | | Extra device IPs to probe, comma separated, if discovery is blocked on your network |
| `PUBLIC_HOST` | auto | Address the device uses to fetch music and covers from wax-player (default: this machine's LAN IP) |

### Discogs

An album's page links to it on Discogs when MusicBrainz knows the link: nothing to set up. With a token from your own
Discogs account (free), wax-player also:

- looks for the albums MusicBrainz has no Discogs link for, by artist and title, in the background. A large library
  takes a while the first time (at most 30 requests a minute, half of what Discogs allows);
- offers Discogs covers in **Change cover**: the images of the album's page and the front of each pressing, or what a
  search finds. They are smaller than the other sources' (about 600 pixels). Discogs is never used to pick a cover
  automatically.

Make a **personal access token** on [discogs.com/settings/developers](https://www.discogs.com/settings/developers)
and paste it in Settings > Services (from your local network only). It is kept in `data/discogs.json`, readable by
wax-player's user only, sent to Discogs only, never shown again and never in a backup. Discogs' images are for
personal, non-commercial use: see its [API terms](https://support.discogs.com/hc/en-us/articles/360009334593).

### Backups

Settings > Backup saves your own data in one zip of a few MB: likes, tags, plays, the listening history, album
loudness, the covers you chose online, your settings and each device's queue. The music files are never in it, and
the library cache only if you tick it (a scan makes it again).

- **When**: every day at a time you choose (03:30 unless you change it), and with **Back up now**.
- **Where**: `data/backups` unless you set `BACKUP_DIR` or choose a folder in Settings. On a NAS, put backups on
  another share or disk: mount it in the compose file (`- /volume1/backup/wax-player:/backups`) and set
  `BACKUP_DIR=/backups`. Synology Hyper Backup or Cloud Sync can then copy that folder anywhere.
- **Kept**: the last 30 (5, 10, 30 or 90); wax-player only ever removes its own `wax-player-backup-*.zip` files.
- **Download** a backup from the list to keep a copy elsewhere.
- **Restore**: from the list, confirmed by typing `RESTORE`. Your current data is backed up first (listed as "before a
  restore"), so a restore can be undone; wax-player then starts again with the restored data (the same command, in
  the same process: Docker, a service or a terminal alike).

Changing backups, downloading and restoring work from your local network only, not through a remote connection.
- Before an update: the first start of a new version backs your data up by itself before opening it (the last 5 are
  kept), so you can go back to the old version and restore what it had.

### New versions and updates

Settings > Updates shows the version that runs and the latest release. Once a day wax-player asks GitHub which release is the
latest (a plain request, nothing about you or your music); when it is newer, a notice says so, with a link to what is new. Close
it and it comes back only for the next version. Turn the check off there, or with `UPDATE_CHECK=0`; offline mode never asks.

In Docker, **Update** there (or in the notice) brings the new version, from your local network: wax-player's code is downloaded from the
GitHub release, checked against a signature, and started, while the image stays the same. If it does not start, the version before comes
back by itself; **Go back** does the same by hand. No access to Docker and nothing to set up on the NAS. Keep `/code` in a volume: the
downloaded versions are there. About once a year a version needs a new image, and the page says so. Off with `--user` or `PUID=0`. The
design: [docs/self-update.md](docs/self-update.md).

### Backups to Google Drive

Google Drive is a second destination, beside the folder or instead of it, with its own number of backups kept. The
same zip goes to a "wax-player backups" folder in your Drive. wax-player asks only for the `drive.file` permission:
it sees the files it creates, nothing else in your Drive.

Google needs an API client of your own (a public project cannot ship one). Once, in a few minutes, free:

1. Open [console.cloud.google.com](https://console.cloud.google.com), create a project (any name, e.g. "wax-player").
2. **APIs & Services > Library**: enable the **Google Drive API**.
3. **Google Auth Platform** (OAuth consent screen): an app name and your address, audience **External**. Then
   **Audience > Publish app**: an app left in "Testing" has its access expire after 7 days, which would stop the daily
   backups. `drive.file` needs no review by Google.
4. **Clients > Create client**, type **TVs and Limited Input devices**: copy the **Client ID** and **Client secret**.
5. In wax-player, Settings > Backup > Google Drive: paste them, **Save**, then **Connect**. wax-player shows a code:
   open `google.com/device` on any phone or computer, enter it, choose your account and allow (if Google says the
   app is not verified, it is your own: **Advanced**, then continue). The page updates by itself. No browser is
   needed on the NAS.

The client secret and the access are kept in `data/google-drive.json` (readable by wax-player only), never shown in
the page and never put in a backup. **Disconnect** forgets them and revokes the access; the backups stay in your
Drive. A backup on the Drive is restored from the same list, the same way.

### Fixing duplicate copies

Settings > Library > Review… lists duplicate albums. Fix them there, one by one (**Fix…** on a copy) or several at
once (select them, or **Select the same files**, then **Fix selected…**), or clean them up on disk yourself. Fixing
needs the music mounted writable in Docker (`/volume1/music:/music`, without `:ro`); with `:ro` the list only reports.

- every fix is confirmed twice: the files are listed first, then you type the album title (one copy) or
  `REMOVE <count>` (several); several copies are all checked before anything moves;
- the files go to a `.wax-trash` folder at the top of their music folder (restore them by hand, e.g. in File Station);
  the album's folder goes as a whole only when nothing else is in it but cover images, rip files and NAS thumbnails;
- each entry says why: for a warning, how the copies differ (format, tracks, year, or the same files); for an error
  (one folder), which tags differ on which tracks, and what it is: two copies of the same tracks (Fix… offered), or
  one album whose tags disagree (retag it: nothing is ever moved for those). The discs of a set in their own
  subfolders (CD1, CD2) are not duplicates, even when their album titles differ a little;
- the copy marked Keep (or the one you chose with "Keep this one") is never removed, nor the last copy of an album;
  your likes, tags and plays move to it;
- **Empty trash…** deletes for good, confirmed twice too (type `DELETE`);
- files are never removed through a Cloudflare Tunnel, only from your local network.

Every other part of wax-player only reads the music files.

wax-player has no login: keep it on your home network, or put it behind an authenticating proxy (for example
Cloudflare Access) before exposing it on the internet.

## Playing music

Pick a device with the speaker button in the header, or **This browser** to play on the device you are using.
Each browser remembers its own choice, and each device has its own queue. Music that plays comes along when you
choose another device (it goes on there from about the same point), unless that device is already playing: then
both go on. With **Settings > Devices > Queue > One queue for every device**, there is one queue and one current
device for everyone instead, and switching always moves the queue. wax-player finds players with SSDP searches and announcements,
and probes the local network for Cambridge StreamMagic devices, which do not always answer searches. Then press
**Play** on an album, or click a track to play from there.

The expand button on the player bar (or a tap on the title) opens the **Now Playing** screen, also at `/#now` for a
bookmark. The speedometer button swaps the cover for the big meters; the vinyl button, the cover or the album name open
the Album tab beside it. The mouse wheel anywhere on the screen changes the volume. The screen stays awake while it is
open when wax-player is reached over https or on localhost (a browser rule).

**Settings > Devices > Meters**, per device: **Timing** moves the needles later or earlier to match what you hear
(a device keeps some sound before it plays it). **Calibrate…** measures it: a click plays on the device for about 20
seconds and you tap along with the beat (tapping in rhythm is precise to a few hundredths of a second, reacting to a
single sound would add your reaction time); the music playing comes back afterwards, at the same place. The meters
show the music's own level, as a streamer's own meters do: the volume plays no part, so they read the same at any
volume. They read in dB below digital full scale, from -40 to +3 (the blue face from -60): 0 dB, where the red starts,
is the most a file can hold (0 dBFS RMS), so mastered music swings in the middle and upper part of the dial and stays
short of the red, a loud modern master higher than an older or a quieter record.

**Settings > Devices > Levelling** turns volume levelling on per device (off by default). The Now Playing screen shows
the correction of the album playing ("levelled -3.5 dB"). Your own volume (the knob, the app) still rules: the next
album is levelled from wherever you set it. Measuring a whole library takes a while (about a second a track on a NAS);
it only runs while levelling is on for a device.

Volume changes go through UPnP (or StreamMagic on Cambridge devices). A per-device maximum in Settings keeps
wax-player from ever setting it louder; the device's own knob and app are not limited.

## Architecture

wax-player follows the same **fat server / thin client** rule as More'Wax: the browser only talks to wax-player, and
wax-player talks to the devices, the music files and the online services.

```mermaid
graph LR
    Browser["Browser<br/><small>static/js: UI only</small>"]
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

- Server: Python standard library (`http.server`, `sqlite3`, sockets for SSDP, `urllib` for SOAP), `ffprobe` and
  `ffmpeg` as subprocesses. No pip packages.
- Client: Tailwind (CDN) and vanilla JavaScript, no build step.
- Covers are served with content-addressed URLs, because devices cache art by URL.

### Data storage

```
data/                  # DATA_DIR, git-ignored
├── library.db         # cache of the music files: safe to delete, a scan rebuilds it
├── user.db            # your likes, tags, plays, chosen covers, album info: back this one up
├── settings.json      # music folders, last device chosen, queue setting, volume limits, setup choices
├── queues/            # the play queue of each device, kept across restarts
├── backups/           # Settings > Backup: wax-player-backup-<date>.zip (BACKUP_DIR elsewhere)
├── google-drive.json  # the Google API client and access for Drive backups (never in a backup)
├── discogs.json       # the Discogs token (never in a backup)
├── art/               # cover art in two sizes
├── waveform/          # waveform cache
└── meters/            # VU meter levels cache
                       # (album loudness for levelling is in user.db: u.album_loudness)
```

## Development

```bash
python3 -m venv .venv && . .venv/bin/activate
pip install ruff bandit
ruff format --check . && ruff check .
bandit -r server/ -ll --skip B104
python -m unittest discover -s tests    # needs ffmpeg
```

Screenshot tests run Playwright in Docker against a fully mocked API with invented data
([`tests/screenshots/fixtures.js`](tests/screenshots/fixtures.js)), on a phone (390x844) and a desktop (1280x800) viewport:

```bash
npm run test:screenshots:build    # once, or after dependency changes
npm run test:screenshots          # compare with tests/screenshots/{mobile,desktop}
npm run test:screenshots:update   # after a UI change: regenerate, review, commit the PNGs
```

Every change goes through a pull request with a note in [`CHANGES/`](CHANGES); CI runs the Python tests (3.12 to
3.14), lint, a security scan, JavaScript and HTML checks, and the screenshot tests.

### Demo site

[`demo/`](demo) turns the web UI into a static site for GitHub Pages: a service worker answers the API and simulates a
device (its clock moves, tracks follow each other), and keeps each visitor's changes in their browser. The collection
is [`demo/albums.txt`](demo/albums.txt), resolved on MusicBrainz (CC0 data: titles, years, track lists) into
`demo/catalog.js` by `tools/build_demo_catalog.py`; covers are shown from the Cover Art Archive, never stored in the
repo. The listener (formats, folders, tags, likes, two years of plays) is invented and seeded. `python3 demo/build.py` builds it into `_site/`; the **Demo site** workflow
publishes it after each merge that changes `static/` or `demo/`.

### Releases

The **Release** workflow (Actions, Run workflow, with a version such as `1.0.0`) tags `vX.Y.Z`, pushes
`eboudrant/wax-player:X.Y.Z` and `:latest` to Docker Hub, then creates the GitHub release (last,
so that the servers that see the release can already pull its image) with the app's signed code attached. Signing
needs a key, made once: [docs/self-update.md](docs/self-update.md#making-the-key). Each merge to `main` pushes `:main`.

### Phase 0 tools

[`tools/`](tools) holds the probes used to check a renderer before the player was written: `spike_evo.py` (discovery,
cover art, gapless queueing, events, writes `spike-report.json`) and `play_album.py` (plays a folder with gapless
chaining). They need `pip install -r requirements.txt`. The full plan is in [docs/PLAN.md](docs/PLAN.md).

## Built with

This project was vibe-coded with [Claude Code](https://claude.ai/code).

## License

[MIT](LICENSE)
