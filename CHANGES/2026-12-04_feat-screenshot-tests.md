# feat: screenshot tests with fake data, as in More'Wax

**Date:** 2026-12-04
**Type:** Tests / CI

## Intent

Add the last More'Wax check, Screenshot Tests, so UI changes are caught visually. No real library content may end up in
the public repo: fake data only.

### Prompts summary

1. Asked whether screenshot tests were coming; if data is needed, use Bandcamp albums only, or better, fake data.

## Design

- Same setup as More'Wax: Playwright 1.59.1 in its pinned Docker image (`Dockerfile.test`), so rendering is identical
  on macOS and Linux CI; snapshots per project (`mobile` 390x844 with touch, `desktop` 1280x800), zero pixel tolerance,
  animations and caret disabled, UTC, en-US, a fixed clock.
- **Fake data only:** the whole API is mocked with `page.route()` (`tests/screenshots/fixtures.js`): 12 invented albums
  and artists, invented tracks, an invented "About this album" text, two invented Cambridge devices, a queue, stats and
  folders. Covers are generated SVG gradients. The real server only serves the UI files (no music folder, no device
  discovery, no online lookups).
- Views: library grid, wall (desktop), tag filter, track search, album page, About this album, device picker, Up next,
  Stats, Settings; plus checks without screenshots (nothing playing, compilation track artists).
- CI job **Screenshot Tests** builds the image and runs the tests; on failure the diff images are uploaded as an
  artifact. `.dockerignore` keeps local data (library, `user.db`) out of every image.

## Changes

- `playwright.config.js`, `package.json`, `Dockerfile.test`, `.dockerignore` (new); `tests/screenshots/` (specs,
  fixtures, 19 baseline PNGs); `.github/workflows/ci.yml` (job); `.gitignore`; `README.md`, `CLAUDE.md` (how to update).

## Verification

- In Docker: 23 passed, 1 skipped (the wall on mobile); two more runs against the baselines are pixel-identical.
- Baselines reviewed: library grid with the now-playing bar (desktop), album page with About this album (mobile).

## Files modified

| File | Change |
|------|--------|
| `playwright.config.js`, `package.json`, `Dockerfile.test`, `.dockerignore` | Playwright setup |
| `tests/screenshots/*` | Specs, fake data, baselines |
| `.github/workflows/ci.yml` | Screenshot Tests job |
| `.gitignore`, `README.md`, `CLAUDE.md` | Ignores, docs |
