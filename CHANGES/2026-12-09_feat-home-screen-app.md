# feat: wax-player as a Home Screen app; in full screen, only the button leaves it

## Intent
On an iPad, scrolling back to the top of a page left full screen: Safari's own pull-down gesture, which a page cannot
tune. A Home Screen app has no browser bars and nothing to swipe out of.

Prompts summary:
- "the swipe to exit full screen is too sensitive, scroll up and it'll exit full screen"
- Of the two ways offered (a Home Screen app; a scroll fix in Safari's full screen), "Yes, Home Screen app"
- "also I don't want swipe to exit fullscreen mode if that's possible, just the button"

## Design
- `static/manifest.webmanifest` (standalone, the app's dark colours, start at the library) and an app icon: the record
  label on the app's background (`static/icon.svg`, PNGs at 180, 192 and 512 made from it with `sips`, the 512 maskable).
  The apple-touch-icon was the SVG logo, which iOS does not use for the Home Screen: now the 180 PNG.
- Opened from the Home Screen (`navigator.standalone`, `display-mode: standalone`) there is no full screen to enter:
  the full-screen buttons are hidden.
- In the app the status bar is translucent: the top bar pads for it, the player bar and the phone's tab bar for the
  home bar (`env(safe-area-inset-*)`).
- In a browser's full screen, a pull down where nothing above can scroll up (the top of the page) is held, so Safari's
  gesture does not leave full screen; a list or the page still scrolls back up, a slider still slides. Safari may still
  have the last word on some versions: not tried on an iPad from here.
- The server sends `.webmanifest` as `application/manifest+json`.

## Changes
- `static/manifest.webmanifest`, `static/icon.svg`, `static/icons/icon-{180,192,512}.png` (new).
- `static/index.html`: the manifest, the PNG touch icon, the top bar's safe area.
- `static/js/helpers.js`: `FullScreen` hides its buttons in the Home Screen app; the pull-down hold.
- `static/styles.css`: the bottom bars' safe areas.
- `server/handler.py`: the manifest's MIME type.
- `tests/test_library.py`, `tests/screenshots/views.spec.js`; `README.md`, `skills/install-wax-player/SKILL.md`, `CLAUDE.md`.

## Verification
- `tests/test_library.py`: the manifest is served as `application/manifest+json`, standalone, from the library, and
  every icon it names is there; the 180 PNG icon.
- Screenshot tests: from the Home Screen (iOS's `navigator.standalone`) no full-screen button, on the page or on Now
  Playing; in full screen a pull down at the top is held, a scroll down is not, a pull down on a scrolled page is not.
- The whole suite passes, no screenshot changed.

## Files modified
- `static/manifest.webmanifest`, `static/icon.svg`, `static/icons/*.png`, `static/index.html`, `static/js/helpers.js`, `static/styles.css`
- `server/handler.py`, `tests/test_library.py`, `tests/screenshots/views.spec.js`
- `README.md`, `skills/install-wax-player/SKILL.md`, `CLAUDE.md`, `CHANGES/2026-12-09_feat-home-screen-app.md`
