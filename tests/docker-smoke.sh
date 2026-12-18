#!/bin/sh
# The image starts and works as a NAS runs it: PUID/PGID own the data folder, TZ is applied, the music is read
# (read-only), a backup is made. Used by .github/workflows/docker.yml; locally: sh tests/docker-smoke.sh <image>
set -eu
IMAGE="${1:-wax-player:smoke}"
PORT="${PORT:-8799}"
WORK="$(mktemp -d)"
NAME="wax-smoke-$$"
VOL="$NAME-data"  # a named volume: on Docker Desktop a shared host folder gives new files to root
trap 'docker logs "$NAME" 2>&1 | tail -40; docker rm -f "$NAME" >/dev/null 2>&1; docker volume rm "$VOL" >/dev/null 2>&1; rm -rf "$WORK" 2>/dev/null || sudo rm -rf "$WORK"' EXIT

mkdir -p "$WORK/music/Artist - Album"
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

uid=$(docker exec "$NAME" stat -c %u /proc/1)
[ "$uid" = "1234" ] || { echo "FAIL: the server runs as uid $uid, not PUID"; exit 1; }
echo "ok: runs as PUID 1234"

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

began=$(date +%s)
docker stop -t 10 "$NAME" >/dev/null
took=$(($(date +%s) - began))
[ "$took" -lt 8 ] || { echo "FAIL: the stop took $took s: the server was killed"; exit 1; }
echo "ok: stops when asked"

# an update: another version starts on the same data, which it backs up first
docker rm -f "$NAME" >/dev/null
docker run -d --name "$NAME" -p "$PORT:$PORT" -e HTTP_PORT="$PORT" -e PUID=1234 -e PGID=4321 -e RENDERER_FILTER=none -e METADATA_ONLINE=0 \
  -e WAX_VERSION=9.9.9 -v "$WORK/music:/music:ro" -v "$VOL:/data" "$IMAGE" >/dev/null
for i in $(seq 1 30); do
  if curl -fs "http://127.0.0.1:$PORT/api/status" 2>/dev/null | grep -q '"tracks": 1'; then break; fi
  [ "$i" = 30 ] && { echo "FAIL: the new version does not start on the same data"; exit 1; }
  sleep 1
done
docker exec "$NAME" ls /data/backups/ | grep -q '^wax-player-before-update-.*\.zip$' || { echo "FAIL: no backup before the new version"; exit 1; }
echo "ok: a new version backs the data up first, and keeps it"

# no PUID: the data folder's owner, as a folder made in File Station
docker rm -f "$NAME" >/dev/null
docker run -d --name "$NAME" -e RENDERER_FILTER=none -e METADATA_ONLINE=0 -v "$WORK/music:/music:ro" -v "$VOL:/data" "$IMAGE" >/dev/null
for i in $(seq 1 20); do docker logs "$NAME" 2>&1 | grep -q "is running" && break; sleep 1; done
ids=$(docker exec "$NAME" stat -c %u:%g /proc/1)
[ "$ids" = "1234:4321" ] || { echo "FAIL: without PUID the server runs as $ids, not the data folder's owner"; exit 1; }
docker logs "$NAME" 2>&1 | grep -q "cannot read the music" && { echo "FAIL: the music is readable, and it says it is not"; exit 1; }
echo "ok: without PUID, runs as the data folder's owner"

# a music folder that user may not read is said in the log
said=$(docker run --rm -v "$VOL:/data" --tmpfs /music:mode=0700 "$IMAGE" true 2>&1)
echo "$said" | grep -q "cannot read the music folder" || { echo "FAIL: an unreadable music folder is not reported: $said"; exit 1; }
echo "ok: an unreadable music folder is reported"

docker exec "$NAME" sh -c 'touch /music/x 2>/dev/null' && { echo "FAIL: the music is writable"; exit 1; }
echo "ok: the music is read-only"
echo "smoke test passed"
