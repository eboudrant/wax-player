#!/bin/sh
# A release's zip and the folder its image is built from, before anything is signed: release.yml, in the job that tries it on arm64 and in the one that publishes.
#   tools/pack_release.sh VERSION KIND LAST_TAG OUT [PROGRAMS]     OUT/files: the zip and release.json. OUT/image: the same files, and what the image needs beside them
# LAST_TAG: the release before this one, whose last large change is carried along (docs/auto-update.md). Empty for the first of a repository: tools/last-release/.
# PROGRAMS: the folder with the Kotlin server's programs (make_release.py --programs). GH_TOKEN: to read that release
set -eu
VERSION=$1 KIND=$2 LAST_TAG=$3 OUT=$4 PROGRAMS=${5:-}
HERE=$(cd "$(dirname "$0")" && pwd)
mkdir -p "$OUT/previous"
if [ -n "$LAST_TAG" ]; then
  gh release download "$LAST_TAG" --pattern "release.json*" --dir "$OUT/previous" --clobber
else
  cp "$HERE"/last-release/release.json* "$OUT/previous/"
fi
set -- "$VERSION" "$OUT/files" --kind "$KIND" --previous "$OUT/previous" --unsigned
[ -z "$PROGRAMS" ] || set -- "$@" --programs "$PROGRAMS"
python3 "$HERE/make_release.py" "$@"
python3 "$HERE/make_release.py" "$VERSION" "$OUT/files" --image "$OUT/image"
