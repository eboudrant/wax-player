# chore: fonts, radii and shadows as wax-design tokens

## Intent
After the colours, the rest of what makes the look: the type, the roundness and the shadows, in one place, so a theme
can change them too (a sharper or a softer theme).

Prompts summary:
- "refactor all the ui code ... to extract a design system. I'd like to be easier to update the design".

## Design
- `tokens.css`: radii (`--wx-radius-sm` 2px, `--wx-radius` 4px, `-md` 6px, `-lg` 8px, `-panel` 10px for toasts and the
  Now Playing cover and meters, `-xl` 12px for album covers, `-2xl`, `-3xl`, `-full`) and five elevations
  (`--wx-elevation-1` to `-5`, the shadows used more than once or by the shared components).
- The Tailwind preset maps `rounded-*` to the radius tokens (same values as Tailwind's), so the ~80 `rounded-*` classes
  in the templates follow a theme as the colours do.
- `styles.css`: the 16 font stacks written out become `var(--wx-font-body)` / `var(--wx-font-headline)`; 42 radii and 5
  shadows become tokens. Left as they are: the radii that are half a bar's height (2px, 3px: the shape of a slider
  track), `50%` circles, and the shadows used once.

## Changes
- `static/wax-design/tokens.css`, `static/wax-design/tailwind-preset.js`, `static/styles.css`.

## Verification
- Screenshot tests: no new or changed PNG.
- Python suite and the raw-colour test pass.

## Files modified
- `static/wax-design/tokens.css`, `static/wax-design/tailwind-preset.js`, `static/styles.css`
- `CHANGES/2026-12-14_chore-wax-design-scale.md`
