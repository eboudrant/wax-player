# The banner shows invented albums and says "soon"

## Intent

The demo and the README's pictures have invented names now. The picture of a shared link to the repository still showed the pictures from before.

**Prompts summary:** make the banner again with the new pictures, and say that iOS and Android come soon.

## Design

- The banner travels alone, without the README beside it, so it says itself that the apps are not here yet: "iOS and Android soon".
- It takes the README's own pictures, as before. The layout is the same.

## Changes

- `docs/social/banner.html`: the second label.
- `docs/social/banner.png`: made again, 1280x640.

## Verification

- Looked at the new banner at its full size.
- `ruff`, the Python tests and a check of the documents' links.
- Not checked: how each site cuts the picture in its link previews.

## Files modified

- `docs/social/banner.html`
- `docs/social/banner.png`
- `CHANGES/2026-12-30_docs-banner-invented-names.md`
