#!/bin/sh
# An episode's waveform with the image's own ffmpeg (server/episodewave.py): its options are the walls around a stranger's file, and another version may know
# others. And how long it takes on a slow machine: two hours of sound with half a processor. Used by docker-smoke-all.sh
set -eu
IMAGE="${1:-wax-player:smoke}"
HERE="$(cd "$(dirname "$0")/.." && pwd)"

docker run --rm --entrypoint ffmpeg "$IMAGE" -hide_banner -version | head -1
docker run --rm --entrypoint python3 -v "$HERE:/repo:ro" -w /repo/tests -e PYTHONPATH=/repo -e PYTHONDONTWRITEBYTECODE=1 "$IMAGE" -m unittest test_episodewave
echo "ok: the outline of an episode"

docker run --rm -i --cpus 0.5 --memory 512m --entrypoint python3 -v "$HERE:/repo:ro" -w /repo -e PYTHONDONTWRITEBYTECODE=1 "$IMAGE" - <<'PY'
import pathlib, resource, subprocess, sys, time
sys.path.insert(0, "/repo")
from server import episodewave
one, long = pathlib.Path("/tmp/one.mp3"), pathlib.Path("/tmp/long.mp3")
subprocess.run(["ffmpeg", "-v", "error", "-f", "lavfi", "-i", "anoisesrc=d=60:a=0.3", "-ac", "2", "-b:a", "128k", str(one)], check=True)
long.write_bytes(one.read_bytes() * 120)
began = time.monotonic()
seconds, points = episodewave._measure(episodewave._Job(1), long, "audio/mpeg")
took = time.monotonic() - began
assert abs(seconds - 7200) < 30 and len(points) == 1000 and took < 300, (seconds, len(points), took)
print(f"ok: {seconds / 60:.0f} minutes, {long.stat().st_size // 1_000_000} MB, read in {took:.0f} s, {resource.getrusage(resource.RUSAGE_CHILDREN).ru_maxrss // 1024} MB of memory at most")
PY
