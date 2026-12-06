# feat: demo site with about 400 real albums and their covers

**Date:** 2026-12-06
**Type:** Feature

## Intent

The demo's 12 invented albums did not show what wax-player is like with a real collection.

### Prompts summary

1. Asked for much more data in the demo, suggesting a random Discogs collection.
2. A stranger's Discogs collection was ruled out (personal data, Discogs API terms, copyrighted covers in the repo);
   the owner chose about 400 well-known albums, real covers, every genre, nothing niche.
3. Asked not to have to refresh the demo collection on every change.

## Design

- **The list**: `demo/albums.txt`, "Genre | Artist | Album", 393 classics across 19 genres.
- **Resolved once on MusicBrainz** by `tools/build_demo_catalog.py` into `demo/catalog.js` (committed): release group,
  first release date, tags, and the track list of one official release that has a front cover (the usual track
  count first, then not a deluxe or anniversary edition, then CD or digital, then the earliest). MusicBrainz data is
  CC0. The script is polite (one request a second, project User-Agent), retries refused requests, saves its progress
  every 10 albums, and is incremental: a later run only looks up new lines. Matching requires the artist to be
  credited (classical albums credit "composer; performer") and prefers an album over a single of the same name.
  Lines that found no good match were removed from the list.
- **No refresh needed**: the catalog is a committed file. UI changes republish the demo without touching
  MusicBrainz; only editing `albums.txt` needs the script, and only for the new lines.
- **Covers are never stored**: the demo answers `/art/<hash>` with a redirect to the release's front cover on the
  Cover Art Archive (250 or 500 px), so the repo holds only MusicBrainz ids. The banner credits MusicBrainz and the
  Cover Art Archive. The screenshot tests and the README images keep the invented data.
- **The listener is invented and seeded** (`demo/demo-data.js`), the same for every visitor: file formats (mostly
  FLAC 16/44.1, some hi-res, MP3, AIFF, WAV), folders by genre, dates added over three years, tags, likes, and 2,600
  plays over two years favouring a few albums. Album info shows the release date, MusicBrainz tags and link.
  The queue starts with the most played album.
- **Fake API** (`demo/fake-api.js`) works with either dataset: tracks indexed per album, listening statistics
  computed from the play history (with the 7 and 30 day filters), cover candidates per album, a different waveform
  per track. A visitor's saved state is dropped when the collection changes.

## Changes

### `demo/albums.txt`, `demo/catalog.js`, `tools/build_demo_catalog.py` (new)
- The list, the resolved catalog, the script.

### `demo/demo-data.js` (new), `demo/fake-api.js`, `demo/sw.js`, `demo/banner.js`, `demo/build.py`
- Dataset from the catalog; computed stats; covers redirected to the Cover Art Archive; credits.

### Tests
- `tests/demo.test.js`: the dataset builder (seeded, disc numbering, cover URLs, history, stats, start queue).
- `tests/test_demo_build.py`: the new files are in the site.

### `README.md`, `CLAUDE.md`
- The demo and how its collection is made.

## Verification

- 393 albums, 4,486 tracks; the dataset and its stats build in a few milliseconds in Node.
- The built site served under `/wax-player/`: 393 albums with real covers, tags, likes, the player starting on The
  Köln Concert.
- `node --test tests/demo.test.js`, unit tests, ruff, bandit.

## Files modified

- `demo/albums.txt`
- `demo/catalog.js`
- `demo/demo-data.js`
- `demo/fake-api.js`
- `demo/sw.js`
- `demo/banner.js`
- `demo/build.py`
- `tools/build_demo_catalog.py`
- `tests/demo.test.js`
- `tests/test_demo_build.py`
- `README.md`
- `CLAUDE.md`
- `CHANGES/2026-12-06_feat-demo-catalog.md`
