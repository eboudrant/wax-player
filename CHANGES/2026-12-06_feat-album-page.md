# Album detail is a full page, not a dialog

## Intent
The owner asked: "the detail page, can it be a full page, not a dialog".

## Design
- The album opens as its own view (`#album/<id>`), in place of the library, under the normal header and nav.
- Layout: a large cover beside the title, artist, chips, actions and tags; below, the tracklist with "About this
  album" and the folder path beside it on wide pages, stacked on narrow ones. The layout follows the page's own width
  (container queries), so it adapts when the queue drawer takes part of the screen.
- Opening an album adds a history entry: Back (the button, Escape or the browser's) returns where the owner came
  from (library, stats, search), and the library is scrolled back to where it was. The previous/next arrows and the
  arrow keys page through the library's current order without adding history entries. A direct link or a reload
  keeps the album open; Back then goes to the library.
- The cover picker stays a dialog over the page. The Library nav item stays active on an album page.

## Changes
- `static/index.html`: `#view-album` replaces the album dialog.
- `static/js/album.js`: page layout; `showAlbum` (push), `openAlbumPage`, `closeAlbum`, keys.
- `static/js/router.js`: album view, scroll position kept per view.
- `static/styles.css`: album page styles; dialog-only `#detail-body` rules removed.

## Verification
- Live UI at 1440px (with and without the queue drawer) and 375px: reload on `#album/<id>`, Back, arrow paging,
  Escape, and the library's scroll position restored.
- Screenshot Tests: album baselines regenerated (desktop, mobile); new test opens an album from the library and goes
  Back. All 51 pass.

## Files modified
- `static/index.html`, `static/js/album.js`, `static/js/router.js`, `static/styles.css`,
  `tests/screenshots/views.spec.js`, album screenshot baselines, `CHANGES/2026-12-06_feat-album-page.md`
