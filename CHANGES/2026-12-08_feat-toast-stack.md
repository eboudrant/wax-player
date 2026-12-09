# feat: toasts that pile up and are swiped away, notifications for 30 s

## Intent
A scalable toast system: toasts stack instead of covering each other, can be swiped away, and notifications (a new
album) stay long enough to be seen.

Prompts summary:
- "I want a scalable toast system where the toast can pile up and be swiped away, with a 30s timeout"
- "how will it look?" (answered with screenshots of the stack), then "Yes, build it"

## Design
- `static/js/toasts.js` (`Toasts.show`): one stack at the bottom of the screen, newest at the bottom, just above the
  player bar and the phone's tab bar (measured, so it clears them on every screen; lower when they are hidden).
- Three toasts show; older ones fold into a "+N more" chip (drawn like the edges of cards behind) that spreads the stack
  open ("Show less" folds it again); "Clear all" when two or more are up.
- Swipe left or right, with a finger or the mouse: past a third of the width, or a flick, the toast flies off; a
  shorter drag springs back; a vertical move is left to the page's scroll; the buttons inside still work. Each toast
  also has its x.
- Timeouts: notifications (a new album, with Go to and Play) 30 s, with a thin line along the bottom showing the time
  left; feedback toasts 4 s; errors 8 s. The clocks stop while the mouse is over the stack, or while a toast is held.
- The same toast twice refreshes the one shown (its time again, back to the newest place): a new album by album, a line
  of feedback by its text.
- Escape closes the newest toast when the focus is in the stack (not otherwise: Escape closes dialogs and screens).
  Errors are announced as alerts, the rest politely; with reduced motion, no sliding and no time line.
- `toast(msg, type)` and `actionToast({...})` keep their signatures: every existing call goes through the stack.

## Changes
- `static/js/toasts.js` (new), `static/index.html` (loaded after helpers.js).
- `static/js/helpers.js`: `toast` and `actionToast` call `Toasts.show`.
- `static/js/library.js`: the new-album toast keyed by album.
- `static/styles.css`: the stack, the chip, the swipe, the time line.
- `tests/screenshots/views.spec.js`: three toast tests; `toast-new-album.png` updated (its x, its time line).

## Verification
- Screenshot tests: five toasts show three and "+2 more", spread open, Clear all; a 40 px drag springs back, a drag of
  60% of the width dismisses; the same toast twice is one; on a fake clock a feedback toast leaves after 4 s, a
  notification stays while the pointer is on it and leaves 30 s after (time under the pointer not counted). The toast
  tests run 4 times in a row on 8 workers: stable.
- The whole screenshot suite passes; `node --check`; the demo build test.
- Looked at: the stack on a laptop (folded and spread open) and on a phone (above the player bar).

## Files modified
- `static/js/toasts.js`, `static/js/helpers.js`, `static/js/library.js`, `static/index.html`, `static/styles.css`
- `tests/screenshots/views.spec.js`, `tests/screenshots/{desktop,mobile}/toast-new-album.png`
- `CHANGES/2026-12-08_feat-toast-stack.md`
