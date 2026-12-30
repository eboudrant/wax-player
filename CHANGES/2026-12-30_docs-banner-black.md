# The banner in black

## Intent

The theme Wax is black only now, and so are the README's pictures. The picture of a shared link to the repository still showed the white page.

**Prompts summary:** Wax only in black; make the banner again to match.

## Design

- It takes the README's own pictures, as before. The text is the same.
- A black phone on a black page is hard to see. The phone and the page get a thin, lighter edge, and the phone a deeper shadow.

## Changes

- `docs/social/banner.html`: the two edges and the shadow.
- `docs/social/banner.png`: made again, 1280x640.

## Verification

- Looked at the new banner at its full size.
- `ruff`, the Python tests and a check of the documents' links.
- Not checked: how each site cuts the picture in its link previews.

## Files modified

- `docs/social/banner.html`
- `docs/social/banner.png`
- `CHANGES/2026-12-30_docs-banner-black.md`
