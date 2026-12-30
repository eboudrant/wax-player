# feat: the title with the icon's letters

## Intent
Prompts summary: "I wonder if we could have a variant where Wax on app title uses the Wax on logo"; "maybe the X and the P need to be closer"; "Yes, all but Pixel".

## Design
- In the title at the top, "Wax" is the icon's lettering, "Player" stays text in the theme's own font. Both have the colour of the title.
- Every theme but Pixel, whose square letters it does not suit. A theme says so with `--wx-title-letters`, `--wx-title-word` and `--wx-title-room`.
- The drawing is in the page itself, so the title is there at once. It grows with the title's text, and the bar keeps its height.
- A screen reader says "Wax Player", once. A tap does what it did.

**What a user sees:** the icon's letters at the top of the page.

## Changes
- `tools/icon/title.svg`: the drawing; `static/index.html` and the component lab have it, and a test compares them
- `static/styles.css`: its size and place, and what Pixel shows instead

## Verification
- A test for the drawing, a page test for each theme (what shows, the name, the bar's height), the pictures made again
- Looked at in the five themes on a phone, with larger text, and on a desktop

## Files modified
- `static/index.html`, `static/styles.css`, `static/lab/themes.html`, `tools/icon/title.svg`, `tools/icon_files.py`, `tests/test_icon.py`, `tests/screenshots/`, `CLAUDE.md`
