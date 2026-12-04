# fix: keep the player bar sharp above dialogs, and fit it on phones

**Date:** 2026-12-04
**Type:** UI fix

## Intent

With an album open, the now-playing bar sat under the dialog's blurred backdrop: blurry and unusable. It should stay
sharp, at the same level as the album dialog.

### Prompts summary

1. Reported that the player controls are blurry when an album is open; the player should not be blurry and should be at
   the same elevation as the album dialog.

## Design

- The bar moves above the dialog layer (z-index 1060; backdrop 1040, dialogs 1050), so it is never blurred and stays
  usable while an album, the queue or the device picker is open.
- Dialogs leave room for it: on desktop they stop 88 px above the bottom; on phones (full-screen dialogs that cover the
  bottom nav) the bar drops to the bottom edge and the scrolling areas end above it, so the last tracks stay reachable.
- Found while checking at phone width: the volume slider appeared on phones (the JS removed its `hidden` class, which
  overrides the desktop-only `md:flex`) and squeezed the track title to a few pixels. The JS now only toggles `md:flex`.
- An `#album/<id>` link showed "choose a device first" with a device selected: the page now loads the player state
  before opening the album.

## Changes

### `static/styles.css`
- Bar z-index, dialog spacing on desktop and phones.

### `static/js/player.js`, `static/js/init.js`
- Volume slider stays hidden on phones; player state loaded before routing.

## Verification

- In the browser at desktop width: the album dialog ends above the bar, the bar is sharp and clickable.
- At 400 px: the title gets the full width again (520 px wide at desktop width, was 24 px on a phone width), no slider.
- A linked album shows "on Evo". `node --check` clean.

## Files modified

| File | Change |
|------|--------|
| `static/styles.css` | Bar above dialogs, spacing |
| `static/js/player.js` | Volume slider desktop only |
| `static/js/init.js` | Player state before opening a linked album |
