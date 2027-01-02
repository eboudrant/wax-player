#!/usr/bin/env bash
# search.sh PROGRAM   the search for players, measured: search.py in containers, in a network of Docker's that leads nowhere
#   PROGRAM, IMAGE, WORK as in tls.sh. Without PROGRAM: Python's server beside itself. It ends what it has started, and nothing else.
set -eo pipefail
HERE=$(cd "$(dirname "$0")" && pwd); ROOT=$(cd "$HERE/../.." && pwd); IMAGE=${IMAGE:?an image}; WORK=$(mkdir -p "${WORK:?a folder}" && cd "$WORK" && pwd); N=${NAME:-wax-search}-$$
PROGRAM=${1:+$(cd "$(dirname "$1")" && pwd)/$(basename "$1")}; ours=(); made=""
end() { [ ${#ours[@]} = 0 ] || docker rm -f "${ours[@]}" > /dev/null 2>&1 || true; [ -z "$made" ] || docker network rm "$N" > /dev/null 2>&1 || true; }
trap end EXIT
run() { # NAME ARGUMENTS...: a container of its own
  ours+=("$N-$1"); local name=$1; shift
  docker run -d --pull never --name "$N-$name" --network "$N" --security-opt no-new-privileges --memory 1g --cpus 2 -w /after -v "$ROOT:/after:ro" -v "$WORK:/work" \
    ${PROGRAM:+-v "$PROGRAM:/program/server:ro"} -e PYTHONDONTWRITEBYTECODE=1 --entrypoint python3 "$IMAGE" -B server-kotlin/tools/search.py "$@" > /dev/null
}
rm -rf "$WORK/players"; mkdir -p "$WORK/players" "$WORK/one" "$WORK/two"
# macvlan without a parent: a dummy interface of its own, with no way anywhere. Docker's other closed kind drops what is said to a group
docker network create -d macvlan --internal --subnet 10.77.0.0/24 "$N" > /dev/null; made=1
run players players /work/players
for only in hangs web; do run $only players /work/players --only $only; done
two="python3 server.py"; [ -z "$PROGRAM" ] || two=/program/server
run one look /work/players --name one --command "python3 server.py" --work /work/one
run two look /work/players --name two --command "$two" --work /work/two
bad=0
for name in one two; do [ "$(docker wait "$N-$name")" = 0 ] || bad=1; docker logs "$N-$name" 2>&1 | tail -12; done
[ $bad = 0 ] || { docker logs "$N-players" 2>&1 | tail -5; exit 1; }
python3 -B "$HERE/search.py" compare "$WORK/players"
