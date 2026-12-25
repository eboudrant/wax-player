# Moving wax-player to the NAS, and updating it afterwards

> **Done, kept for its history.** wax-player runs on the NAS since 0.10 (its first update from the page was on 2026-12-19). Since
> then, the project's file names the image by its Base (`eboudrant/wax-player:base-2026.1`) rather than a version number, and updates come
> from Settings > Updates ([self-update.md](../self-update.md)). Today's steps are in [install-synology.md](../install-synology.md).

Status: OK from the owner on 2026-12-16. Changes A and B are in 0.9.0. The install waits for **0.9.1**: 0.9.0 can empty its list of
music files when the music folder vanishes for a moment (fixed the same day), and 0.9.1 needs no user numbers. It will be done
with the `install-on-synology` skill, to try it.

## In short

- The NAS runs a **released version, pinned by number** (`0.9.2`). It changes only when you press Update, or change that number.
- The development computer keeps following `main`, with its own data, on another port.
- The music is mounted **read-only**, and the current server is **stopped, not removed**, until you trust the NAS.
- Going back takes a minute at every step.

Three small things must be done in wax-player first (part 1). The main one: **the image a NAS would install today is too
old**. `latest` is still 0.8.0, which has neither PUID/PGID nor backups.

```
 development computer                 GitHub                       NAS
 branch -> pull request  ----->  main  (image "main")
                                   |
                                   |  Release, by hand, when you are happy with main
                                   v
                                 0.9.2 (image "0.9.2")  ----->  one line changed in the project
```

## 1. Before installing: three changes in wax-player

| | Change | Why |
|---|---|---|
| A | Likes, plays, tags and covers follow an album whose name has accents | macOS and Linux can store `é` in two different ways. wax-player finds your data by file path, so those albums could lose theirs in the move. See the rehearsal below. |
| B | A backup by itself before the first start of a new version, and the image tested before a release | An update can then always be undone, even when you forgot to back up. Today the release workflow publishes `latest` without running the NAS test that `main` goes through. |
| C | Release 0.9.0, after a code review of everything since 0.8.0 | The first version made for a NAS. The install guide gets the pinned number. |

## 2. Try it on the NAS, with nothing at stake

The current server stays as it is and keeps playing. The steps in detail are in
[install-synology.md](../install-synology.md); this is the order.

1. Finish the **DSM update first** (7.2.2-72806 Update 11), and let the NAS run normally for a day: one change at a time. Then
   install **Container Manager** from Package Center if it is not there (it needs DSM 7.2 or later).
2. Create two folders with your own user: `docker/wax-player` and `docker/wax-player-data`. wax-player runs as their owner.
3. Container Manager > Project > Create, with this file. Change the lines marked `<--`:

   ```yaml
   services:
     wax-player:
       image: eboudrant/wax-player:base-2026.1     # what it runs in
       container_name: wax-player
       network_mode: host
       restart: unless-stopped
       environment:
         - TZ=America/New_York               # <--
         - HTTP_PORT=8780
         - MUSIC_DIR_DISPLAY=/volume1/music  # <--
       volumes:
         - /volume1/music:/music:ro          # <-- read-only: wax-player cannot change a music file
         - /volume1/docker/wax-player-data:/data  # <--
         - wax-player-code:/code             # new versions, from Settings > Updates
   volumes:
     wax-player-code:
   ```

4. Open `http://<nas-ip>:8780`, finish the short wizard, and let the first scan end.
5. Play an album with **This browser** as the player.

**Do not choose the streamer on the NAS yet.** Two wax-players on the same port, set to the same streamer, can take each
other's music for their own and both try to control it.

**Check before going on:** the number of albums is about the same as today, covers show, an album plays to its end.

**To undo:** stop the project. To remove it, delete it and the two folders. Nothing else was touched.

## 3. The switch

1. On the current server: stop the music, then Settings > Backup > **Back up now**.
2. Stop the current server, and keep it from starting at the next login: two servers would then control the streamer.
   Its folder and data stay where they are.

   ```bash
   launchctl disable gui/$(id -u)/com.waxplayer.server && launchctl bootout gui/$(id -u)/com.waxplayer.server
   ```

3. Copy the newest `wax-player-backup-….zip` into `docker/wax-player-data/backups` on the NAS (File Station).
4. On the NAS: Settings > Backup > choose that file > **Restore**. wax-player restarts with your likes, tags, plays,
   history, chosen covers, theme, meter and volume settings, and queues.
5. Choose the streamer and play an album.

Then, once:

- **Reconnect Discogs and Google Drive** in Settings if you use them. Their keys are never put in a backup.
- **Settings > Library > look for new music**: the restored value is the old server's. Checking often can keep the NAS
  disks awake; every 60 minutes, or off, lets them sleep more.
- Change the bookmark and the Home Screen app to the NAS address.

**Check:** the streamer plays an album without gaps, the volume limit is right, History shows your old listens, and the
next morning Settings > Backup shows a backup of the night.

**To go back:** stop the project on the NAS, then start the old server:

```bash
launchctl enable gui/$(id -u)/com.waxplayer.server && launchctl bootstrap gui/$(id -u) ~/Library/LaunchAgents/com.waxplayer.server.plist
```

It has everything up to the switch. To keep what you played since, restore a NAS backup on it.

Give it one or two weeks before calling it final.

## 4. Afterwards: stable on the NAS, development on the computer

| | NAS (stable) | Development computer |
|---|---|---|
| Runs | a release, `0.9.2` | the code being worked on, natively |
| Port | 8780 | **8790** |
| Data | the real data | a copy, in a folder of its own |
| Plays on | the streamer | the browser; the streamer only for a test |
| Changes when | you change one line | all the time |

- The old background server on the computer stays off (it was disabled at the switch). Its data can be deleted once you
  no longer need a way back.
- Development starts without any streamer (`RENDERER_FILTER=none`), so a test cannot interrupt the music.
- For a test on the real streamer: pause the NAS's music, start the development server with the streamer allowed, and
  stop it when done. The other port is what lets each server see that the music is not its own.

### An update, each time

1. **Develop** as today: branch, pull request, checks, merge. Nothing reaches the NAS.
2. **Use `main`** on the computer for a few days.
3. **Release** when it is good: GitHub > Actions > Release, with the next number and its kind: `normal`, `urgent` (a fix that should not
   wait) or `manual` (a large change: always a click, [auto-update.md](../auto-update.md)).
4. **Read the release notes** (wax-player's notice links to them), then press **Update** in Settings > Updates on the NAS. It goes back by
   itself if the new version does not start ([self-update.md](../self-update.md)). When the page says that the version needs a new Base (the image):
   Container Manager > Project > wax-player, **Stop**, YAML Configurations, write the new name, Save, "Build and start the project".
5. **Check** the version in Settings > Updates, and play a track.

You do not have to back up by hand: the first start of a new version backs your data up before it opens it.

**To undo an update:** **Go back** in Settings > Updates, or the number of the old version in the project's file (`eboudrant/wax-player:26.3.0`). If the data itself looks wrong, also restore the backup marked
"before a new version" (Settings > Backup).

Numbers ([version-names.md](../version-names.md)): after app-2026.1.1, fixes only are **app-2026.1.2** (typed `26.1.2`), anything new is **app-2026.2** (`26.2.0`), and
the first with something new in another year is **2027.1** (`27.1.0`). A large change is never a fix. The session that prepares the release
proposes the number and the kind, and the release stops at any other number. There is no hurry to take every release.

### What is left out on purpose

- **Automatic updates** (Watchtower, or the `latest` or `main` tags on the NAS): an update could arrive in the middle of an
  album, or bring a bug nobody has tried. The update from the page is asked for by you, one release at a time
  ([self-update.md](../self-update.md)). wax-player never gets the Docker socket.
- **Access from outside the house**: wax-player has no login. It deserves a step of its own, later.
- **Fixing duplicate copies from Settings**: it needs a writable music folder. It can be allowed for an afternoon by
  removing `:ro`.

## What was tried, and what was not

Rehearsed on 2026-12-16 in a container on a Linux disk, with silent stand-ins for a whole real library (16,291 files, 1272
albums, names spelled as a NAS may store them) and a copy of a real backup:

| | Result |
|---|---|
| Start, scan, run as PUID:PGID, files owned by them | works |
| Restore a backup made on the Mac | works: restarts by itself, theme, streamer and volume limit kept |
| Likes, plays, listens, tags, covers, album info | with change A: **all of them attached**. Without it: about 3 % of plays and 32 albums lost |
| A new version on the same data | with change B: backs the data up first, then starts |
| Going back to an older version (0.8.0) with newer data | works: starts, scans, finds the same data |

Not tried:

- **The real NAS.** Its speed for the first scan, and the exact Container Manager buttons.
- **How the NAS stores accented names.** Both cases work with change A.
- **The streamer driven from the NAS.** The rehearsal had no access to it, on purpose.

## Decided

The owner agreed on 2026-12-16 to: a pinned version on the NAS, the history brought over, and a backup before each new version.
