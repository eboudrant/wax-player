# wax-player on a Synology NAS

A step-by-step install with Container Manager (DSM 7.2 and later), then updating, backups and remote access.
About 15 minutes. Other NAS brands: see [the end of this page](#other-nas).

wax-player runs in a container on the NAS, reads your music share (read-only), and plays on the UPnP / DLNA
players of your network (streamers, amplifiers, AV receivers). You use it from a browser on any phone, tablet or
computer.

## What you need

- A Synology NAS that offers **Container Manager** (Package Center). Intel / AMD and ARM64 models both work.
- Your music on a shared folder, for example `music`. FLAC, MP3, WAV and AIFF.
- A network player on the same network as the NAS.

## 1. Folders

In **File Station**:

1. In the `docker` shared folder (Container Manager made it), create a folder `wax-player`. wax-player keeps its
   data there: the library cache, your likes, tags and plays, cover art and backups.
2. Optional: a folder for backups on another share or disk, for example `backup/wax-player`. Hyper Backup or Cloud
   Sync can then copy it anywhere. Without it, backups go to `docker/wax-player/backups`.

## 2. Your user's ids (PUID, PGID)

wax-player runs as a user of your NAS, so it can write its data folder and read your music. You need that user's
numeric ids:

1. **Control Panel > Terminal & SNMP**: tick **Enable SSH service** (you can turn it off again after this step).
2. From a computer: `ssh <your user>@<nas-ip>`, then:

   ```bash
   id <your user>
   ```

   It prints something like `uid=1026(<your user>) gid=100(users) ...`: here PUID is `1026` and PGID is `100`.

That user must be able to read the music share (Control Panel > Shared Folder > the share > Edit > Permissions).
Your own user usually can.

## 3. The project

In **Container Manager > Project > Create**:

1. **Project name**: `wax-player`. **Path**: the `docker/wax-player` folder from step 1.
2. **Source**: *Create docker-compose.yml*, and paste this, changing the lines marked `<--`:

   ```yaml
   services:
     wax-player:
       image: eboudrant/wax-player:0.9.0    # the version: an update changes this number
       container_name: wax-player
       network_mode: host
       restart: unless-stopped
       environment:
         - PUID=1026                           # <-- from step 2
         - PGID=100                            # <-- from step 2
         - TZ=America/New_York                 # <-- your time zone
         - HTTP_PORT=8780
         - MUSIC_DIR_DISPLAY=/volume1/music    # <-- how album folders are shown (the host path of /music)
         # - BACKUP_DIR=/backups               # with the backup volume below
       volumes:
         - /volume1/music:/music:ro            # <-- your music share
         - /volume1/docker/wax-player:/data    # <-- the folder from step 1
         # - /volume1/backup/wax-player:/backups   # <-- optional, from step 1
   ```

   This is the repository's [`docker-compose.synology.yml`](../docker-compose.synology.yml). `TZ` is a name from
   the [tz database](https://en.wikipedia.org/wiki/List_of_tz_database_time_zones) (`Europe/Paris`,
   `Asia/Tokyo`...). If your music is on another volume, the paths start with `/volume2` and so on.
3. **Next** (no web portal needed), **Done**. Container Manager downloads the image and starts it.

`network_mode: host` matters: without it, wax-player cannot find your players or follow them.

Over SSH instead of the UI: put that file in `/volume1/docker/wax-player/docker-compose.yml`, then
`cd /volume1/docker/wax-player && sudo docker compose up -d`.

## 4. First start

Open `http://<nas-ip>:8780` in a browser. A short wizard asks:

- the **music folder**: `/music` (the share mounted above) is already filled in;
- the **player**: wax-player lists the players it finds;
- whether to look up **album info and covers online** (MusicBrainz, Wikipedia; album titles and artists are sent).

The first scan reads every file once; a large library takes a while, and albums appear as they are read. New music
added later is found within minutes (Settings > Library).

On a phone or tablet, **Add to Home Screen** makes wax-player an app of its own, in full screen.

### If no player shows up

- The player and the NAS must be on the same network (no guest network, no VLAN between them).
- **Control Panel > Security > Firewall**: if the firewall is on, allow TCP `8780` (the players fetch the music from
  wax-player on that port) and UDP `1900` (discovery) from your local network.
- Some players do not answer discovery: add their address with `RENDERER_HOSTS=192.168.1.50` in the
  `environment` list, then rebuild the project.
- The log: Container Manager > Container > wax-player > Log.

## 5. Updating

Your data is backed up by itself before a new version opens it for the first time (Settings > Backup, "before a new
version"; the last 5 are kept). To undo an update, go back to the old version and restore that backup.

The file names the version (`eboudrant/wax-player:0.9.0`), so nothing changes until you change that number. The versions
and what is new in each: [the releases](https://github.com/eboudrant/wax-player/releases).

- In Container Manager: **Project > wax-player**, stop it, change the number in its YAML configuration, and build it again.
- Over SSH: change the number in `/volume1/docker/wax-player/docker-compose.yml`, then
  `cd /volume1/docker/wax-player && sudo docker compose up -d`.

Settings shows the version that runs, at the bottom.

Your data is in the data folder, not in the container: updating never loses it.

## 6. Backups

wax-player backs up its own data every day (Settings > Backup): your likes, tags, plays, listening history, chosen
covers, settings and queues, a few MB, the last 30 kept. Your music files are not in it: they are on your shares,
which Hyper Backup or Snapshot Replication already protect.

- Backups go to `docker/wax-player/backups`, or to the backup share of step 1 (with `BACKUP_DIR` and its volume).
- **Hyper Backup** can take that folder to another disk, a USB drive or a cloud.
- Google Drive is also offered, in Settings > Backup (the README has the steps).
- **Restore** from Settings > Backup. A restore keeps a copy of your current data first.

## 7. Using it away from home

wax-player has **no login**: never forward port 8780 on your router to the internet.

To use it from outside, put a door with a login in front of it:

- **Cloudflare Tunnel** with Cloudflare Access (an email code or your Google account), for example
  `player.example.com -> http://<nas-ip>:8780`. wax-player sees that a request came through the tunnel and keeps a
  few things for your home network only: removing files, restoring backups, connecting Google Drive.
- **Tailscale** (a Synology package): your phone joins your home network privately, and you use
  `http://<nas-ip>:8780` as at home.
- DSM's **reverse proxy** (Control Panel > Login Portal > Advanced) gives it an https address, but no login of its
  own: use it on your local network only, or behind a VPN.

The players themselves always use the local address; only your browser goes through the door.

## Troubleshooting

| What you see | What to do |
|---|---|
| `could not change the owner of /data` in the log | The data folder is on a share that refuses `chown`: give it to your PUID user in File Station (Properties > Permission) |
| `unable to open database file` | The data folder is not writable by PUID:PGID: check the ids (step 2) and the folder's permissions |
| No albums after the scan | The music share is not readable by PUID: check the share's permissions; or the `/music` volume points to the wrong path |
| The daily backup runs at the wrong hour | `TZ` is missing or misspelled: the log's times show which time zone is used |
| Port 8780 already in use | Another package uses it: set `HTTP_PORT=8790` (any free port) and open that one |

## Other NAS

The same compose file works anywhere Docker runs with host networking; only the paths and ids change.

- **QNAP** (Container Station > Applications > Create, paste the file): shares are under `/share/` (for example
  `/share/Music:/music:ro` and `/share/Container/wax-player:/data`). The admin user is usually `PUID=1000`,
  `PGID=100`; check with `id <user>` over SSH.
- **Unraid** (Docker > Add Container, or the Compose Manager plugin): `/mnt/user/music:/music:ro`,
  `/mnt/user/appdata/wax-player:/data`, network type **Host**, `PUID=99`, `PGID=100` (Unraid's `nobody:users`).
- **TrueNAS SCALE** (Apps > Discover Apps > Custom App, or a compose file): host network on, your dataset paths, and
  the ids of the user that owns them (`568:568` is the `apps` user).
- **A Raspberry Pi or a Linux box**: the README's Docker options, with `PUID=$(id -u)` and `PGID=$(id -g)`.
