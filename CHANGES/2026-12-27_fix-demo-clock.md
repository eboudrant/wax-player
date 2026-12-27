# The demo's clock goes at the speed of the music

## Intent
In the demo the needles of the VU meters could be seconds off. **Prompts summary:** the demo divides its time by 1000 twice.

## Design
- `now()` in `demo/fake-api.js` is in seconds already. `server_time` and the time of the precise position divided it once more, so to the page the server's clock almost stood still.
- wax-player itself is not affected: both are `time.time()` there.

## Changes
- `demo/fake-api.js`: both are `now()`. `shared/examples/player.json` is made from it, and has a real time now.

## Verification
- `tests/demo.test.js`: ten seconds later both are ten seconds more. It fails without the change.

## Files modified
- `demo/fake-api.js`, `shared/examples/player.json`, `tests/demo.test.js`
