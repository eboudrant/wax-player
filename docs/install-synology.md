# wax-player on a Synology NAS

wax-player runs on the NAS, reads your music share without ever changing it, and plays on the UPnP / DLNA players of your network:
streamers, amplifiers, AV receivers. You use it from a browser on a phone, a tablet or a computer.

About 15 minutes in DSM, the NAS's own pages. No terminal, no SSH.

<!-- github -->
**[The same guide as a web page](https://eboudrant.github.io/wax-player/install/)** also writes the project's file for you.
<!-- /github -->

With **Claude Code**, the skill [`install-on-synology`](../skills/install-on-synology/SKILL.md) does these steps with you in a
browser: you sign in, and it shows you every setting before it creates anything.

Another NAS: see [the end of this page](#other-nas).

## What you need

- A Synology NAS with DSM 7.2 or later that offers **Container Manager** in Package Center. Install it if it is not there.
- An administrator's account on it.
- Your music in a shared folder, for example `music`: FLAC, MP3, WAV or AIFF.
- A network player on the same network as the NAS.

## 1. Two folders and a permission

In **File Station**, open the `docker` shared folder (Container Manager made it) and create two folders, **with your own user**:

- `wax-player`, for the project: one small file.
- `wax-player-data`, for wax-player's own data: your likes, tags and plays, the covers, the backups.

They are two because deleting a project in Container Manager deletes its data too. Yours is then not in it.

wax-player runs as the user who made `wax-player-data`, and that user needs **a permission of its own** on the music. In
**Control Panel > Shared Folder**, select your music share, **Edit**, **Permissions**. On your user's row, tick **Read/Write** (or
Read Only), then **Save**.

![The Permissions tab of the music share: on your user's row, Read/Write is ticked](synology/permission.png)

"Read/Write" in the *Group Permissions* column is not enough: an administrator gets in through the group, and wax-player runs
without it. It cannot change your files in any case, as the music is connected read-only.

## 2. The project

<!-- github -->
First the project's file, `docker-compose.yml`. Change the lines marked `<--` to your NAS, or let
[the web page](https://eboudrant.github.io/wax-player/install/#2-the-project) write it:
<!-- /github -->
<!-- page: First the project's file, for your NAS. Nothing you type here leaves this page: -->

```yaml
services:
  wax-player:
    image: eboudrant/wax-player:0.9.3    # the version: an update changes this number
    container_name: wax-player
    network_mode: host
    restart: unless-stopped
    environment:
      - TZ=America/New_York                      # <-- your time zone
      - MUSIC_DIR_DISPLAY=/volume1/music         # <-- your music folder's location
      - HTTP_PORT=8780
    volumes:
      - /volume1/music:/music:ro                 # <-- your music folder's location, then :/music:ro
      - /volume1/docker/wax-player-data:/data    # <-- the data folder's location, then :/data
```

A folder's location: in File Station, right-click it, **Properties**, **Location**. Close that window with Cancel. `:ro` means
read-only.

Then in **Container Manager > Project > Create**:

1. **Project name**: `wax-player`.
2. **Path**: **Set Path**, then the `docker/wax-player` folder.
3. **Source**: *Upload docker-compose.yml*, **Browse**, and the file.
4. **Next**, **Next** again (no web portal), **Done**. A window shows the download and the start, for a minute or a few. It ends with
   `Exit Code: 0`.

![The Create Project window: project name, path, and the uploaded file](synology/create-project.png)

Without a file to upload: *Create docker-compose.yml* opens an editor. **Paste** the text there, as typing in it adds spaces, and
spaces matter in this file.

`network_mode: host` matters: without it, wax-player cannot find your players or follow them.

Over SSH instead of the UI: put that file in `/volume1/docker/wax-player/docker-compose.yml`, then
`cd /volume1/docker/wax-player && sudo docker compose up -d`.

## 3. First start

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
- A NAS with a VPN connection: wax-player before 0.9.2 searched the VPN instead of your home network.
- Some players do not answer discovery: add their address with `RENDERER_HOSTS=192.168.1.50` in the
  `environment` list, then rebuild the project.
- The log: Container Manager > Container > wax-player > Log.

## 4. Updating

Your data is backed up by itself before a new version opens it for the first time (Settings > Backup, "before a new
version"; the last 5 are kept). To undo an update, go back to the old version and restore that backup.

The file names the version, so nothing changes until you change that number. The versions and what is new in each:
[the releases](https://github.com/eboudrant/wax-player/releases).

In **Container Manager > Project**, open `wax-player`:

1. **Stop**. The file can only be changed while the project is stopped.
2. **YAML Configurations**: change the number after `eboudrant/wax-player:`.
3. **Save**, *Build and start the project*, **OK**.

![The project's page: the Stop button, and the YAML Configurations tab](synology/update.png)

If it says `manifest ... not found`, look at the number again: correct it, add a space at the end of the text, and save once more.

Over SSH: change the number in the file in `/volume1/docker/wax-player` (`docker-compose.yml`, or `compose.yaml` when it was
written in DSM's editor), then
`cd /volume1/docker/wax-player && sudo docker compose up -d`.

Do not use **Clean** or **Delete** to update: they remove containers and images, and Delete the project's data.

Settings > Updates shows the version that runs and the latest one. When a new version is out, wax-player says so: once a
day it asks GitHub which version is the latest, and nothing else is sent. Settings > Updates turns that off; offline mode never
asks.

Your data is in the data folder, not in the container: updating never loses it.

### Updating from wax-player's page (optional)

With a small task in DSM, set up once, Settings > Updates gets an **Update** button, and the NAS does the steps above by itself.
wax-player gets no access to Docker: it can only ask for the latest release. A script that wax-player cannot see or change
checks that request and does the rest, and goes back to the old version by itself if the new one does not start within 10
minutes.

1. Download `wax-update.sh` from [the latest release](https://github.com/eboudrant/wax-player/releases/latest) (under
   **Assets**). In **File Station**, upload it to `docker/wax-player`, next to the project's file. Not into `wax-player-data`:
   wax-player can write there.
2. **Control Panel > Task Scheduler > Create > Scheduled Task > User-defined script**:
   - **General**: Task `wax-player update`, User **root**.
   - **Schedule**: Run on the following days, **Daily**. First run time `00:00`, Frequency **every 5 minutes**, Last run time
     `23:55`.
   - **Task Settings**: in *Run command*, the script's place (the `docker` folder's location, then `/wax-player/wax-update.sh`):

     ```bash
     bash /volume1/docker/wax-player/wax-update.sh
     ```

   - **OK**. DSM asks you to confirm a task that runs as root: it runs only this script, which you just put there.
3. Select the task, **Run**. Within a minute, Settings > Updates says "Update task on the NAS: seen just now".

From then on, a new version's notice and Settings > Updates offer **Update** (from your home network only). After you confirm,
the NAS takes the request within 5 minutes, downloads the new version while the music goes on, changes the number in the
project's file, and restarts wax-player: the music stops for about a minute. The page comes back by itself and says how it went.
The script keeps a log next to itself (`wax-update.log`) and the file as it was (`docker-compose.yml.before-<version>`).

To stop updates from the page, disable or delete the task. When a release changes the script, its notes say so, and Settings >
Updates too: download it again the same way.

## 5. Backups

wax-player backs up its own data every day (Settings > Backup): your likes, tags, plays, listening history, chosen
covers, settings and queues, a few MB, the last 30 kept. Your music files are not in it: they are on your shares,
which Hyper Backup or Snapshot Replication already protect.

- Backups go to `docker/wax-player-data/backups`. To put them on another share or disk, make a folder there, and add its
  volume and `BACKUP_DIR` to the project's file (both are in the repository's compose file, to uncomment).
- **Hyper Backup** can take that folder to another disk, a USB drive or a cloud.
- Google Drive is also offered, in Settings > Backup (the README has the steps).
- **Restore** from Settings > Backup. A restore keeps a copy of your current data first.

## 6. Using it away from home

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
| `Top-level object must be a mapping` when the project starts | DSM saved an empty file. Open the project, YAML Configurations, paste the text, add a space at its end, Save, *Build and start the project* |
| `cannot read the music folder` in the log, or no albums after the scan | The user who made `wax-player-data` has no permission of its own on the music share, only its group's: tick Read Only or Read/Write on its row (step 1). It works at once, then Settings > Library > Rescan now. Or the `/music` volume has the wrong path |
| `unable to open database file` | wax-player cannot write `wax-player-data`: make that folder again with your own user, or check its permissions (File Station > Properties > Permission) |
| To run as another user | `PUID` and `PGID` in the project's file, with the numbers `id <user>` gives over SSH |
| The daily backup runs at the wrong hour | `TZ` is missing or misspelled: the log's times show which time zone is used |
| Port 8780 already in use | Another package uses it: set `HTTP_PORT=8790` (any free port) and open that one |

## Other NAS

The same compose file works anywhere Docker runs with host networking; only the paths and ids change.

- **QNAP** (Container Station > Applications > Create, paste the file): shares are under `/share/` (for example
  `/share/Music:/music:ro` and `/share/Container/wax-player-data:/data`). The admin user is usually `PUID=1000`,
  `PGID=100`; check with `id <user>` over SSH.
- **Unraid** (Docker > Add Container, or the Compose Manager plugin): `/mnt/user/music:/music:ro`,
  `/mnt/user/appdata/wax-player:/data`, network type **Host**, `PUID=99`, `PGID=100` (Unraid's `nobody:users`).
- **TrueNAS SCALE** (Apps > Discover Apps > Custom App, or a compose file): host network on, your dataset paths, and
  the ids of the user that owns them (`568:568` is the `apps` user).
- **A Raspberry Pi or a Linux box**: the README's Docker options, with `PUID=$(id -u)` and `PGID=$(id -g)`.
