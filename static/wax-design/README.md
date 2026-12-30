# wax-design

The design system of wax-player, written to be shared with More'Wax later (it knows nothing about either app).
Plain files served as they are: vanilla JS, Tailwind by its script in the page (as here below) or as a file made with it
(wax-player: `tools/page_style.js`). Nothing is asked of another site.

- `tokens.css`: the design tokens, CSS custom properties with the `--wx-` prefix, in three layers:
  1. **palette**: raw colours (`--wx-sand-200`), never used by a component directly;
  2. **roles**: what components and Tailwind's colour names use (`--wx-bg`, `--wx-surface`, `--wx-primary`,
     `--wx-on-surface`, `--wx-outline-v`, `--wx-danger`...). A theme sets these;
  3. **component tokens**, only where a component must differ from the roles.
  `:root` holds the values every theme starts from. An app names its default theme (wax-player: Black hifi).
  A theme with a white and a black face sets the black one, and what the white one changes in `@media (prefers-color-scheme: light)`.
- `tailwind-preset.js`: `window.waxTailwindPreset`, Tailwind's colour and font names read the tokens:

  ```html
  <link rel="stylesheet" href="/static/wax-design/tokens.css">
  <link rel="stylesheet" href="/static/wax-design/fonts.css">
  <script src="/static/vendor/tailwind-3.4.17.js"></script>
  <script src="/static/wax-design/tailwind-preset.js"></script>
  <script>tailwind.config = { darkMode: 'class', presets: [window.waxTailwindPreset] };</script>
  ```
- `fonts.css`: the themes' fonts, from `static/vendor/fonts/`. A theme names its own in `--wx-font-source`, as Google Fonts writes them;
  then `python3 tools/vendor_files.py` fetches them and makes this file.
- `theme.js`: `WaxDesign`, the theme switch, the text size, the tokens for code that draws.
- `particles.js`: `WaxParticles`, a small particle engine of our own (no library), loaded after `theme.js`. `hearts(el)` for a
  like, `broken(el)` when it is taken back; `burst(n, make)` for another effect. Its canvas and its clock are there only while something moves.

## Rules
- An effect answers something the person did, takes no taps, and is over in a second or two. Its colours are roles.
- Colours are RGB channels (`--wx-primary: 253 220 177;`) so Tailwind's opacity modifiers work (`bg-bg/80`).
  In CSS: `rgb(var(--wx-primary))`, `rgb(var(--wx-primary) / 0.55)`.
- Components use roles (or component tokens), never the palette and never a literal colour.
- A theme sets roles, not palette entries: the roles on `:root` are already computed from the palette.
- `VERSION` follows semver: a renamed or removed token is a major change.

The plan and the reasons: `docs/design-system.md`.
