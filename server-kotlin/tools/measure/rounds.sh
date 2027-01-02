#!/bin/bash
# Python and the Kotlin build measured in turns, A B A B, m and l, about 20 minutes, and 10 more the first time (the library, kept in $WAX_KEPT).
#   rounds.sh <python's server.py> <the program file> <its WAX_ROOT>
# Before it: CORES=0,1 the server's two processors. SIZES="m l". MINUTES=35 for all: a size that would not fit any more is left out, and said
set -euo pipefail
here=$(dirname "$(realpath "$0")"); py=$1 ko=$2 root=$3
export WAX_PERF=${WAX_KEPT:?}/perf PYTHONDONTWRITEBYTECODE=1
mkdir -p "$WAX_PERF"; rm -rf "$WAX_PERF/results" "$WAX_PERF"/run-* "$WAX_PERF"/first-*
# another way to make the library: made anew
mark=$(cat "$here/data.py" "$here/make_library.py" | sha256sum); [ "$(cat "$WAX_PERF/made-by" 2>/dev/null)" = "$mark" ] || { rm -rf "$WAX_PERF/lib" "$WAX_PERF/data"; echo "$mark" >"$WAX_PERF/made-by"; }
python3 "$here/data.py" m 1300 -- python3 "$py"
python3 "$here/data.py" l -- python3 "$py"
cores=${CORES:-0,1} took=0
for size in ${SIZES:-m l}; do
  # as long as the size before, and a half more: the large library is slower
  if (( SECONDS + (took ? took * 3 / 2 : 480) > ${MINUTES:-35} * 60 )); then echo "=== $size left out: no time for it in this job ($((SECONDS / 60)) minutes gone)"; continue; fi
  from=$SECONDS
  for n in 1 2; do
    python3 "$here/measure.py" "python-$n" $size --cores "$cores" -- python3 "$py"
    python3 "$here/measure.py" "kotlin-$n" $size --cores "$cores" --env WAX_ROOT="$root" -- "$ko"
  done
  echo "=== $size"
  python3 "$here/compare.py" "$WAX_PERF"/results/python-{1,2}-$size.json -- "$WAX_PERF"/results/kotlin-{1,2}-$size.json
  took=$((SECONDS - from)); echo "=== $size took $took s"
done
# what came back is text only: the whole numbers, one line for each file
echo "=== all"; for f in "$WAX_PERF"/results/*.json; do echo "$(basename "$f") $(python3 -c 'import json,sys; print(json.dumps(json.load(open(sys.argv[1])),separators=(",",":")))' "$f")"; done
