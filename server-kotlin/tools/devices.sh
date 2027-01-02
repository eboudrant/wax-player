#!/usr/bin/env bash
# devices.sh PROGRAM [PARTS]   a player with a standby and other sources, albums that are there twice, the test of a device: the same in both servers? devices.py in a container without a network
#   PROGRAM   the finished server for this machine's Linux. Without it, or as "": Python's server beside itself
#   PARTS     "standby source remove devicetest calibration", all of them when it is missing
#   IMAGE     an image that is here, with python3 and ffmpeg. Nothing is fetched
# NET_ADMIN: for the addresses of the fake players, in the container's own network, which has no way out.
# It ends what it has started, and nothing else.
set -eo pipefail
HERE=$(cd "$(dirname "$0")" && pwd); ROOT=$(cd "$HERE/../.." && pwd); IMAGE=${IMAGE:?an image}
PROGRAM=${1:+$(cd "$(dirname "$1")" && pwd)/$(basename "$1")}
exec docker run --rm --name "${NAME:-wax-devices}-$$" --pull never --network none --read-only --cap-drop ALL --cap-add NET_ADMIN --security-opt no-new-privileges --user 0:0 --memory 2g --cpus "${CPUS:-2}" \
  --tmpfs /tmp:mode=1777,exec -e HOME=/tmp -e PYTHONDONTWRITEBYTECODE=1 -v "$ROOT:/after:ro" ${PROGRAM:+-v "$PROGRAM:/program/server:ro"} -w /after --entrypoint python3 "$IMAGE" \
  -B /after/server-kotlin/tools/devices.py --one "python3 server.py" --two "$([ -n "$PROGRAM" ] && echo /program/server || echo python3 server.py)" --work /tmp/wax ${2:+--parts "$2"}
