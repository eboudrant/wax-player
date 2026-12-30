#!/bin/sh
# The page tests in their container (Dockerfile.test), with this checkout's code: sh tests/screenshots/run.sh [playwright's options]
# PART=3/8: that part of the tests only, its report in test-results/report-3.json. Dealt like cards, one after the other: Playwright's own
# --shard cuts the list in order, and one machine got mostly tests that are skipped on its screen size, another all the heavy pages.
# Only tests/screenshots can be written (--update-snapshots) and test-results (the pictures that differ).
set -eu
cd "$(dirname "$0")/../.."
mkdir -p test-results
PART="${PART:-}"
# No network: a page that needs another site for its look fails here
exec docker run --rm --network none ${CI:+-e CI=true} -e PART="$PART" -e PLAYWRIGHT_JSON_OUTPUT_NAME="/app/test-results/report${PART:+-${PART%/*}}.json" \
  -v "$PWD/static:/app/static:ro" -v "$PWD/server:/app/server:ro" -v "$PWD/server.py:/app/server.py:ro" -v "$PWD/demo:/app/demo:ro" \
  -v "$PWD/tools/page_style.js:/app/tools/page_style.js:ro" \
  -v "$PWD/playwright.config.js:/app/playwright.config.js:ro" -v "$PWD/tests/screenshots:/app/tests/screenshots" \
  -v "$PWD/test-results:/app/test-results" waxplayer-test sh -c '
    set -eu
    if [ -n "$PART" ]; then
      npx playwright test --list --reporter=list | grep "^  \[" > /tmp/all
      awk -v part="${PART%/*}" -v of="${PART#*/}" "NR % of == part % of" /tmp/all > /tmp/part
      echo "part $PART: $(wc -l < /tmp/part) of $(wc -l < /tmp/all) tests"
      # a test that cannot be found again by its name would be left out without a word
      dealt=$(wc -l < /tmp/part); found=$(npx playwright test --list --reporter=list --test-list /tmp/part | grep -c "^  \[") || true
      [ "$dealt" -gt 0 ] && [ "$found" -eq "$dealt" ] || { echo "only $found of the $dealt tests of this part were found again"; exit 1; }
      set -- --test-list /tmp/part "$@"
    fi
    exec npx playwright test "$@"' sh "$@"
