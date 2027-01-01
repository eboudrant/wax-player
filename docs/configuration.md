# Configuration

The wizard and Settings cover the usual choices. For the rest, set environment variables, or write them in `data/.env`.

What the start command says wins over `data/.env`: `--port`, `--music`, `--data`, `--offline`, and variables. In Docker, change the container's variables:
`HTTP_PORT`, `MUSIC_DIR` and `TZ` are always set there, and `PUID` and `PGID` are read earlier, so `data/.env` cannot change them. `DATA_DIR` never works in
that file, as the file is in that folder.

| Variable | Default | Purpose |
|---|---|---|
| `PUID` / `PGID` | the owner of `/data` | Docker: the user and group the server runs as (`999` when root owns the folder) |
| `TZ` | `UTC` | Docker: your time zone (`Europe/Paris`), for the daily backup and the History |
| `MUSIC_DIR` | `/music` | Music folder to scan (more can be added in Settings) |
| `MUSIC_DIR_DISPLAY` | `MUSIC_DIR` | How folders are shown (in Docker: the host path, e.g. `/volume1/music`) |
| `DATA_DIR` | `./data` | The library cache, your own data, covers (see [Data storage](#data-storage)) |
| `BACKUP_DIR` | `DATA_DIR/backups` | Where backups go (Settings > Backup can choose another folder) |
| `HTTP_PORT` | `8780` | Web page, API and music for the players |
| `SCAN_INTERVAL_MIN` | `60` | Full rescan every so many minutes (0: at the start and on demand only) |
| `SCAN_CHECK_MIN` | `5` | Look for new music by the folders' dates (0: off, to let a NAS's disks sleep; also in Settings > Folders and scans) |
| `SCAN_WORKERS` | `8` | Files read at the same time |
| `METADATA_ONLINE` | `1` | Look up album information and missing covers online. `0` (as `--offline`): none of that, no check for new versions, no **Update** button, no podcasts, and no cover from the internet for what a device plays from a radio or another app. Backups to Google Drive and Wax Everywhere have their own switches |
| `METADATA_LANG` | `en` | Wikipedia's language for the album stories (English as the fallback) |
| `WAVEFORM` | `1` | The waveform seek bar (cached in `data/waveform`, up to `WAVEFORM_CACHE_MB`, default 100). `0`: also none for episodes of podcasts, which are downloaded once more for it, and no meters for them. A new episode of a podcast that somebody here listened to in the last 40 days is downloaded for it before anybody plays it, while nothing plays: 1 GB a day at most, 10 GB in 30 days |
| `METERS_CACHE_MB` | `100` | Room for the VU meters' levels in `data/meters` |
| `DLNA_TIME_SEEK` | `1` | Offer seeking by time (DLNA `OP=11`); `0` offers byte seeking only |
| `DEBUG_MEDIA` | | `1` logs every request a player makes for music: to see how it seeks |
| `DEBUG_MCP` | | `1` lets an AI agent with a key look inside the server, never from the internet, to [find a fault](debug-mcp.md). It can change nothing. `update`: with another key it can also install the latest version |
| `UPDATE_CHECK` | `1` | `0`: never ask GitHub for new versions |
| `RENDERER_FILTER` | | List only the players whose maker, model or name contains this; empty lists every one |
| `RENDERER_HOSTS` | | Addresses of Cambridge StreamMagic players to ask directly, comma separated. Other players have to answer discovery |
| `BONJOUR` | `1` | Say on the local network where this server is, for clients on it to list it. `0`: say nothing |
| `ALLOWED_HOSTS` | | Names of your own that open Wax Player over plain http, comma separated (`music.example.com`). See [Away from home](../README.md#away-from-home) |
| `OUTSIDE` | | `0`: Settings > Wax Everywhere can never be turned on. Leave it out otherwise |
| `OUTSIDE_PORT` | `8782` | The port of Wax Everywhere, where everybody signs in |
| `PUBLIC_HOST` | auto | The address players fetch music and covers from (default: this machine's address on the network) |
| `FFPROBE` / `FFMPEG` | on the `PATH` | Where ffmpeg's tools are |

## Names, addresses and port 8780

Port 8780 has no login: never open it to the internet ([Away from home](../README.md#away-from-home)).

Should somebody reach port 8780 from outside all the same, they can see your library and play. Wax Player then refuses only to change the music folders,
remove files, list, change or restore backups, install updates, and change the size of the history or a device's highest volume, and only when it can tell
where they come from. Once the second port has been used, it refuses them altogether, again when it can tell.

A name of your own works at home over https. Over plain http, use the IP address or a local name (`nas.local`), or set `ALLOWED_HOSTS`.
Once Settings > Wax Everywhere has been turned on, a name of your own has to be in `ALLOWED_HOSTS` over https too.

## Data storage

Everything Wax Player keeps is in one folder. Your music is not in it.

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
├── episode-meters/    # sound levels of episodes, 50 MB at most
└── meters/            # VU meter levels
```
