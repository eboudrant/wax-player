#!/usr/bin/env bash
# tls.sh PROGRAM   whom does the server believe on a secured line? tls.py in containers, in a network of Docker's that leads nowhere and has numbers that look public
#   PROGRAM   the finished server for this machine's Linux. Without it: Python's server beside itself, which shows that this test is right
#   IMAGE     an image that is here, with python3, openssl and ffmpeg. Nothing is fetched
#   WORK      a folder for the sample music, the certificates and the logs
# It ends what it has started, and nothing else.
set -eo pipefail
HERE=$(cd "$(dirname "$0")" && pwd); ROOT=$(cd "$HERE/../.." && pwd); IMAGE=${IMAGE:?an image}; WORK=$(mkdir -p "${WORK:?a folder}" && cd "$WORK" && pwd); N=${NAME:-wax-tls}-$$
PROGRAM=${1:+$(cd "$(dirname "$1")" && pwd)/$(basename "$1")}; ours=(); made=""
end() { [ ${#ours[@]} = 0 ] || docker rm -f "${ours[@]}" > /dev/null 2>&1 || true; [ -z "$made" ] || docker network rm "$N" > /dev/null 2>&1 || true; }
trap end EXIT
run() { docker run --pull never --security-opt no-new-privileges --memory 1g --cpus 2 -v "$ROOT:/after:ro" -v "$WORK:/work" ${PROGRAM:+-v "$PROGRAM:/program/server:ro"} -e PYTHONDONTWRITEBYTECODE=1 --entrypoint python3 "$@"; }
rm -rf "$WORK/certificates"
run --rm --network none "$IMAGE" -B /after/server-kotlin/tools/tls.py make /work/certificates
names=$(python3 -B - "$HERE/tls.py" <<'P'
import importlib.util, sys
s = importlib.util.spec_from_file_location("tls", sys.argv[1]); m = importlib.util.module_from_spec(s); s.loader.exec_module(m)
print(" ".join(f"--network-alias {m.name(x)}" for x in (*m.GOOD, *m.BAD))); print(" ".join(m.name(x) for x in m.OTHER))
P
)
docker network create --internal --subnet 11.78.0.0/24 "$N" > /dev/null; made=1
# shellcheck disable=SC2046 # words of their own
ours+=("$N-all"); run -d --name "$N-all" --network "$N" $(echo "$names" | head -1) "$IMAGE" -B /after/server-kotlin/tools/tls.py serve /work/certificates > /dev/null
for only in $(echo "$names" | tail -1); do ours+=("$N-${only%%.*}"); run -d --name "$N-${only%%.*}" --network "$N" --network-alias "$only" "$IMAGE" -B /after/server-kotlin/tools/tls.py serve /work/certificates --only "${only%%.*}" > /dev/null; done
ours+=("$N-ask")
run --rm --name "$N-ask" --network "$N" -w /after "$IMAGE" -B /after/server-kotlin/tools/tls.py ask /work/certificates --one "python3 server.py" --two "$([ -n "$PROGRAM" ] && echo /program/server || echo python3 server.py)" --work /work
