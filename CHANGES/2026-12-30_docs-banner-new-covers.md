# The banner shows the demo's albums

## Intent

The picture of a shared link to the repository still showed an invented album from the page tests. The README and the demo have new pictures now.

**Prompts summary:** use the same artwork in the screenshots, the demo and the banner.

## Design

- The banner takes the README's own pictures, `docs/pictures/album.png` and `docs/pictures/now-playing.png`. When those are taken again, the banner can be made again from them.
- Text, labels and layout stay as they were.

## Changes

- `docs/social/banner.html` leads to the two pictures.
- `docs/social/banner.png` is made again, 1280x640.

## Verification

- Looked at the new banner at its full size.
- `ruff`, the Python tests and a check of the documents' links.
- Not checked: how each site cuts the picture in its link previews.

## Files modified

- `docs/social/banner.html`
- `docs/social/banner.png`
- `CHANGES/2026-12-30_docs-banner-new-covers.md`
