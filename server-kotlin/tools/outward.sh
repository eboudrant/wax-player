#!/usr/bin/env bash
# outward.sh PROGRAM   whom does the server ask? outward.py in containers: a publisher at a public-looking address, and a listener at addresses of a home network, in networks of Docker's
# that lead nowhere. The addresses are fixed, so two of these do not run at the same time
#   PROGRAM   the finished server for this machine's Linux. Without it: Python's server beside itself
#   IMAGE     an image that is here, with python3, openssl and ffmpeg. Nothing is fetched
#   WORK      a folder for the sample music, the certificate and the logs
# It ends what it has started, and nothing else.
set -eo pipefail
HERE=$(cd "$(dirname "$0")" && pwd); ROOT=$(cd "$HERE/../.." && pwd); IMAGE=${IMAGE:?an image}; WORK=$(mkdir -p "${WORK:?a folder}" && cd "$WORK" && pwd); N=${NAME:-wax-outward}-$$
PROGRAM=${1:+$(cd "$(dirname "$1")" && pwd)/$(basename "$1")}; ours=(); nets=()
end() { [ ${#ours[@]} = 0 ] || docker rm -f "${ours[@]}" > /dev/null 2>&1 || true; [ ${#nets[@]} = 0 ] || docker network rm "${nets[@]}" > /dev/null 2>&1 || true; }
trap end EXIT
F="$WORK/outside"; rm -rf "$F"; mkdir -p "$F"; echo "nameserver 11.79.0.2" > "$F/resolv.conf"
make() { docker create --pull never --security-opt no-new-privileges --memory 1g --cpus 2 -v "$ROOT:/after:ro" -v "$WORK:/work" -v "$F/resolv.conf:/etc/resolv.conf:ro" ${PROGRAM:+-v "$PROGRAM:/program/server:ro"} \
  -e PYTHONDONTWRITEBYTECODE=1 --entrypoint python3 "$@" > /dev/null; }
net() { docker network create --internal "$@" > /dev/null; nets+=("${*: -1}"); }
docker run --rm --name "$N-make" --pull never --network none -v "$ROOT:/after:ro" -v "$WORK:/work" -e PYTHONDONTWRITEBYTECODE=1 --entrypoint python3 "$IMAGE" -B /after/server-kotlin/tools/outward.py make /work/outside
net --subnet 11.79.0.0/24 "$N"; net --subnet 10.77.0.0/16 "$N-10"; net --subnet 192.168.72.0/21 "$N-192"; net --subnet 169.254.72.0/21 "$N-169"; net --ipv6 --subnet 10.78.0.0/24 --subnet fd77::/64 "$N-fd"
ours+=("$N-publisher"); make --name "$N-publisher" --network "$N" --ip 11.79.0.2 "$IMAGE" -B /after/server-kotlin/tools/outward.py serve /work/outside; docker start "$N-publisher" > /dev/null
ours+=("$N-home"); make --name "$N-home" --network "$N-10" --ip 10.77.0.9 "$IMAGE" -B /after/server-kotlin/tools/outward.py home /work/outside
docker network connect --ip 192.168.77.9 "$N-192" "$N-home"; docker network connect --ip 169.254.77.9 "$N-169" "$N-home"; docker network connect --ip6 fd77::9 "$N-fd" "$N-home"; docker start "$N-home" > /dev/null
ours+=("$N-ask"); make --name "$N-ask" --network "$N" -w /after "$IMAGE" -B /after/server-kotlin/tools/outward.py ask /work/outside --one "python3 server.py" --two "$([ -n "$PROGRAM" ] && echo /program/server || echo python3 server.py)" --work /work
# its own addresses lie further from the listener's than the search for music players goes
docker network connect --ip 10.77.5.5 "$N-10" "$N-ask"; docker network connect --ip 192.168.73.5 "$N-192" "$N-ask"; docker network connect --ip 169.254.73.5 "$N-169" "$N-ask"; docker network connect "$N-fd" "$N-ask"
docker start -a "$N-ask"
