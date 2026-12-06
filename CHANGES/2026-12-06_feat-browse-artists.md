# feat: browse the library by artist

**Date:** 2026-12-06
**Type:** Feature

## Intent

Browse the library by artist, next to genres, tags and folders.

### Prompts summary

1. Asked to be able to browse the library by artist too.

## Design

- An **Artists** tab after Albums (`#library/artists`), built in the browser from the album list like Genres: no new API,
  so the demo site gets it too.
- Artists are album artists, matched case-insensitively. Cards are round portraits made of the artist's covers (up to
  four), in a denser grid than genres, since a library has many more artists. Sorted A to Z by default, with "The",
  "A", "Les" and the like ignored ("The Prodigy" under P); "Most albums" is the other order. The choice is kept apart
  from the genre and tag order.
- An artist's page (`#library/artists/<name>`) shows "N albums · M tracks" and their albums in the usual grid, with the
  usual sorts (by default the artist sort, which reads as release order). Names with a slash (AC/DC) are encoded.
- The artist name on an album page links to the artist's page.
- Six tabs fit a phone screen: the tab spacing is a little tighter below the `md` width.

## Changes

### `static/js/browse.js`
- `artists` mode, `artistKey`, `artistHash`, `_sortName`, artist cards and page, `artistSort`.

### `static/index.html`, `static/styles.css`
- Artists tab, tighter tab spacing on phones; `.browse-card-round`.

### `static/js/album.js`
- Artist name is a link to the artist's page.

### Tests
- Screenshot tests "artists" (list, then an artist's page) and "album page links to its artist". Library images changed
  only by the new tab.

### `README.md`
- Features mention browsing by artist.

## Verification

- On the owner's library (live server, UI files reloaded): the Artists tab lists every album artist; an artist with
  61 albums opens with all of them; a name with slashes opens from its album page with its one album.
- Screenshot baselines regenerated and reviewed (phone and desktop), JavaScript syntax check.

## Files modified

- `static/js/browse.js`
- `static/js/album.js`
- `static/index.html`
- `static/styles.css`
- `tests/screenshots/views.spec.js`
- `tests/screenshots/{mobile,desktop}/*.png`
- `README.md`
- `CHANGES/2026-12-06_feat-browse-artists.md`
