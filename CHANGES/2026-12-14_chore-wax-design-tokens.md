# chore: wax-design, the design tokens, read by Tailwind through a preset

## Intent
The first step of a design system for wax-player, to be shared with More'Wax later: one place to change the design,
and themes for the whole app (Blue glow first), not only the Now Playing screen.

Prompts summary:
- "refactor all the ui code (and later more-wax) to extract a design system. I'd like to be easier to update the design
  ... once design system is extracted I want to work on some new themes, not just the full player like blue glow but all
  the app ... think how more-wax and wax-player could share the same design system".
- After the plan: "as a spike let's add wax-design to wax-player, implement it with it first but keep more-wax in mind",
  "blue glow will be the first theme, theme is global", "ok for prefix".

## Design
The plan, the survey of both apps and the owner's decisions are in `docs/design-system.md`.
`static/wax-design/` knows nothing about either app. `tokens.css` holds the tokens as CSS custom properties with the
`--wx-` prefix: a palette (raw colours) and roles (`--wx-bg`, `--wx-surface`, `--wx-primary`, `--wx-on-surface`,
`--wx-outline-v`, `--wx-danger`...), the Material 3 names both apps already use. Colours are RGB channels
(`253 220 177`) so Tailwind's opacity modifiers (`bg-bg/80`) keep working and the pixels stay the same.
`tailwind-preset.js` maps Tailwind's colour and font names to the tokens (`rgb(var(--wx-primary) / <alpha-value>)`):
the inline config in `index.html` becomes a one-line config with the preset. Since every class now reads a variable,
a theme will change every colour without recompiling anything.
Nothing looks different: the roles have today's values, and `styles.css`'s old short names (`--accent`...) read the tokens.
Moving the colours of `styles.css` and of the canvas drawings onto the tokens comes in the next PRs.

## Changes
- `static/wax-design/tokens.css`, `tailwind-preset.js`, `README.md`, `VERSION` (0.1.0).
- `static/index.html`: loads the tokens and the preset instead of the inline Tailwind colours.
- `static/styles.css`: the `:root` short names read the tokens.
- `static/lab/*.html`: load the tokens (styles.css needs them).
- `.github/workflows/ci.yml`: the JavaScript check also covers `static/wax-design/*.js`.
- `docs/design-system.md`: the plan.

## Verification
- Screenshot tests (Docker, `maxDiffPixels: 0` by default): all pass with no new or changed PNG.
- Python suite and ruff unchanged (no Python touched).

## Files modified
- `static/wax-design/tokens.css`, `static/wax-design/tailwind-preset.js`, `static/wax-design/README.md`, `static/wax-design/VERSION`
- `static/index.html`, `static/styles.css`, `static/lab/index.html`, `static/lab/volume.html`
- `.github/workflows/ci.yml`
- `docs/design-system.md`
- `CHANGES/2026-12-14_chore-wax-design-tokens.md`
