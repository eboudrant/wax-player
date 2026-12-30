# A quick swipe up or down changes the volume by 5

## Intent
A quick swipe up on the volume could set it to the maximum: it counted by distance and speed, as a swipe to the right does. That can hurt ears and speakers.

Prompts summary: up or down in steps of 5 when the swipe is fast and short.

## Design
- Up or down changes the volume by 5 at most in any quarter of a second, however far, fast or uneven the finger goes. A quick flick gives exactly 5, each one 5 more.
- One rule for every speed. Holding back only the start, or only a fast finger, left swipes of a third of a second and uneven ones that reached the maximum.
- The volume is sent while the finger moves, so nothing louder is ever given on the way and taken back. What was held back is not made up for.
- Sideways is what goes twice as far sideways as up or down, judged by the last quarter of a second: a quick slanted swipe gives 5 too. The first few points tell
  no direction, so it is held for 60 of way; a swipe that then goes sideways gets all of it, unless the finger rested meanwhile.
- With a limit under 50 set for the device it is a tenth of the limit, one at least.
- The time begins with the movement, not with the touch: a finger that rested first is held back too.
- It goes by all of the way, not by where the finger is: up and back down is not "sideways".
- Sideways (from about two and a half times as far as up or down), the mouse, the wheel, the keys and the buttons are as they were. So is slowly up or down; on a short slider, as in the bar, a middling speed gives less than
  before: 20 in a second at most.

## Changes
- `static/js/volume-swipe.js` (new): the sums, without a page. `player.js` asks it.
- `shared/cases/volume-swipe.json`: the rule for every client.
- The lab's volume page has the two new numbers to try.

## Verification
- `node --test tests/volume-swipe.test.js`: the cases, thousands of swipes of all lengths and speeds, even and uneven, and sideways against the sums from before.
- A page test sends real pointer events and looks at what the server was sent.
- Not tried with a finger on a phone yet: 250 ms and the speed of a flick are a proposal.

## Files modified
- `static/js/volume-swipe.js` (new), `static/js/player.js`, `static/index.html`, `static/lab/volume.html`, `shared/`, `CLAUDE.md`
- `tests/volume-swipe.test.js` (new), `tests/screenshots/views.spec.js`
