# feat: the demo's covers come quicker

**Date:** 2026-12-30
**Type:** feat

## Intent
Prompts summary: the covers of the demo take 10 to 25 seconds at a first visit; find out why, and do something about it.

## Design
- A cover comes in three steps: the Cover Art Archive says where the picture is, its store says on which server, then the picture. The first one
  took 4 seconds in the middle, the other two together less than one.
- The catalog of the demo now knows the first answer, one number for each album (`cover`), and the demo begins at the second step.
- The pictures still come from the same archive, the demo stores none, and the credit stays.
- When a number leads to nothing, because a cover was replaced there, that cover goes the old way by itself.
- Only an addition to the catalog: who reads it without the number goes on as before.

## Changes
- `demo/catalog.js`: the numbers of 353 of the 393 albums, asked for once, one after the other, until the archive said that it was enough. The
  other 40 go the old way
- `demo/demo-data.js` (`coverNear`), `demo/sw.js`: the short way, and the way back
- `tools/build_demo_catalog.py`: an album that is new in the list gets its number too; when the archive says that it is
  enough, no more is asked in that run, and nothing is lost

## Verification
- The page of the demo in a fresh browser with an empty cache, old and new in turns, three times each, on the same line. Until every cover on the
  first screen is there, in the middle: 2.7 s before (2.0 to 2.9), 1.5 s now (1.2 to 1.5). The archive's own speed changes from hour to hour: at
  another hour the first step alone took 4 seconds in the middle and 7 at worst, and the first covers of the page 10 to 25 seconds
- `tests/demo.test.js` runs the demo's worker: the short way, a number that leads to nothing, no line, a catalog without numbers

## Files modified
- `demo/catalog.js`, `demo/demo-data.js`, `demo/sw.js`, `tools/build_demo_catalog.py`, `tests/demo.test.js`, `tests/test_demo_catalog.py`, `tests/test_requests.py` (a test that failed when
  run as a release)
