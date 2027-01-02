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
was=$(stat -c %u:%g "$DATA")  # whose it is, before it is given to our user
give "$DATA"

# A Synology can refuse a folder to the very user who made it: its own list of permissions counts there, and the folder's owner only in a folder without such a list,
# which chmod takes away. So at a first start, and never else: an EMPTY data folder (a folder "@eaDir" is DSM's own) that its owner, our user, may not write in, tried by
# writing, is set to that owner alone. A folder with anything in it, or one that works, keeps its permissions, whatever they are. This one folder, never what is in it, and never through a link.
# One that was somebody else's (PUID names another user than made it) is given back to them as it was: chmod would shut them out of their own folder.
may_write() {  # says why not. What it leaves is taken away by root: somebody may be allowed to make a file and not to delete it
  may=0
  LC_ALL=C setpriv --reuid "$PUID" --regid "$PGID" --clear-groups sh -c ': > "$1/.write-test" && rm -f "$1/.write-test"' sh "$DATA" 2>&1 || may=1
  rm -f "$DATA/.write-test"
  return $may
}
is_empty() {
  inside=$(find "$DATA" -mindepth 1 -maxdepth 1 ! -name @eaDir ! -name .write-test -print 2>/dev/null) && [ -z "$inside" ]
}
no_link() {
  (cd "$DATA" 2>/dev/null && [ "$(pwd)" = "$(pwd -P)" ])
}
if no_link && is_empty && ! why=$(may_write); then
  case "$why" in
    *"Permission denied"*)
      if [ "${was%:*}" != "$PUID" ]; then
        chown "$was" "$DATA" 2>/dev/null || true
        echo "Wax Player: user $PUID:$PGID may not write in the data folder, which is new and empty and belongs to user ${was%:*}. It stays theirs, with its permissions as they were." >&2
      elif ! chmod 700 "$DATA" 2>/dev/null; then
        echo "Wax Player: user $PUID:$PGID may not write in the data folder, which is new and empty, and its permissions could not be changed" >&2
      else
        if may_write >/dev/null; then
          echo "Wax Player: the data folder is new and empty, and user $PUID:$PGID, who owns it, was not allowed to write in it. It is now: for that user alone (chmod 700). If you have used Wax Player before, stop it: this is not your data folder."
        else
          echo "Wax Player: the data folder is new and empty, and user $PUID:$PGID, who owns it, is not allowed to write in it. Setting it to that user alone (chmod 700) did not help." >&2
        fi
        echo "Wax Player: on a Synology, the other permissions of this one folder are gone with that. To give some again: File Station, right-click the folder, Properties > Permission."
      fi
      ;;
  esac
fi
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
