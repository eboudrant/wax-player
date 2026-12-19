#!/bin/sh
# wax-player's container start: run the server as the NAS user who owns the folders (PUID / PGID), not as root. The server is
# started by the launcher (launcher/launcher.py), which stays root to bring and check new versions: docs/self-update.md.
# Without PUID / PGID: the user who owns the data folder (on a NAS, whoever made it in File Station), or the image's own
# user, wax (999:999), when that is root. Started with --user: that user, nothing changed.
set -e

if [ "$(id -u)" != "0" ]; then
  exec "$@"
fi

DATA="${DATA_DIR:-/data}"
owner=$(stat -c %u "$DATA" 2>/dev/null || echo 0)
if [ -z "${PUID:-}" ] && [ "$owner" != "0" ]; then
  PUID=$owner
  PGID="${PGID:-$(stat -c %g "$DATA")}"
fi
PUID="${PUID:-999}"
PGID="${PGID:-999}"
case "$PUID$PGID" in
  *[!0-9]*) echo "wax-player: PUID and PGID must be numbers (got PUID=$PUID PGID=$PGID)" >&2; exit 1 ;;
esac
if [ "$PUID" = "0" ]; then
  echo "wax-player: PUID=0 runs the server as root; set PUID/PGID to your NAS user (id <user>) instead" >&2
fi

# The data folder (and the backup folder, if another one is mounted) must be writable by that user. Only when the
# folder's owner differs, so a big cover cache is not walked at every start. The music folder is never touched.
for dir in "${DATA_DIR:-/data}" "${BACKUP_DIR:-}"; do
  [ -n "$dir" ] || continue
  mkdir -p "$dir"
  if [ "$(stat -c %u "$dir")" != "$PUID" ] || [ "$(stat -c %g "$dir")" != "$PGID" ]; then
    echo "wax-player: giving $dir to $PUID:$PGID"
    chown -R "$PUID:$PGID" "$dir" || echo "wax-player: could not change the owner of $dir (a network share?): make it writable by $PUID:$PGID" >&2
  fi
done

# Said at the start, where it is looked for: an unreadable music share otherwise shows as an empty library
if ! setpriv --reuid "$PUID" --regid "$PGID" --clear-groups ls "${MUSIC_DIR:-/music}" >/dev/null 2>&1; then
  echo "wax-player: user $PUID:$PGID cannot read the music folder: give that user read permission on the music share" >&2
fi
echo "wax-player: runs as user $PUID:$PGID"

export HOME=/app
if [ "${1:-}" = python3 ] && [ "${2:-}" = server.py ]; then
  shift 2
  exec python3 -I /opt/wax-launcher/launcher.py "$PUID" "$PGID" "$@"
fi
exec setpriv --reuid "$PUID" --regid "$PGID" --clear-groups "$@"
