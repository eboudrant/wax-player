# chore: the type scale as wax-design tokens

## Intent
First of two steps to make the typography changeable in one place: every text size of the app on one scale, ready for
fonts per theme and a text-size setting (next PR).

Prompts summary:
- "btw I'd like to be able to update typography", then, after the plan, "Yes, build it" and "and implements it".

## Design
- `tokens.css`: a type scale, `--wx-text-4xs` (9px) to `--wx-text-6xl` (60px) with Tailwind's line heights
  (`--wx-leading-*`), each times `--wx-text-scale` (1 for now). `--wx-font-mono` joins the font roles.
- The Tailwind preset maps `text-xs` to `text-6xl` to the tokens (same sizes and line heights as Tailwind's), and adds
  `text-2xs` (11px), `text-3xs` (10px) and `text-4xs` (9px) for the 23 sizes the templates wrote by hand
  (`text-[11px]`, `text-[10px]`, `text-[9px]`). `font-mono` reads `--wx-font-mono`.
- `styles.css`: 38 font sizes become a step of the scale; the 23 that have no step (13px, the Now Playing clamps...)
  become `calc(<size> * var(--wx-text-scale))`, so every text follows the text size.

## Changes
- `static/wax-design/tokens.css`, `static/wax-design/tailwind-preset.js`, `static/styles.css`
- `static/index.html`, `static/js/*.js`: `text-[10px]` to `text-3xs`, `text-[11px]` to `text-2xs`, `text-[9px]` to `text-4xs`.

## Verification
- Screenshot tests: no new or changed PNG.
- Python suite and the token tests pass.

## Files modified
- `static/wax-design/tokens.css`, `static/wax-design/tailwind-preset.js`, `static/styles.css`, `static/index.html`
- `static/js/album.js`, `static/js/browse.js`, `static/js/covers.js`, `static/js/library.js`, `static/js/settings.js`, `static/js/stats.js` (the hand-written sizes)
- `CHANGES/2026-12-14_chore-wax-design-type.md`
