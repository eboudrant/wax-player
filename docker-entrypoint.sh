#!/bin/sh
# wax-player's container start: run the server as the NAS user who owns the folders (PUID / PGID), not as root.
# Without PUID / PGID: the image's own user, wax (999:999), as before. Started with --user: that user, nothing changed.
set -e

if [ "$(id -u)" != "0" ]; then
  exec "$@"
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

export HOME=/app
exec setpriv --reuid "$PUID" --regid "$PGID" --clear-groups "$@"
