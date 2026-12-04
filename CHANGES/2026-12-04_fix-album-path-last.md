# fix: show the album folder path last on the album page

**Date:** 2026-12-04
**Type:** UI fix

## Intent

The folder path sat right under the artist and pushed the Play button and the tracklist down. It belongs at the end.

### Prompts summary

1. After seeing the path on the album page, asked for it to be displayed last on the page.

## Design

Same block (full path, selectable, copy button), moved after the tracklist. Nothing else changes.

## Changes

### `static/js/album.js`
- Path block moved below the tracklist.

## Verification

- `node --check` clean; the page renders cover, title, artist, Play, chips, tracklist, then the path.

## Files modified

| File | Change |
|------|--------|
| `static/js/album.js` | Path block last |
| `CHANGES/2026-12-04_fix-album-path-last.md` | This note |
