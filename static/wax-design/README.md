# wax-design

The design system of wax-player, written to be shared with More'Wax later (it knows nothing about either app).
Plain files served as they are: no build step, Tailwind from its Play CDN, vanilla JS.

- `tokens.css`: the design tokens, CSS custom properties with the `--wx-` prefix, in three layers:
  1. **palette**: raw colours (`--wx-sand-200`), never used by a component directly;
  2. **roles**: what components and Tailwind's colour names use (`--wx-bg`, `--wx-surface`, `--wx-primary`,
     `--wx-on-surface`, `--wx-outline-v`, `--wx-danger`...). A theme sets these;
  3. **component tokens**, only where a component must differ from the roles.
  The default theme (Warm) is on `:root`.
- `tailwind-preset.js`: `window.waxTailwindPreset`, Tailwind's colour and font names read the tokens:

  ```html
  <link rel="stylesheet" href="/static/wax-design/tokens.css">
  <script src="https://cdn.tailwindcss.com?plugins=forms,container-queries"></script>
  <script src="/static/wax-design/tailwind-preset.js"></script>
  <script>tailwind.config = { darkMode: 'class', presets: [window.waxTailwindPreset] };</script>
  ```

## Rules
- Colours are RGB channels (`--wx-primary: 253 220 177;`) so Tailwind's opacity modifiers work (`bg-bg/80`).
  In CSS: `rgb(var(--wx-primary))`, `rgb(var(--wx-primary) / 0.55)`.
- Components use roles (or component tokens), never the palette and never a literal colour.
- A theme sets roles, not palette entries: the roles on `:root` are already computed from the palette.
- `VERSION` follows semver: a renamed or removed token is a major change.

The plan and the reasons: `docs/design-system.md`.
