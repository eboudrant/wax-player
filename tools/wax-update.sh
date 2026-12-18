#!/bin/bash
# wax-player: updates from the page, on a NAS (docs/app-update.md, docs/install-synology.md "Updating").
#
# Put this file next to the project's file (docker-compose.yml or compose.yaml), in the project folder, which is NOT
# mounted in the container. Run it as root every 5 minutes (Synology: Control Panel > Task Scheduler > Scheduled Task >
# User-defined script, user root, `bash /volume1/docker/wax-player/wax-update.sh`).
#
# What it does: when wax-player's page asked for a new version (Settings > Updates, Update), it reads that number from the
# data folder, checks it, pulls eboudrant/wax-player:<number>, changes the number on the project's one `image:` line,
# restarts the project, and waits for the new version to answer. If it does not, it puts the old number back and restarts
# the old version. Nothing else.
#
# What it trusts: the data folder belongs to wax-player's user, so this script reads one line there (data/update/request), at
# most 32 bytes, accepted only as three numbers (X.Y.Z) newer than the project's. It never runs, echoes or writes back what it
# reads, and writes only inside a folder of its own (data/update-nas), from inside it. The image's name is written here.
set -eu
umask 022

WAX_UPDATE_SCRIPT=1
IMAGE_REPO="eboudrant/wax-player"
PATH="${PATH:-/usr/bin:/bin}:/usr/local/bin:/usr/sbin:/sbin"  # DSM keeps docker in /usr/local/bin
# For the tests (the NAS needs none of these): another project folder, container, lock, and shorter waits.
PROJECT_DIR="${WAX_PROJECT_DIR:-$(cd "$(dirname "$0")" && pwd -P)}"
CONTAINER="${WAX_CONTAINER:-wax-player}"
LOCK="${WAX_LOCK:-/tmp/wax-update.lock}"
WAIT="${WAX_WAIT:-600}"  # seconds for a version to answer: its first start backs the data up first
POLL="${WAX_POLL:-5}"
LOG="$PROJECT_DIR/wax-update.log"
RUN_LOG=""

log() {
  printf '%s %s\n' "$(date '+%Y-%m-%d %H:%M:%S')" "$*" >> "$LOG"
  RUN_LOG="$RUN_LOG$(date '+%H:%M:%S') $*
"
}

# ── one at a time ─────────────────────────────────────────
if ! mkdir "$LOCK" 2>/dev/null; then
  if [ -n "$(find "$LOCK" -maxdepth 0 -mmin +40 2>/dev/null)" ]; then  # left by a run that was killed
    rm -rf "$LOCK"
    mkdir "$LOCK" 2>/dev/null || exit 0
  else
    exit 0
  fi
fi
trap 'rm -rf "$LOCK"; tail -n 500 "$LOG" > "$LOG.tmp" 2>/dev/null && cat "$LOG.tmp" > "$LOG"; rm -f "$LOG.tmp"' EXIT

command -v docker > /dev/null 2>&1 || { log "docker not found"; exit 1; }

# ── the project and its data folder ───────────────────────
COMPOSE=""
for name in docker-compose.yml docker-compose.yaml compose.yaml compose.yml; do
  if [ -f "$PROJECT_DIR/$name" ] && [ ! -L "$PROJECT_DIR/$name" ]; then COMPOSE="$PROJECT_DIR/$name"; break; fi
done
[ -n "$COMPOSE" ] || { log "no docker-compose.yml or compose.yaml in $PROJECT_DIR: put this script in the project's folder"; exit 1; }

inspect() { docker inspect --format "$1" "$CONTAINER" 2>/dev/null || true; }

# where /data comes from: set by root when Compose made the container, never by wax-player
DATA="$(inspect '{{range .Mounts}}{{if eq .Destination "/data"}}{{.Source}}{{end}}{{end}}')"
case "$DATA" in
  /*) ;;
  *) log "container $CONTAINER not found, or without a /data folder"; exit 1 ;;
esac
if [ -L "$DATA" ] || [ ! -d "$DATA" ]; then log "the data folder is not a folder"; exit 1; fi
DATA="$(cd "$DATA" && pwd -P)"
ME="$(id -u)"
uid_of() { (stat -c '%u' "$1" || stat -f '%u' "$1") 2>/dev/null | head -n 1; }

# Our own folder, data/update-nas: made and owned by this script's user (root), not writable by wax-player's user, who owns
# the rest of the data folder. Everything is written from inside it (cd), so a folder renamed or a link put in its place
# afterwards cannot send a write anywhere else. wax-player's start can give the whole data folder to its user (when the
# owner changed): the folder is then made again.
cd "$DATA"
if [ -L update-nas ] || { [ -e update-nas ] && { [ ! -d update-nas ] || [ "$(uid_of update-nas)" != "$ME" ]; }; }; then
  rm -rf ./update-nas
fi
[ -d update-nas ] || mkdir update-nas
cd update-nas
if [ "$(uid_of .)" != "$ME" ] || [ "$(pwd -P)" != "$DATA/update-nas" ]; then log "refused: $DATA/update-nas is not this script's own folder"; exit 1; fi
chmod 755 .

# put NAME CONTENT: a file of ours, for wax-player's user to read
put() {
  local tmp
  tmp="$(mktemp ./.wax-update.XXXXXX)"
  printf '%s\n' "$2" > "$tmp"
  chmod 644 "$tmp"
  mv -f "$tmp" "./$1"
}

json_text() { printf '%s' "$1" | sed -e 's/\\/\\\\/g' -e 's/"/\\"/g' | tr -d '\000-\037'; }

# result OUTCOME FROM TO MESSAGE
result() {
  local lines="" line
  while IFS= read -r line; do
    [ -n "$line" ] && lines="$lines${lines:+, }\"$(json_text "$line")\""
  done <<EOF
$(printf '%s' "$RUN_LOG" | tail -n 12)
EOF
  put result.json "{\"outcome\": \"$1\", \"from\": \"$2\", \"to\": \"$3\", \"message\": \"$(json_text "$4")\", \"at\": $(date +%s), \"log\": [$lines]}"
  rm -f ./status.json
}

status() { put status.json "{\"state\": \"$1\", \"to\": \"$2\", \"at\": $(date +%s)}"; }

# the page shows the update button while the script was seen in the last day and a half: said once a day, so that a
# file written every 5 minutes does not keep the disks awake
if [ ! -f agent.json ] || [ -n "$(find agent.json -mmin +1380 2>/dev/null)" ] || ! grep -q "\"script\": $WAX_UPDATE_SCRIPT," agent.json; then
  put agent.json "{\"script\": $WAX_UPDATE_SCRIPT, \"seen\": $(date +%s)}"
fi

# ── a request? ────────────────────────────────────────────
# wax-player's folder, data/update: read in a subshell from inside it, at most 32 bytes, a plain file only
take_request() {
  cd "$DATA" 2>/dev/null && [ -d update ] && [ ! -L update ] && cd update && [ "$(pwd -P)" = "$DATA/update" ] || return 0
  [ -e request ] || [ -L request ] || return 0
  if [ -L request ] || [ ! -f request ]; then
    printf 'not-a-file'
  elif command -v timeout > /dev/null 2>&1; then
    timeout 5 head -c 32 ./request 2>/dev/null || true
  else
    head -c 32 ./request 2>/dev/null || true
  fi
  rm -f ./request 2>/dev/null || true  # taken: a failed update is never tried again in a loop
}
RAW="$(take_request)"
[ -n "$RAW" ] || exit 0
if [ "$RAW" = "not-a-file" ]; then
  log "refused: the request is not a plain file"
  result refused "" "" "The request was not a plain file."
  exit 0
fi
NEW="$(printf '%s' "$RAW" | head -n 1 | tr -d '\r')"
RAW=""

re_version='^[0-9]{1,3}\.[0-9]{1,3}\.[0-9]{1,3}$'
if ! [[ $NEW =~ $re_version ]]; then
  log "refused: the request is not a version number"
  result refused "" "" "The request was not a version number."
  exit 0
fi

# the project's one image line, pinned to a number
IMAGE_LINE="^[[:space:]]*image:[[:space:]]*[\"']?eboudrant/wax-player:([0-9]{1,3}\.[0-9]{1,3}\.[0-9]{1,3})[\"']?[[:space:]]*(#.*)?$"
ANY_LINE="^[[:space:]]*image:.*eboudrant/wax-player"
if [ "$(grep -cE "$ANY_LINE" "$COMPOSE" || true)" != 1 ] || [ "$(grep -cE "$IMAGE_LINE" "$COMPOSE" || true)" != 1 ]; then
  log "refused: $COMPOSE does not pin eboudrant/wax-player to a version number on one image line"
  result refused "" "$NEW" "The project does not name one version of eboudrant/wax-player (a number like 0.9.4): update it in Container Manager."
  exit 0
fi
CUR="$(sed -nE "s|$IMAGE_LINE|\\1|p" "$COMPOSE")"

dots() { printf '%s' "$1" | sed 's/\./\\./g'; }  # a version as a regular expression

newer() {  # newer A B: A is a later version than B
  local a1 a2 a3 b1 b2 b3
  IFS=. read -r a1 a2 a3 <<EOF
$1
EOF
  IFS=. read -r b1 b2 b3 <<EOF
$2
EOF
  [ $((10#$a1)) -gt $((10#$b1)) ] && return 0; [ $((10#$a1)) -lt $((10#$b1)) ] && return 1
  [ $((10#$a2)) -gt $((10#$b2)) ] && return 0; [ $((10#$a2)) -lt $((10#$b2)) ] && return 1
  [ $((10#$a3)) -gt $((10#$b3)) ]
}

if ! newer "$NEW" "$CUR"; then
  log "refused: $NEW is not newer than $CUR"
  result refused "$CUR" "$NEW" "$NEW is not newer than $CUR, the version in the project."
  exit 0
fi

log "update asked for: $CUR -> $NEW"

# ── how to start the project ──────────────────────────────
PROJECT="$(inspect '{{ index .Config.Labels "com.docker.compose.project" }}')"
re_project='^[a-z0-9][a-z0-9_-]{0,62}$'
if ! [[ $PROJECT =~ $re_project ]]; then
  PROJECT="$(basename "$PROJECT_DIR" | tr 'A-Z' 'a-z' | tr -cd 'a-z0-9_-')"
fi
PORT="$(inspect '{{range .Config.Env}}{{println .}}{{end}}' | sed -nE 's/^HTTP_PORT=([0-9]{1,5})$/\1/p' | head -n 1)"
PORT="${PORT:-8780}"
if docker compose version > /dev/null 2>&1; then
  up() { (cd "$PROJECT_DIR" && docker compose -p "$PROJECT" -f "$COMPOSE" up -d) >> "$LOG" 2>&1; }
elif command -v docker-compose > /dev/null 2>&1; then
  up() { (cd "$PROJECT_DIR" && docker-compose -p "$PROJECT" -f "$COMPOSE" up -d) >> "$LOG" 2>&1; }
else
  log "neither docker compose nor docker-compose found"
  result failed "$CUR" "$NEW" "Docker Compose was not found on the NAS. Nothing was changed."
  exit 1
fi

# answers VERSION: wax-player's /api/status says that version, within $WAIT seconds
answers() {
  local waited=0 re="\"version\"[[:space:]]*:[[:space:]]*\"$(dots "$1")\""
  while [ "$waited" -lt "$WAIT" ]; do
    if curl -fsS --max-time 5 "http://127.0.0.1:$PORT/api/status" 2>/dev/null | grep -qE "$re"; then return 0; fi
    sleep "$POLL"
    waited=$((waited + POLL))
  done
  return 1
}

# set_file FILE: the project's file takes that content, keeping its owner and permissions
set_file() { cat "$1" > "$COMPOSE"; }

# ── pull first: if that fails, nothing changed and the music never stopped ──
status pulling "$NEW"
log "pulling $IMAGE_REPO:$NEW"
if ! docker pull "$IMAGE_REPO:$NEW" >> "$LOG" 2>&1; then
  log "the pull failed, nothing changed"
  result failed "$CUR" "$NEW" "$NEW could not be downloaded (no internet, or no such version). Nothing was changed."
  exit 0
fi

BACKUP="$COMPOSE.before-$NEW"
cp -p "$COMPOSE" "$BACKUP"
EDITED="$(mktemp "$PROJECT_DIR/.wax-update.XXXXXX")"
sed -E "s#^([[:space:]]*image:[[:space:]]*[\"']?eboudrant/wax-player:)$(dots "$CUR")#\\1$NEW#" "$COMPOSE" > "$EDITED"
# the new number on the image line, and every other line as it was
if [ "$(grep -cE "eboudrant/wax-player:$(dots "$NEW")" "$EDITED" || true)" != 1 ] \
  || [ "$(grep -vE "$ANY_LINE" "$COMPOSE")" != "$(grep -vE "$ANY_LINE" "$EDITED")" ]; then
  rm -f "$EDITED"
  log "could not change the number in $COMPOSE"
  result failed "$CUR" "$NEW" "The version could not be changed in the project's file. Nothing was changed."
  exit 0
fi
set_file "$EDITED"
rm -f "$EDITED"
log "project file: $CUR -> $NEW, starting"
status starting "$NEW"

if up && answers "$NEW"; then
  log "$NEW answers"
  result updated "$CUR" "$NEW" "Updated from $CUR to $NEW."
  exit 0
fi

# ── going back ────────────────────────────────────────────
log "$NEW did not answer within $WAIT seconds, going back to $CUR"
status rolling_back "$CUR"
set_file "$BACKUP"
if up && answers "$CUR"; then
  log "$CUR answers"
  result rolled_back "$CUR" "$NEW" "$NEW did not start within $((WAIT / 60)) minutes, so the NAS went back to $CUR. Nothing was lost."
else
  log "$CUR does not answer either"
  result failed "$CUR" "$NEW" "Neither $NEW nor $CUR answers. Look at the project in Container Manager, and at wax-update.log."
fi
exit 0
