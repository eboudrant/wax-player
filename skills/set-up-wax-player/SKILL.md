---
name: set-up-wax-player
description: Set up and look after a Wax Player server that is already installed (the self-hosted music server for your own FLAC, MP3, WAV and AIFF files). Use when the user wants to add or change a music folder, make their player show up, choose where backups go, change a setting or an environment variable, move the port, or get ready to listen away from home. To install, upgrade or remove Wax Player, use install-wax-player, or install-on-synology on a Synology.
---

# Set up a Wax Player that is installed

Wax Player (https://github.com/eboudrant/wax-player) is a music server at the user's home. It has its own web page on port 8780. Most settings
are in that page, under Settings; the rest are environment variables. Change one thing, check it, then go on.

The guides are for people, and this skill does not repeat them. Read the one for the task first. They are in `docs/` of the repository, or at
`https://raw.githubusercontent.com/eboudrant/wax-player/main/docs/<file>`.

| Task | Guide |
|---|---|
| Every variable, and what is in the data folder | `configuration.md` |
| Players | `players.md` |
| Backups and updates | `updates-and-backups.md`, `google-drive.md` |
| Day to day | `using.md` |
| Away from home | `listen-from-outside.md` |

## Rules

- **Say what you will change, and wait for a yes**, before you write a file, restart Wax Player, or touch a firewall. A restart stops the music: ask
  whether something is playing.
- **The user types secrets, never you**: the admin PIN, passwords, a Google client secret, a Discogs token. Do not ask for them in the conversation.
  Do not open `admin.json`, `google-drive.json`, `google-signin.json`, `signed-in.json`, `devices.json` or `discogs.json` in the data folder.
- **Never open port 8780 to the internet**, by a router, a proxy or a tunnel. It has no login.
- **Leave the music files alone**, and keep the music mounted read-only (`:ro`) unless the user asks to remove duplicate copies.
- **Do not start music or change a volume.** The user presses Play.
- **Never delete the data folder.** The user's likes, playlists and history are in it.
- Prefer the page. Tell the user where to press; do not write to Wax Player's API or its databases.

## 1. Look first

Ask for the address of the server, then:

```bash
curl -s http://<host-ip>:8780/api/status    # version, albums, tracks, and the scan
```

Find out how it runs, since a variable is changed in a different place:

| It runs | A variable goes | Then |
|---|---|---|
| With Docker Compose, or as a Synology project | in the file, under `environment` | `docker compose up -d` in that folder; on a Synology see `install-on-synology` |
| With `docker run` | `-e NAME=value` in the command | remove the container and run the whole command again, with the same volumes (`docker inspect wax-player` shows them) |
| From the source | `data/.env`, a line `NAME=value` | stop it and start it again |

`data/.env` works in Docker too, but a variable of the container counts over it. Keep a copy of a file before you change it.

## 2. Common tasks

**Another music folder.** From the source: Settings > Folders and scans > Add a folder. In Docker, the container has to see it first: add a line under `volumes`, such as
`- /volume1/more-music:/more-music:ro`, restart, then add `/more-music` in Settings.

**No albums, or some are missing.** Settings > Folders and scans says how many files were left out. Only FLAC, MP3, WAV and AIFF are read. The log
says `cannot read the music folder` when the user that Wax Player runs as has no permission.

**The player does not show up.** In this order: the same network, not a guest one; host networking in Docker; TCP 8780 and UDP 1900 allowed from the
home network by the machine's firewall; on a Mac, Local Network allowed for the program that started Wax Player. `RENDERER_HOSTS` helps Cambridge Audio
StreamMagic players only.

**The player shows up and does not play.** It cannot reach Wax Player. Set `PUBLIC_HOST` to the machine's address on the home network, above all with a VPN
or several networks.

**Backups elsewhere.** They are made every day, in `data/backups`. Another disk is safer. From the source: Settings > Backup. In Docker, add a line under
`volumes`, such as `- /volume1/backup/wax-player:/backups`, and `BACKUP_DIR=/backups`. Then ask the user to press **Back up now**, and see the new file there.

**Another port.** `HTTP_PORT`, and a new bookmark for everybody at home.

**Nothing sent online.** `METADATA_ONLINE=0` ends the look-ups, the check for new versions and the **Update** button. Say so before.

## 3. Away from home

Ask who will listen. **Only the user:** suggest Tailscale or a VPN, with nothing open. **Others too, or any browser:** Wax Everywhere, on a second port with a
Google sign-in. It is new and tried in one way so far, so say that, and follow the guide in its order:

1. Check first that nothing leads from the internet to port 8780. If something does, stop and tell the user.
2. You may help with the proxy or the tunnel, to the port of Wax Everywhere **only**, after a yes for the exact rule.
3. The user does the rest: the admin PIN, the Google client, the list of people, and the switch **Open to the outside**.
4. Do the guide's check with a phone, its Wi-Fi off. It is not finished before that, whatever Wax Player's own check says.

## 4. When you are done

Look at `/api/status` again. Tell the user what you changed, in which file, and how to undo it. If a guide was wrong, suggest an issue at
https://github.com/eboudrant/wax-player/issues, without names or addresses.
