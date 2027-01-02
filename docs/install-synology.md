# Wax Player on a Synology NAS

Three steps in DSM, the NAS's own pages: about 15 minutes, once. After that, Wax Player updates and backs itself up from its own pages.

<!-- github -->
**[Read this as a web page](https://eboudrant.github.io/wax-player/install/)**: it also writes the project's file for you.
<!-- /github -->

You need an administrator's account, DSM 7.2 or later with **Container Manager** (in Package Center), and your music in a shared folder.
[Another NAS?](#another-nas)

With **Claude Code**, the skill [`install-on-synology`](../skills/install-on-synology/SKILL.md) does these steps with you.

## 1. Two folders and two permissions

In **File Station**, open the `docker` shared folder and create two folders, with your own user:

- `wax-player`, for the project's file.
- `wax-player-data`, for your likes, tags, plays and backups.

Then in **Control Panel > Shared Folder**, select your music share, **Edit**, **Permissions**. On your user's row, tick **Read/Write** or
**Read Only**, then **Save**.

Do the same for the `docker` shared folder: there it has to be **Read/Write**, as Wax Player keeps its data in it.

Tick both even if *Group Permissions* already says Read/Write, also as an administrator: Wax Player runs as your user, without its groups. It cannot change your music
in any case.

Best keep `wax-player-data` in `docker`. If it has to be in another shared folder, tick **Read/Write** on your user's row of that one.

## 2. The project

<!-- github -->
Save this as `docker-compose.yml`, with the lines marked `<--` changed to your NAS, or let
[the web page](https://eboudrant.github.io/wax-player/install/#2-the-project) write it. A folder's location: in File Station,
right-click it, **Properties**, **Location**.
<!-- /github -->
<!-- page: Fill this in and download the file. Nothing you type leaves this page. -->

```yaml
services:
  wax-player:
    image: eboudrant/wax-player:base-2026.1    # what it runs in; the updates come from the page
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
      - wax-player-code:/code                    # new versions of wax-player; Docker keeps it
volumes:
  wax-player-code:
```

In **Container Manager > Project > Create**:

1. **Project name**: `wax-player`.
2. **Path**: **Set Path**, then the `docker/wax-player` folder.
3. **Source**: *Upload docker-compose.yml*, **Browse**, and the file.
4. **Next**, **Next**, **Done**. It ends with `Exit Code: 0`, after a few minutes at most.

## 3. First start

Open `http://<nas-ip>:8780`. A short wizard asks for the music folder (`/music` is already filled in), your player, and whether to look up
album information and covers online. Albums appear while the first scan reads them.

On a phone or tablet, **Add to Home Screen** makes it an app.

There is no login: never open port 8780 to the internet. [Away from home](../README.md#away-from-home) says what to use instead.

## 4. Updating

Wax Player says when a new version is out: press **Update**, there or in **Settings > Updates**. If the new version does not start, the one
before comes back by itself. **Install new versions at night**, in the same place, does it for you.

About once a year, Settings > Updates says that a version needs a new **Base**, the image Wax Player runs in. In **Container Manager >
Project**, open `wax-player`:

1. **Stop**.
2. **YAML Configurations**: after `eboudrant/wax-player:`, write the name Settings > Updates gives, such as `base-2027.1`.
3. **Save**, *Build and start the project*, **OK**.

If it says instead that the Base is more than a year old, write the number of the latest release there, such as `26.7.0`.

Never use **Clean** or **Delete** for this. Your data is in `wax-player-data`, and backed up every day (Settings > Backup).

## If something goes wrong

<details>
<summary>What you see, and what to do</summary>

| What you see | What to do |
|---|---|
| Something else goes wrong | Settings > Updates > Server log > **Save the log**: what the server did in the last 7 days, as a text file |
| No player shows up | The player and the NAS must be on the same network, not a guest one. If the NAS's firewall is on (Control Panel > Security), allow TCP `8780` and UDP `1900` from your local network |
| A Cambridge player still does not | Add `- RENDERER_HOSTS=192.168.1.50`, with its address, to the file's `environment` list |
| No albums, or `cannot read the music folder` in the log | Your user has no permission of its own on the music share (step 1). Tick it, then Settings > Folders and scans > Rescan now. Or the location before `:/music` is wrong |
| Some albums are missing | Wax Player reads FLAC, MP3, WAV, AIFF and AAC (.m4a). Settings > Folders and scans says how many other music files were left out |
| `may not write in its data folder`, or `Permission denied: '/data/art'` | See [Wax Player may not write in its data folder](#wax-player-may-not-write-in-its-data-folder), below |
| `Top-level object must be a mapping` | DSM saved an empty file: paste the text again in YAML Configurations, add a space at its end, and save |
| `manifest ... not found` | The name after `wax-player:` is misspelled |
| Port 8780 is already in use | Set `HTTP_PORT=8790` in the file, and open that one |
| The daily backup runs at the wrong hour | `TZ` in the file is misspelled |

### Wax Player may not write in its data folder

Your user needs a permission of its own there. Being an administrator is not enough: Wax Player runs as your user, without its groups.

1. **Control Panel > Shared Folder**: select the shared folder that holds `wax-player-data`, **Edit**, **Permissions**. On your user's row, tick **Read/Write**, then **Save**.
2. If that is not enough: in **File Station**, right-click `wax-player-data`, **Properties > Permission**, **Create**. Choose your own user, not *Everyone*, tick all of *Read* and *Write*, and save.
   Tick *Apply to this folder, sub-folders and files*, and save again.

Wax Player looks again every 30 seconds and starts by itself. Do not delete the folder: your data is in it.

If the log says *user 999*, find your user's numbers with `id <user>` over SSH, and add them to the file's `environment` list as `- PUID=` and `- PGID=` (often 1026 and 100).

To change the file: open the project, **Stop**, **YAML Configurations**, **Save**, *Build and start the project*. Paste text there rather than
typing it: the editor adds spaces, and they matter. The log is in Container Manager > Container > wax-player > Log.

</details>

## Another NAS

<details>
<summary>QNAP, Unraid, TrueNAS, a Raspberry Pi</summary>

The same file works anywhere Docker runs with host networking. The paths change, and `PUID` and `PGID` in the `environment` list say which user
Wax Player runs as.

**Nobody is known to have tried these yet**, so a path or a number may be wrong. If you do,
[tell how it went](https://github.com/eboudrant/wax-player/issues/new/choose), also when all was well.

- **QNAP** (Container Station > Applications > Create, paste the file): `/share/Music:/music:ro` and
  `/share/Container/wax-player-data:/data`. Usually `PUID=1000`, `PGID=100`; `id <user>` over SSH says it.
- **Unraid** (Docker > Add Container, or the Compose Manager plugin): `/mnt/user/music:/music:ro`,
  `/mnt/user/appdata/wax-player:/data`, network type **Host**, `PUID=99`, `PGID=100`.
- **TrueNAS SCALE** (Apps > Discover Apps > Custom App, or a compose file): host network on, your dataset paths, and the ids of the user that
  owns them (`568:568` is the `apps` user).
- **A Raspberry Pi or a Linux machine**: [Docker, in the install guide](install.md#docker-linux-nas).

</details>
