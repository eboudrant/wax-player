#!/bin/sh
# The image's tests, all at once, each with its own container and port: as a NAS runs it, an update, an automatic night. Used by docker.yml and
# release.yml; locally: sh tests/docker-smoke-all.sh <image>. PREVIOUS_IMAGE (release.yml): the last release opens the same data.
set -u
IMAGE="${1:-wax-player:smoke}"
HERE="$(cd "$(dirname "$0")" && pwd)"
LOGS="$(mktemp -d)"
trap 'rm -rf "$LOGS"' EXIT

start() {  # start <name> <port> <script> [its part]
  name=$1 port=$2 script=$3
  shift 3
  (PORT="$port" sh "$HERE/$script" "$IMAGE" "$@" > "$LOGS/$name" 2>&1 && touch "$LOGS/$name.ok") &
}
start nas 8799 docker-smoke.sh
start update 8798 docker-update-smoke.sh update
start night 8797 docker-update-smoke.sh night
start outline - docker-outline.sh
wait

code=0
for name in nas update night outline; do
  echo "── $name"
  cat "$LOGS/$name"
  [ -e "$LOGS/$name.ok" ] || { echo "FAILED: $name"; code=1; }
done
exit $code
