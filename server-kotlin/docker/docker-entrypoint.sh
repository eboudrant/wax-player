#!/bin/sh
# Wax Player's container start: run the server as the NAS user who owns the folders (PUID / PGID), not as root. The server is
# started by the launcher (launcher.kt), which stays root to bring and check new versions: docs/self-update.md.
# Without PUID / PGID: the user who owns the data folder (on a NAS, whoever made it in File Station), or the image's own
# user, wax (999:999), when that is root. Started with --user: that user, nothing changed.
set -e

# A project's file may still say it as it was with Python, with options behind it
if [ "${1:-}" = python3 ] && [ "${2:-}" = server.py ]; then
  shift 2
  set -- wax-player "$@"
fi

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
  *[!0-9]*) echo "Wax Player: PUID and PGID must be numbers (got PUID=$PUID PGID=$PGID)" >&2; exit 1 ;;
esac
if [ "$PUID" = "0" ]; then
  echo "Wax Player: PUID=0 runs the server as root; set PUID/PGID to your NAS user (id <user>) instead" >&2
fi

# The data folder must be writable by that user. Only when the folder's owner differs, so a big cover cache is not walked at every
# start. The music folder is never touched.
give() {
  if [ "$(stat -c %u "$1")" != "$PUID" ] || [ "$(stat -c %g "$1")" != "$PGID" ]; then
    echo "Wax Player: giving $1 to $PUID:$PGID"
    chown -R "$PUID:$PGID" "$1" || echo "Wax Player: could not change the owner of $1 (a network share?): make it writable by $PUID:$PGID" >&2
  fi
}
mkdir -p "$DATA"
give "$DATA"
# The backup folder, if another one is mounted, may be a share with other files in it: it is given to that user only when it is empty or
# holds nothing but wax-player's backups. Otherwise its owner stays, and it is said when that user cannot write there.
if [ -n "${BACKUP_DIR:-}" ]; then
  mkdir -p "$BACKUP_DIR"
  if [ -z "$(find "$BACKUP_DIR" -mindepth 1 -maxdepth 1 ! -name 'wax-player-backup-*.zip' -print | head -n 1)" ]; then
    give "$BACKUP_DIR"
  elif ! setpriv --reuid "$PUID" --regid "$PGID" --clear-groups test -w "$BACKUP_DIR"; then
    echo "Wax Player: user $PUID:$PGID cannot write in the backup folder, which holds other files: give that user write permission on it, or choose a folder of its own" >&2
  fi
fi

# Said at the start, where it is looked for: an unreadable music share otherwise shows as an empty library
if ! setpriv --reuid "$PUID" --regid "$PGID" --clear-groups ls "${MUSIC_DIR:-/music}" >/dev/null 2>&1; then
  echo "Wax Player: user $PUID:$PGID cannot read the music folder: give that user read permission on the music share" >&2
fi
echo "Wax Player: runs as user $PUID:$PGID"

export HOME=/app
if [ "${1:-}" = wax-player ]; then
  shift
  exec /opt/wax-launcher/wax-launcher "$PUID" "$PGID" "$@"
fi
exec setpriv --reuid "$PUID" --regid "$PGID" --clear-groups "$@"
