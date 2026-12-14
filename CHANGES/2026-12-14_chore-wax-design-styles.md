# chore: every colour of styles.css reads a wax-design token; a test forbids raw colours

## Intent
Second step of the wax-design design system (`docs/design-system.md`): one place to change the colours, so a theme can
change the whole app.

Prompts summary:
- "refactor all the ui code ... to extract a design system. I'd like to be easier to update the design", then
  "as a spike let's add wax-design to wax-player ... blue glow will be the first theme, theme is global".

## Design
`styles.css` had 212 hex colours and 97 `rgba()`, each written per rule (`#fddcb1` 65 times, also as
`rgba(253, 220, 177, x)`). Each one becomes its role: `#fddcb1` is `rgb(var(--wx-primary))`,
`rgba(0, 0, 0, 0.6)` is `rgb(var(--wx-scrim) / 0.6)`, the same pixels. The old short names (`--accent`, `--muted`...)
are gone.
New roles for what had no name: `on-scrim` (white on covers), `danger-soft`, `danger-strong`, `on-danger`.
The app's own components that need a colour of their own get component tokens at the top of `styles.css`
(`--wx-chart-finished`, `--wx-chart-skipped`, `--wx-chart-stopped`, `--wx-chart-hover`, `--wx-scrim-deep`,
`--wx-nav-shadow`), pointing at new palette entries in `tokens.css`. The bottom nav's Tailwind shadow with a
colour inside moves to `#bottom-nav` in `styles.css`. Masks keep their colour as `black` (only its alpha counts).
The Blue glow rules are left as they are, between markers: they become a theme file in a later PR.
`tests/test_design_tokens.py` fails on any hex or numeric `rgb()` in `styles.css`, `index.html` and `static/js/`
(outside the Blue glow block, the `theme-color` meta, and the two canvas files converted next), and on a `var(--wx-...)`
that no file defines.

## Changes
- `static/styles.css`: colours on tokens; component tokens block; `#bottom-nav` shadow; Blue glow markers.
- `static/wax-design/tokens.css`: palette entries and roles listed above.
- `static/index.html`: the bottom nav's shadow class removed (now in styles.css).
- `tests/test_design_tokens.py`: new.

## Verification
- The test finds all 309 colours in the old `styles.css`, none in the new one.
- Screenshot tests (Docker, `maxDiffPixels: 0` by default): all pass with no new or changed PNG.
- Python suite, ruff format and check clean.

## Files modified
- `static/styles.css`, `static/wax-design/tokens.css`, `static/index.html`
- `tests/test_design_tokens.py`
- `CHANGES/2026-12-14_chore-wax-design-styles.md`
