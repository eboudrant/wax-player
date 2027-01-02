#!/bin/sh
# The image starts and works as a NAS runs it: PUID/PGID own the data folder, TZ is applied, the music is read
# (read-only), a backup is made. Used by .github/workflows/docker.yml; locally: sh tests/docker-smoke.sh <image>
set -eu
IMAGE="${1:-wax-player:smoke}"
PORT="${PORT:-8799}"
WORK="$(mktemp -d)"
NAME="wax-smoke-$$"
VOL="$NAME-data"  # a named volume: on Docker Desktop a shared host folder gives new files to root
trap 'docker logs "$NAME" 2>&1 | tail -40; docker rm -f "$NAME" >/dev/null 2>&1; docker volume rm "$VOL" "$VOL-backup" "$VOL-new" >/dev/null 2>&1; rm -rf "$WORK" 2>/dev/null || sudo rm -rf "$WORK"' EXIT

# the server's user: the container's first process is the launcher, root (launcher/launcher.py). The Kotlin server calls itself wax-player
server_ids() {
  docker exec "$NAME" sh -c 'for p in /proc/[0-9]*; do
    case "$(tr "\0" " " < "$p/cmdline" 2>/dev/null)" in /usr/local/bin/python3*/server.py*|wax-player*) stat -c %u:%g "$p"; exit ;; esac; done'
}

mkdir -p "$WORK/music/Artist - Album"
# music made smaller while it plays needs it (server/streamformat.py)
docker run --rm --entrypoint ffmpeg "$IMAGE" -hide_banner -encoders | grep libmp3lame
docker run --rm --entrypoint ffmpeg -v "$WORK/music/Artist - Album:/out" "$IMAGE" -v error -f lavfi -i "sine=frequency=440:duration=2" \
  -metadata title=Tone -metadata artist=Artist -metadata album=Album -metadata track=1 /out/01.flac

docker run -d --name "$NAME" -p "$PORT:$PORT" -e HTTP_PORT="$PORT" -e PUID=1234 -e PGID=4321 -e TZ=Asia/Tokyo -e RENDERER_FILTER=none \
  -e METADATA_ONLINE=0 -v "$WORK/music:/music:ro" -v "$VOL:/data" "$IMAGE" >/dev/null

for i in $(seq 1 60); do
  if curl -fs "http://127.0.0.1:$PORT/api/status" > "$WORK/status.json" 2>/dev/null && grep -q '"tracks": 1' "$WORK/status.json"; then break; fi
  [ "$i" = 60 ] && { echo "FAIL: not ready or the track was not scanned"; cat "$WORK/status.json" 2>/dev/null; exit 1; }
  sleep 1
done
echo "ok: started and scanned"

ids=$(server_ids)
[ "$ids" = "1234:4321" ] || { echo "FAIL: the server runs as $ids, not PUID:PGID"; exit 1; }
echo "ok: runs as PUID:PGID 1234:4321"

owner=$(docker exec "$NAME" stat -c %u:%g /data/library.db)
[ "$owner" = "1234:4321" ] || { echo "FAIL: library.db owned by $owner"; exit 1; }
echo "ok: the data folder belongs to PUID:PGID"

tz=$(docker exec "$NAME" date +%Z)
[ "$tz" = "JST" ] || { echo "FAIL: TZ not applied ($tz)"; exit 1; }
echo "ok: TZ applied"

curl -fs "http://127.0.0.1:$PORT/api/update" | grep -q '"offline": true' || { echo "FAIL: /api/update, or it went online"; exit 1; }
echo "ok: new versions are not asked for offline"

curl -fs -X POST -H 'Content-Type: application/json' -d '{}' "http://127.0.0.1:$PORT/api/backup/now" | grep -q 'wax-player-backup-' \
  || { echo "FAIL: no backup"; exit 1; }
docker exec "$NAME" ls /data/backups/ | grep -q '^wax-player-backup-.*\.zip$' || { echo "FAIL: backup not written"; exit 1; }
echo "ok: a backup made"

mcp() { curl -s -o /dev/null -w '%{http_code}' -X POST -H 'Content-Type: application/json' -H "Authorization: Bearer $1" -d '{"jsonrpc":"2.0","id":1,"method":"ping"}' "http://127.0.0.1:$PORT/mcp"; }
[ "$(mcp x)" = 404 ] || { echo "FAIL: the debug access is there without DEBUG_MCP"; exit 1; }

began=$(date +%s)
docker stop -t 10 "$NAME" >/dev/null
took=$(($(date +%s) - began))
[ "$took" -lt 8 ] || { echo "FAIL: the stop took $took s: the server was killed"; exit 1; }
echo "ok: stops when asked"

# the backup folder: a share with other files keeps its owner, one of its own is given to the user
docker volume create "$VOL-backup" >/dev/null
try_backup_dir() {
  docker run --rm -e PUID=1234 -e PGID=4321 -e BACKUP_DIR=/backup -v "$VOL-backup:/backup" "$IMAGE" sh -c 'stat -c %u:%g /backup /backup/* 2>/dev/null | tr "\n" " "' 2>&1
}
fill() { docker run --rm --user 0 --entrypoint sh -v "$VOL-backup:/backup" "$IMAGE" -c "$1"; }
fill 'touch /backup/family.txt; chown -R 55:66 /backup; chmod 755 /backup'
said=$(try_backup_dir)
echo "$said" | grep -q "55:66 55:66" || { echo "FAIL: the owner of a shared backup folder was changed: $said"; exit 1; }
echo "$said" | grep -q "cannot write in the backup folder" || { echo "FAIL: not said that it cannot be written: $said"; exit 1; }
fill 'rm /backup/family.txt; touch /backup/wax-player-backup-20260101-000000.zip; chown -R 55:66 /backup'
said=$(try_backup_dir)
echo "$said" | grep -q "1234:4321 1234:4321" || { echo "FAIL: its own backup folder was not given to the user: $said"; exit 1; }
echo "ok: a shared backup folder keeps its owner"

# a data folder that its owner may not write in, as a Synology can have it: set to its owner when it is empty, and never else
docker volume create "$VOL-new" >/dev/null
try_data() {
  docker run --rm -v "$VOL-new:/data" "$IMAGE" sh -c 'stat -c "mode %a" /data; touch /data/x 2>/dev/null && rm /data/x && echo written; true' 2>&1
}
make() { docker run --rm --user 0 --entrypoint sh -v "$VOL-new:/data" "$IMAGE" -c "$1"; }
make 'rm -rf /data/* /data/.[!.]*; mkdir /data/@eaDir; touch /data/.write-test; chown -R 1234:4321 /data; chmod 500 /data'
said=$(try_data)
echo "$said" | grep -q "^mode 700" && echo "$said" | grep -q "^written" && echo "$said" | grep -q "Properties > Permission" \
  || { echo "FAIL: an empty data folder was not set to its owner, or it was not said: $said"; exit 1; }
said=$(try_data)
echo "$said" | grep -q "chmod" && { echo "FAIL: done again at the next start: $said"; exit 1; }
make 'chmod 500 /data; touch /data/settings.json'
said=$(try_data)
{ echo "$said" | grep -q "^mode 500" && ! echo "$said" | grep -q "chmod"; } || { echo "FAIL: a data folder with something in it was changed: $said"; exit 1; }
make 'rm /data/settings.json; chmod 777 /data'
said=$(try_data)
{ echo "$said" | grep -q "^mode 777" && ! echo "$said" | grep -q "chmod"; } || { echo "FAIL: an empty data folder that works was changed: $said"; exit 1; }
make 'chmod 500 /data'
inside() { docker run --rm --entrypoint sh -v "$VOL-new:/data" "$IMAGE" -c "$1" 2>&1; }
for link in /link /link/ /link/.; do
  said=$(inside "ln -s /data /link; DATA_DIR=$link docker-entrypoint.sh stat -c 'mode %a' /data")
  { echo "$said" | grep -q "^mode 500" && ! echo "$said" | grep -q "chmod"; } || { echo "FAIL: done through the link $link: $said"; exit 1; }
done
# somebody who may make a file there and not delete it, and whom chmod does not help: nothing is left behind, so the folder stays empty
said=$(inside 'printf "#!/bin/sh\\ncase \"\$*\" in *write-test*) : > /data/.write-test ;; esac; echo Permission denied; exit 1\\n" > /usr/local/bin/setpriv; chmod +x /usr/local/bin/setpriv
  docker-entrypoint.sh true; echo "left: $(ls -A /data)"')
{ echo "$said" | grep -q "did not help" && echo "$said" | grep -q "^left: @eaDir$"; } || { echo "FAIL: a file was left in the data folder: $said"; exit 1; }
# somebody else's folder, as PUID names another user than made it: it stays theirs, at the second start as well
make 'chown 55:66 /data; chmod 500 /data'
for start in first second; do
  said=$(docker run --rm -e PUID=1234 -e PGID=4321 -v "$VOL-new:/data" "$IMAGE" stat -c "%a %u:%g" /data 2>&1)
  { echo "$said" | grep -q "^500 55:66$" && echo "$said" | grep -q "belongs to user 55"; } || { echo "FAIL: somebody else's data folder, at the $start start: $said"; exit 1; }
done
said=$(docker run --rm -e PUID=1234 -e PGID=4321 --read-only -v "$VOL-new:/data:ro" "$IMAGE" stat -c "mode %a" /data 2>&1)
{ echo "$said" | grep -q "^mode 500" && ! echo "$said" | grep -q "It is now"; } || { echo "FAIL: a read-only data folder: $said"; exit 1; }
echo "ok: only an empty data folder is set to its owner"

# an update: another version starts on the same data, which it backs up first
docker rm -f "$NAME" >/dev/null
docker run -d --name "$NAME" -p "$PORT:$PORT" -e HTTP_PORT="$PORT" -e PUID=1234 -e PGID=4321 -e RENDERER_FILTER=none -e METADATA_ONLINE=0 \
  -e WAX_VERSION=9.9.9 -e DEBUG_MCP=update -v "$WORK/music:/music:ro" -v "$VOL:/data" "$IMAGE" >/dev/null
for i in $(seq 1 30); do
  if curl -fs "http://127.0.0.1:$PORT/api/status" 2>/dev/null | grep -q '"tracks": 1'; then break; fi
  [ "$i" = 30 ] && { echo "FAIL: the new version does not start on the same data"; exit 1; }
  sleep 1
done
docker exec "$NAME" ls /data/backups/ | grep -q '^wax-player-before-update-.*\.zip$' || { echo "FAIL: no backup before the new version"; exit 1; }
echo "ok: a new version backs the data up first, and keeps it"

# a setting of the container reaches the server through the launcher: the debug access is there, for its two keys only
for key in debug-mcp.key debug-mcp-update.key; do
  [ "$(docker exec "$NAME" stat -c %a:%u "/data/$key")" = "600:1234" ] || { echo "FAIL: $key is not the user's alone"; exit 1; }
  [ "$(mcp "$(docker exec "$NAME" cat "/data/$key")")" = 200 ] || { echo "FAIL: $key does not open the debug access"; exit 1; }
done
[ "$(mcp x)" = 401 ] || { echo "FAIL: the debug access opens without a key"; exit 1; }
docker logs "$NAME" 2>&1 | grep -q "debug access is on" || { echo "FAIL: the log does not say that the debug access is on"; exit 1; }
echo "ok: the debug access, only when the container says so"

# going back: the last release opens the data this version has opened (PREVIOUS_IMAGE, set by release.yml)
if [ -n "${PREVIOUS_IMAGE:-}" ]; then
  docker rm -f "$NAME" >/dev/null
  docker run -d --name "$NAME" -p "$PORT:$PORT" -e HTTP_PORT="$PORT" -e PUID=1234 -e PGID=4321 -e RENDERER_FILTER=none -e METADATA_ONLINE=0 \
    -v "$WORK/music:/music:ro" -v "$VOL:/data" "$PREVIOUS_IMAGE" >/dev/null
  for i in $(seq 1 30); do
    if curl -fs "http://127.0.0.1:$PORT/api/status" 2>/dev/null | grep -q '"tracks": 1'; then break; fi
    [ "$i" = 30 ] && { echo "FAIL: $PREVIOUS_IMAGE does not start on this version's data"; exit 1; }
    sleep 1
  done
  curl -fs "http://127.0.0.1:$PORT/api/albums" | grep -q '"Album"' || { echo "FAIL: $PREVIOUS_IMAGE does not show the album"; exit 1; }
  echo "ok: $PREVIOUS_IMAGE opens the same data"
fi

# no PUID: the data folder's owner, as a folder made in File Station
docker rm -f "$NAME" >/dev/null
docker run -d --name "$NAME" -e RENDERER_FILTER=none -e METADATA_ONLINE=0 -v "$WORK/music:/music:ro" -v "$VOL:/data" "$IMAGE" >/dev/null
for i in $(seq 1 20); do docker logs "$NAME" 2>&1 | grep -q "is running" && break; sleep 1; done
ids=$(server_ids)
[ "$ids" = "1234:4321" ] || { echo "FAIL: without PUID the server runs as $ids, not the data folder's owner"; exit 1; }
docker logs "$NAME" 2>&1 | grep -q "cannot read the music" && { echo "FAIL: the music is readable, and it says it is not"; exit 1; }
echo "ok: without PUID, runs as the data folder's owner"

# a music folder that user may not read is said in the log
said=$(docker run --rm -v "$VOL:/data" --tmpfs /music:mode=0700 "$IMAGE" true 2>&1)
echo "$said" | grep -q "cannot read the music folder" || { echo "FAIL: an unreadable music folder is not reported: $said"; exit 1; }
echo "ok: an unreadable music folder is reported"

# started with --user: no launcher, the image's code as that user
docker run --rm --user 1234:4321 --tmpfs /data:uid=1234 "$IMAGE" python3 server.py --version | grep -q "^wax-player" || { echo "FAIL: --user"; exit 1; }
echo "ok: starts with --user"

docker exec "$NAME" sh -c 'touch /music/x 2>/dev/null' && { echo "FAIL: the music is writable"; exit 1; }
echo "ok: the music is read-only"
echo "smoke test passed"
