#!/bin/sh
# The image's tests, all at once, each with its own container and port: as a NAS runs it, an update, an automatic night. Used by docker.yml and
# release.yml; locally: sh tests/docker-smoke-all.sh <image>. PREVIOUS_IMAGE (release.yml): the last release opens the same data.
# APP: the folder the image was built from, when that is not the commit as it is (tools/pack_release.sh)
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
# a night in a hurry changes two waits in the server's Python files. A program has no such files: its night is tried by hand (server-kotlin/tools)
NIGHT=night
if [ -n "${APP:-}" ] && [ -d "$APP/server/program" ]; then NIGHT=; else start night 8797 docker-update-smoke.sh night; fi
start outline - docker-outline.sh
wait

code=0
for name in nas update $NIGHT outline; do
  echo "── $name"
  cat "$LOGS/$name"
  [ -e "$LOGS/$name.ok" ] || { echo "FAILED: $name"; code=1; }
done
exit $code
