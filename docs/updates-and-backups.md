# Updates and backups

## New versions and updates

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
[docs/self-update.md](self-update.md), [docs/auto-update.md](auto-update.md).

## Backups

Every day at 03:30, Wax Player saves your own data in a zip of a few MB: likes, tags, playlists, plays, history, chosen covers, settings
and queues. Never the music. The last 30 are kept in `data/backups`. Settings > Backup changes the hour, the number and the
folder, and has **Back up now** and **Restore**. Your current data is backed up before a restore and, in Docker, before a new version
opens it. That last one is in `data/backups` when the folder you chose is away just then.

## Backups to Google Drive

Backups can also go to your Google Drive, where Wax Player sees only the files it made. It takes a one-time setup on Google's
side: [docs/google-drive.md](google-drive.md).
