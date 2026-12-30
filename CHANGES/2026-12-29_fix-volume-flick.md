# A quick swipe up or down changes the volume by 5

## Intent
A quick swipe up on the volume could set it to the maximum: it counted by distance and speed, as a swipe to the right does. That can hurt ears and speakers.

Prompts summary: up or down in steps of 5 when the swipe is fast and short.

## Design
- What goes further up or down than sideways changes the volume by 5 of 100 at most in its first 250 ms. A quick flick gives exactly 5, each one 5 more.
- The volume is sent while the finger moves, so nothing louder is ever given on the way and taken back.
- A finger that stays down goes on from there as before; what was held back is not made up for.
- With a limit set for the device it is 5 % of the limit, one step at least.
- The time begins with the movement, not with the touch: a finger that rested first is held back too.
- By all of the way, not by where the finger is: up and back down is not "sideways".
- Sideways, the mouse, the wheel, the keys and the buttons are as they were.

## Changes
- `static/js/volume-swipe.js` (new): the sums, without a page. `player.js` asks it.
- `shared/cases/volume-swipe.json`: the rule for every client.
- The lab's volume page has the two new numbers to try.

## Verification
- `node --test tests/volume-swipe.test.js`: the cases, some thousand swipes of all lengths and speeds, and sideways against the sums from before.
- A page test sends real pointer events and looks at what the server was sent.
- Not tried with a finger on a phone yet: 250 ms and the speed of a flick are a proposal.

## Files modified
- `static/js/volume-swipe.js` (new), `static/js/player.js`, `static/index.html`, `static/lab/volume.html`, `shared/`, `CLAUDE.md`
- `tests/volume-swipe.test.js` (new), `tests/screenshots/views.spec.js`
