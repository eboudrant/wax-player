#!/usr/bin/env bash
# feeds.sh PROGRAM   podcasts with a publisher: the same in both servers? feeds.py in containers, in a network of Docker's that leads nowhere and has numbers that look public
#   PROGRAM   the finished server for this machine's Linux. Without it: Python's server beside itself, which shows that this test is right
#   IMAGE     an image that is here, with python3, openssl and ffmpeg. Nothing is fetched
#   WORK      a folder for the sample music, the certificate and the logs
# It ends what it has started, and nothing else.
set -eo pipefail
HERE=$(cd "$(dirname "$0")" && pwd); ROOT=$(cd "$HERE/../.." && pwd); IMAGE=${IMAGE:?an image}; WORK=$(mkdir -p "${WORK:?a folder}" && cd "$WORK" && pwd); N=${NAME:-wax-feeds}-$$
PROGRAM=${1:+$(cd "$(dirname "$1")" && pwd)/$(basename "$1")}; ours=(); made=""
end() { [ ${#ours[@]} = 0 ] || docker rm -f "${ours[@]}" > /dev/null 2>&1 || true; [ -z "$made" ] || docker network rm "$N" > /dev/null 2>&1 || true; }
trap end EXIT
run() { docker run --pull never --security-opt no-new-privileges --memory 1g --cpus 2 -v "$ROOT:/after:ro" -v "$WORK:/work" ${PROGRAM:+-v "$PROGRAM:/program/server:ro"} -e PYTHONDONTWRITEBYTECODE=1 --entrypoint python3 "$@"; }
rm -rf "$WORK/publisher"
run --rm --network none "$IMAGE" -B /after/server-kotlin/tools/feeds.py make /work/publisher
docker network create --internal --subnet 11.79.0.0/24 "$N" > /dev/null; made=1
ours+=("$N-publisher"); run -d --name "$N-publisher" --network "$N" --network-alias publisher.example "$IMAGE" -B /after/server-kotlin/tools/feeds.py serve /work/publisher > /dev/null
ours+=("$N-ask")
run --rm --name "$N-ask" --network "$N" -w /after "$IMAGE" -B /after/server-kotlin/tools/feeds.py ask /work/publisher --one "python3 server.py" --two "$([ -n "$PROGRAM" ] && echo /program/server || echo python3 server.py)" --work /work
