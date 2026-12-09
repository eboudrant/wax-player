# feat: full screen from the top bar on every page; no palette button on the meters

## Intent
The app looks better full screen on an iPad: the full-screen button of the Now Playing screen, everywhere. And the
meters' look is a setting, not a button on the meters.

Prompts summary:
- "the fullscreen we have on the player, I want it everywhere, the app looks better fullscreen on ipad"
- Of the two options offered (a full-screen button everywhere; installing wax-player as a Home Screen app), "1"
- "remove the theme shortcut on vu meter"

## Design
- `FullScreen` (helpers.js): one toggle for the whole app, used by a new button in the top bar (every page) and the Now
  Playing screen's; both show the same state (icon, "Exit full screen", aria-pressed) through `[data-fullscreen]`. The
  app is one page with routes in the address, so full screen stays on from page to page; closing Now Playing no
  longer leaves it. Safari's prefixed API (webkitRequestFullscreen, on iPad) counts too; where the browser has none (an
  iPhone) the buttons are hidden. A browser enters full screen only from a click.
- On a phone (under 640 px) the top bar has no room for it (the logo would wrap): only the Now Playing screen's button.
- The palette button on the meters is gone, with its code (`cycleTheme`, the optimistic look); the look is chosen per
  device in Settings > Devices > Meters, as before.

## Changes
- `static/js/helpers.js`: `FullScreen`, `toggleFullscreen()`.
- `static/js/nowplaying.js`: uses it; the palette button and `cycleTheme` removed.
- `static/index.html`: the top bar's button; the meters' palette button removed.
- `static/styles.css`: `.top-icon-btn`; the palette button's styles removed.
- `static/js/settings.js`, `README.md`, `CLAUDE.md`: no palette button.
- `tests/screenshots/views.spec.js`: the full-screen test; the palette test removed; screenshots with the top bar's
  button (and the meters without the palette).

## Verification
- Screenshot test: the top bar's button enters full screen; another page keeps it; the Now Playing screen's button shows
  the same state; closing Now Playing keeps it; the button leaves it; on a phone the top bar has none. Run 3 times:
  stable.
- The whole screenshot suite passes; `node --check`.

## Files modified
- `static/js/helpers.js`, `static/js/nowplaying.js`, `static/js/settings.js`, `static/index.html`, `static/styles.css`
- `tests/screenshots/views.spec.js`, `tests/screenshots/{desktop,mobile}/*.png`
- `README.md`, `CLAUDE.md`, `CHANGES/2026-12-08_feat-fullscreen-everywhere.md`
