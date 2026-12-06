# Up next opens as a drawer from the right

## Intent
The owner asked: "let's work on UX ... can the playlist be a drawer from the right?"

## Design
- The Up next list was a centered dialog. It is now a drawer that slides in from the right, under the player bar,
  which stays usable over it.
- Wide screens (1024px and up): the drawer sits beside the page, which makes room for it (the library grid reflows),
  so the owner can keep browsing and queueing with the list in view. No dimmed backdrop. Dialogs (album, device
  picker) centre in the space left of it. An open drawer is remembered across reloads.
- Smaller screens: the drawer covers the page (full width on phones) with a dimmed backdrop; a tap outside closes it.
  On phones the player bar drops to the bottom edge while it is open, since the drawer covers the bottom nav.
- The queue button toggles it and is highlighted while it is open; Escape closes it once no dialog is open on top.

## Changes
- `static/index.html`: `#queue-drawer` and `#queue-scrim` replace the queue dialog; the queue button toggles it.
- `static/styles.css`: drawer, backdrop, page room on wide screens, list padding above the player bar.
- `static/js/player.js`: `toggleQueue`, `closeQueue`, `queueIsOpen`, remembered state, Escape.

## Verification
- In the live UI at 1440px: the library shrinks to 4 columns beside the drawer; at 375px the drawer covers the
  screen with the backdrop and the bar at the bottom edge.
- Screenshot Tests: `queue.png` regenerated (desktop and mobile); the test also checks `aria-expanded` and that Escape
  closes the drawer. All 49 pass.

## Files modified
- `static/index.html`, `static/styles.css`, `static/js/player.js`, `tests/screenshots/views.spec.js`,
  `tests/screenshots/desktop/queue.png`, `tests/screenshots/mobile/queue.png`, `CHANGES/2026-12-05_feat-queue-drawer.md`
