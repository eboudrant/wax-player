#!/bin/sh
# wax-player updates itself in the real image (docs/self-update.md): signed releases made from this commit, a pretend GitHub inside
# the container, a key made for the test. Used by docker.yml and release.yml; locally: sh tests/docker-update-smoke.sh <image>
# APP: the folder the image was built from (tools/pack_release.sh), where that is not the commit as it is: with the Kotlin server's programs
set -eu
IMAGE="${1:-wax-player:smoke}"
PART="${2:-both}"  # update, night or both: tests/docker-smoke-all.sh runs the two at the same time
PORT="${PORT:-8798}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
WORK="$(mktemp -d)"
NAME="wax-update-smoke-$$"
trap 'docker logs "$NAME" 2>&1 | tail -40; docker rm -fv "$NAME" >/dev/null 2>&1; docker volume rm "$NAME-data" "$NAME-code" >/dev/null 2>&1; rm -rf "$WORK"' EXIT
fail() { echo "FAIL: $*"; exit 1; }

openssl genrsa -out "$WORK/key.pem" 3072 2>/dev/null
openssl rsa -in "$WORK/key.pem" -pubout -out "$WORK/release-key.pub" 2>/dev/null
chmod 644 "$WORK/release-key.pub"
# 9.0.1 is this commit; 9.0.2 loads, then does not start. 9.1.0 and after are this commit in a hurry, for the automatic updates: a night's
# waits take seconds, and GitHub's latest release is a file of the pretend one
(cd "$ROOT" && python3 - "$WORK" "${APP:-}" <<'PY'
import json, sys
from pathlib import Path
sys.path.insert(0, ".")
from tools import make_release as m
app = Path(sys.argv[2]) if sys.argv[2] else None
files = {n: (app / n).read_bytes() for n in json.loads((app / "../files/release.json").read_text())["files"]} if app else m.app_files()
work, kotlin, runtime = Path(sys.argv[1]), m.has_programs({"files": files}), json.loads(m.RUNTIME.read_text())["runtime"]
old, new = b"    start.data()", b"    sys.exit('broken on purpose')\n    start.data()"
if kotlin:
    old, new = b"def main():\n", b"def main():\n    if '--version' not in sys.argv:\n        sys.exit('broken on purpose')\n"
broken = {**files, "server.py": files["server.py"].replace(old, new)}
assert broken != files
hurry = dict(files)
for name, old, new in () if kotlin else (
    ("server/autoupdate.py", b"QUIET = 3600", b"QUIET = 3"),
    ("server/autoupdate.py", b"time.sleep(60)", b"time.sleep(1)"),
    ("server/updates.py", b'API = "https://api.github.com"', b'API = "http://127.0.0.1:8999/api"'),
):
    assert hurry[name].count(old) == 1, (name, old)
    hurry[name] = hurry[name].replace(old, new)
for version, since in (("9.1.0", "9.1.0"), ("9.1.1", "9.1.0"), ("9.2.0", "9.2.0"), ("9.2.1", "9.2.0")):
    out = work / "releases" / f"v{version}"
    m.make(hurry, version, out, runtime, manual_since=since)
    m.sign(out, work / "key.pem")
for version, f in (("9.0.1", files), ("9.0.2", broken)):
    out = work / "releases" / f"v{version}"
    m.make(f, version, out, runtime, urgent=version == "9.0.2", manual_since="9.0.1")
    m.sign(out, work / "key.pem")
PY
)

RUNTIME=$(sed -n 's/.*"runtime": \([0-9]*\).*/\1/p' "$ROOT/launcher/runtime.json")

run() {  # run <the image's version>
  docker run -d --name "$NAME" -p "$PORT:$PORT" -e HTTP_PORT="$PORT" -e PUID=1234 -e PGID=4321 -e RENDERER_FILTER=none -e UPDATE_CHECK="${CHECK:-0}" \
    -e WAX_VERSION="$1" -e WAX_RELEASES_URL=http://127.0.0.1:8999 -e WAX_TRIAL_SECONDS=2 -v "$WORK/release-key.pub:/opt/wax-launcher/release-key.pub:ro" \
    -v "$NAME-data:/data" -v "$NAME-code:/code" "$IMAGE" >/dev/null
}
runs() {  # runs <version>: /api/status says it, within 40 s
  for _ in $(seq 1 80); do
    curl -fs "http://127.0.0.1:$PORT/api/status" 2>/dev/null | grep -q "\"version\": \"$1\"" && return 0
    sleep 0.5
  done
  fail "$1 does not run"
}
outcome() {
  for _ in $(seq 1 80); do
    docker exec "$NAME" grep -q "\"outcome\": \"$1\"" /code/state.json && return 0
    sleep 0.5
  done
  docker exec "$NAME" cat /code/state.json
  fail "the outcome is not $1"
}
# as the app's user: what the server can do, anyone who takes it over can do
app() { docker exec -u 1234:4321 "$NAME" sh -c "$1"; }
FIND='for p in /proc/[0-9]*; do case "$(tr "\0" " " < "$p/cmdline" 2>/dev/null)" in /usr/local/bin/python3*/server.py*|wax-player*) break ;; esac; done'
# as the page does: the latest release is what the daily check left (GitHub is not asked: UPDATE_CHECK=0)
latest() {
  app "printf '{\"latest\": \"%s\", \"about\": {\"runtime\": $RUNTIME}, \"checked\": 1}' $1 > /data/update-check.json"
}
ask() {  # ask <path> <version>
  curl -fsS -X POST -H 'Content-Type: application/json' -d "{\"version\": \"$2\", \"confirm\": \"$2\"}" "http://127.0.0.1:$PORT/api/$1" >/dev/null
}
trial_over() { for _ in $(seq 1 40); do docker exec "$NAME" grep -q '"trial": null' /code/state.json && return 0; sleep 0.5; done; fail "the trial does not end"; }

if [ "$PART" != night ]; then
run 9.0.0
runs 9.0.0
docker cp -q "$WORK/releases" "$NAME:/tmp/releases"
docker exec "$NAME" chmod -R a+rX /tmp/releases
docker exec -d "$NAME" python3 -m http.server 8999 --bind 127.0.0.1 -d /tmp/releases
sleep 1

# the kind of a release is read by the app, checked with the image's key. The Kotlin server has no module to ask: its own tests do (test_updates.kt)
if docker exec "$NAME" test -f /app/server/updates.py; then
about() { docker exec -u 1234:4321 -w /app -e PYTHONDONTWRITEBYTECODE=1 "$NAME" python3 -c "from server import updates; a = updates.about('$1'); print(a['signed'], a['urgent'], a['manual_since'])"; }
[ "$(about 9.0.2)" = "True True 9.0.1" ] || fail "the kind of 9.0.2 is not read: $(about 9.0.2)"
docker exec "$NAME" sh -c 'mkdir /tmp/releases/v9.0.3 && sed "s/9\.0\.2/9.0.3/" /tmp/releases/v9.0.2/release.json > /tmp/releases/v9.0.3/release.json && cp /tmp/releases/v9.0.2/release.json.sig /tmp/releases/v9.0.3/ && chmod -R a+rX /tmp/releases'
[ "$(about 9.0.3)" = "False False " ] || fail "a changed release.json is believed: $(about 9.0.3)"
echo "ok: a release's kind counts only when it is signed"
fi

latest 9.0.1
ask update 9.0.1
runs 9.0.1
outcome updated
[ "$(app "$FIND; readlink \$p/cwd; stat -c %u:%g \$p" | tr '\n' ' ')" = "/code/versions/9.0.1 1234:4321 " ] || fail "9.0.1 does not run from /code as the NAS user"
docker exec "$NAME" ls /data/backups/ | grep -q '^wax-player-before-update-.*\.zip$' || fail "no backup before the new version"
echo "ok: updated, as the NAS user, the data backed up first"

for what in "touch /code/x" "touch /code/versions/9.0.1/server.py" "mv /code/versions /code/v" "rm -f /code/state.json" "touch /app/server.py" "touch /app/server/x.py" \
  "mv /app/server /app/s" "touch /opt/wax-launcher/launcher.py" "echo x > /proc/1/mem" "kill 1"; do
  app "$what" 2>/dev/null && fail "the app's user may: $what"
done
echo "ok: the app's user cannot change the code, the state or the launcher"

trial_over
latest 9.0.2
ask update 9.0.2
outcome rolled_back
runs 9.0.1
docker exec "$NAME" grep -q "broken on purpose" /code/state.json || fail "the reason is not kept"
echo "ok: a version that does not start is left again"

ask update/back 9.0.0
outcome went_back
runs 9.0.0
trial_over
ask update/back 9.0.1
runs 9.0.1
trial_over
echo "ok: back to the version before, and forward again"

began=$(date +%s)
docker stop -t 10 "$NAME" >/dev/null
[ $(($(date +%s) - began)) -lt 8 ] || fail "the stop took too long"
docker start "$NAME" >/dev/null
runs 9.0.1
echo "ok: the downloaded version starts again with the container"

docker rm -f "$NAME" >/dev/null
run 9.0.0
runs 9.0.1
echo "ok: and in a new container, with the same volume"
docker rm -f "$NAME" >/dev/null
run 8.9.9
runs 8.9.9
echo "ok: another number in the project's file is the last word"
fi

[ "$PART" = both ] && docker rm -fv "$NAME" >/dev/null && docker volume rm "$NAME-data" "$NAME-code" >/dev/null
if [ "$PART" != update ]; then
# ── a night: new versions installed by themselves (server/autoupdate.py) ──
CHECK=1
run 9.0.0
runs 9.0.0
docker cp -q "$WORK/releases" "$NAME:/tmp/releases"
docker exec "$NAME" chmod -R a+rX /tmp/releases
docker exec -d "$NAME" python3 -m http.server 8999 --bind 127.0.0.1 -d /tmp/releases
sleep 1
github() {  # github <version>: the latest release, out for years
  docker exec "$NAME" sh -c "mkdir -p /tmp/releases/api/repos/eboudrant/wax-player/releases && printf '{\"tag_name\": \"v%s\", \"published_at\": \"2020-01-01T00:00:00Z\"}' $1 > /tmp/releases/api/repos/eboudrant/wax-player/releases/latest"
}
page() { curl -fs "http://127.0.0.1:$PORT/api/update" | python3 -c "import json,sys; s = json.load(sys.stdin); print($1)"; }
latest 9.1.0
ask update 9.1.0  # a large change: with the button
runs 9.1.0
trial_over
github 9.1.1
sleep 8
[ "$(page 's["current"]')" = 9.1.0 ] || fail "installed by itself while that is off"
curl -fsS -X POST -H 'Content-Type: application/json' -d "{\"on\": true, \"time\": \"$(docker exec "$NAME" date +%H:%M)\"}" "http://127.0.0.1:$PORT/api/update/auto" >/dev/null
runs 9.1.1
outcome updated
trial_over
[ "$(page 's["auto"]["last"]')" = True ] || fail "the page does not say that it came by itself"
echo "ok: a small release installs by itself at night"
github 9.2.1
for _ in $(seq 1 40); do [ "$(page 's["latest"]')" = 9.2.1 ] && break; sleep 0.5; done
sleep 5
[ "$(page 's["current"], s["auto"]["why"], s["large_change"]')" = "9.1.1 large 9.2.0" ] || fail "a large change: $(page 's["current"], s["latest"], s["auto"], s["large_change"]')"
echo "ok: a large change waits for a click, and so does the small release after it"
fi
echo "update smoke test passed"
