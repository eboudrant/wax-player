# Wax design system: plan

Status: agreed on 2026-12-14, being built as a spike inside wax-player.

Owner decisions (2026-12-14):
- The system is called **wax-design** and starts inside wax-player, in `static/wax-design/`, written to be shared
  with More'Wax later (it knows nothing about either app). Moving it to its own repo comes after the spike.
- **The theme is global**: one theme for the whole app, chosen in Settings (since profiles: each person's own, on every page where they listen). Blue glow is the first theme. The
  per-device "meter theme" goes: the meter face follows the theme (power_w stays per device).
- Prefix `--wx-`.

Goal: one place to change the design of wax-player (and later More'Wax), themes that recolour the whole app
(not only the Now Playing screen), and a way for both apps to share the same system.

## 1. What is there today

### wax-player (`static/`)
- **Two copies of the palette, neither one used everywhere.** The Tailwind config inline in `index.html`
  (16 named colours, Material 3 role names: `bg`, `surface`, `surface-low/high/top`, `primary`, `primary-dim`,
  `primary-ctr`, `on-primary`, `on-surface`, `on-surface-v`, `outline`, `outline-v`, `danger`, `green`, `amber`)
  and 10 custom properties at the top of `styles.css` (`--bg`, `--accent`, `--muted`...), used by only ~15 rules.
- **Templates are already in good shape**: about 500 Tailwind colour classes in `index.html` and `static/js/*.js`, all
  on the named palette (`bg-surface`, `text-primary`, `border-outline-v/40`...). Only 10 stray Tailwind palette
  classes (`text-amber-*`, `text-green-*`). So if the named colours follow custom properties, the templates
  follow a theme with no change.
- **`styles.css` is where the hard-coding is**: 212 hex colours and 97 `rgba()` in 1147 lines (`#fddcb1` alone 70
  times, written also as `rgba(253, 220, 177, x)`). Plus 24 different black shadows, 10 radii, 15 font sizes in
  px/rem, written per rule.
- **Canvas code has its own colours**: `nowplaying.js` (the warm and blue meter faces, ~30 colours) and
  `waveform.js` (`WARM` and `BLUE` objects, chosen by testing `#np-full.look-blue`).
- **Blue glow** is a per-device "meter theme" (`renderers.METER_THEMES = ("warm", "blue")`, Settings > Devices).
  `nowplaying.js _showTheme` puts `look-blue` on `#np-full` and `np-look-blue` on `body`, and `styles.css`
  lines 1061 to 1138 then **override about 70 selectors one by one** (`.np-full.look-blue .npf-artist`,
  `body.np-full-open.np-look-blue .queue-drawer .text-primary`...). Every new element on that screen needs a new
  override, and none of it can reach the rest of the app.
- **The lab** (`static/lab/`): an index and one page (`volume.html`). Its own chrome is hard-coded hex
  (`#131313`, `#201f1f`...), and it does not load Tailwind.
- `demo/build.py` copies `static/` as is; the screenshot tests run with `maxDiffPixels: 0` by default
  (111 PNGs, mobile and desktop), which is exactly the check a "visually unchanged" refactor needs.
- Assumptions of a dark UI: `<html class="dark">`, black scrims (`rgba(0,0,0,.6)`), `bg-bg/80` glass headers,
  `meta theme-color` and the manifest at `#131313`.

### More'Wax (`~/more-wax`, read only)
- The same 16 Tailwind colours and the same 10 `:root` properties, byte for byte. It has never had more of a
  design system than that: `styles.css` (417 lines) says "Design System Styles" but is component CSS with
  hex inside.
- **Drift since the copy**:
  - identical: tokens, fonts (Noto Serif + Manrope), Bootstrap Icons, nav, buttons (`btn-primary-new`,
    `btn-ghost-new`), detail overlay buttons, the cover wall (`wall-card`, identical CSS), scrollbar;
  - wax-player moved on: toasts (a stack with swipe, action toasts), modal stacking in `modal.js` (a modal over
    a modal), `router.js`, `helpers.js`, `api.js` (all diverged);
  - only in More'Wax: method cards, badges (`record-price-badge`), scanner, detail carousel, i18n (`locales/`);
  - only in wax-player: player bar, Now Playing, queue drawer, browse, stats charts, chips, tags.
- So what both apps really share is the **tokens, the type, and a handful of base components** (buttons, modal,
  toast, nav, cover wall card, chips, scrollbar). The rest is app-specific and should stay in each app.

## 2. Token layers

All tokens are CSS custom properties with a `--wx-` prefix (Wax), in a folder that knows nothing about either
app: `static/wax-design/`.

```
static/wax-design/
  VERSION                 1.0.0
  README.md               what is in it, how to use it, the rules below
  tokens.css              layer 1 + 2 + the default theme ("Warm", today's look) on :root
  themes/blue-glow.css    one file per theme: only layer 2 (and 3 where needed) values
  tailwind-preset.js      window.waxTailwindPreset: Tailwind's names read the tokens
  components.css          shared base components (buttons, modal, toast, nav, chips, wall card, scrollbar)
  theme.js                applies the saved theme before first paint, switches, tells canvas code
```

**Layer 1, base palette** (raw values, never used by components directly):
`--wx-sand-100: 253 220 177` (`#fddcb1`), `--wx-sand-200`, `--wx-sand-300`, `--wx-brown-900`, `--wx-ink-950`
(`#131313`), `--wx-ink-900`, ..., `--wx-red-400`, `--wx-green-400`, `--wx-amber-500`, `--wx-sky-200` (`#9cc8ff`)...
A theme may bring its own palette entries.

**Layer 2, semantic roles** (what components use; a theme sets these). Keep the Material 3 names both apps
already use in ~500 places, so no template changes:
- surfaces: `bg`, `surface-low`, `surface`, `surface-high`, `surface-top`, `scrim` (modal backdrop),
  `glass` (sticky header / bar background, today `bg/80`)
- content: `on-surface`, `on-surface-v`, `outline`, `outline-v`
- brand: `primary`, `primary-dim`, `primary-ctr`, `on-primary`
- status: `danger`, `on-danger`, `success` (today `green`), `warning` (today `amber`), `focus`
- plus `--wx-color-scheme: dark` (so a light theme can set `color-scheme` and the `theme-color` meta).

**Layer 3, component tokens**, only where a component must differ from the roles, and defaulting to a role:
`--wx-meter-face: warm`, `--wx-wave-played`, `--wx-wave-rest`, `--wx-npf-bg`, `--wx-npf-glow`,
`--wx-toast-bg`... A theme that does nothing special inherits them all.

**Non-colour tokens** (same file, later PR): type scale (`--wx-text-2xs: 10px` ... the 15 sizes reduced to a scale,
only where pixel-identical), fonts (`--wx-font-headline`, `--wx-font-body`), radii (`--wx-radius-sm/md/lg/xl/full`
matching Tailwind's), elevation (`--wx-shadow-1..4` for the 24 black shadows), motion (`--wx-dur-fast: .15s`,
`--wx-dur: .25s`, the ease curves), z-index layers (header, bar, drawer, modal, toast).

### Colour format
Colour roles are stored as **RGB channels** (`--wx-primary: 253 220 177;`), the pattern Tailwind documents for
CSS-variable colours. That keeps every opacity modifier working (`bg-bg/80`, `border-outline-v/40`) and gives
exactly the same pixels as today, which is what lets the screenshot tests prove nothing moved. In CSS one writes
`rgb(var(--wx-primary))` or `rgb(var(--wx-primary) / 0.55)`. (The alternative, hex plus `color-mix()`, reads
better but needs Safari 16.2 and may round differently; not worth it.) Each value carries its hex in a comment,
and the lab shows the swatches.

## 3. How Tailwind (its script in the page, no build step) reads the tokens

(Since the end of 2026 the page takes a file that the same script made, `static/page-style.css`: [Development](development.md#development).
The component lab still runs the script.)

The inline `tailwind.config` in `index.html` becomes:

```html
<link rel="stylesheet" href="/static/wax-design/tokens.css">
<script src="/static/wax-design/theme.js"></script>                 <!-- sets data-theme before paint -->
<script src="/static/vendor/tailwind-3.4.17.js"></script>
<script src="/static/wax-design/tailwind-preset.js"></script>
<script>tailwind.config = { darkMode: 'class', presets: [window.waxTailwindPreset] };</script>
```

and the preset maps every name to its token, e.g. `primary: 'rgb(var(--wx-primary) / <alpha-value>)'`, plus the
fonts, radii and shadows. That script runs the full Tailwind 3 compiler in the page, so presets and
`<alpha-value>` work there (checked in PR 1 before anything else). Because the classes now resolve to `var()`,
**a theme change needs no recompile**: switching `data-theme` swaps every colour at once.

## 4. Themes: the whole app, Blue glow as one theme among others

- A theme is a file `themes/<id>.css` with one rule: `[data-theme="<id>"] { --wx-...: ...; }`, setting only roles
  (and component tokens where it wants a special look). "Warm" is the default on `:root`.
- `theme.js` puts `data-theme` on `<html>` from `localStorage` before the first paint (no flash), and the server's
  saved choice confirms it after load. It also updates `meta theme-color` and fires a `wx-themechange` event.
- **Because tokens are inherited, a theme can apply to a subtree.** The app theme sits on `<html>`; the Now Playing
  look sits on `#np-full` (and on the drawer and volume OSD while that screen is open). That replaces the 70 Blue
  glow overrides with one `themes/blue-glow.css` of ~20 values.
- **Canvas code** (meters, waveform) reads the tokens with `getComputedStyle` on its own element and redraws on
  `wx-themechange`. The meter face is a component token (`--wx-meter-face: warm | blue`): the two faces stay
  drawn in code (they are real drawings, not recolours), their material colours move to component tokens.
- **Settings**: a new Settings > Appearance with the app theme (global, saved in `settings.json`). Per device,
  the current "Meters: Warm / Blue glow" select becomes "Now Playing look: Same as the app / Warm / Blue glow /
  ...". Existing devices saved with `theme: "blue"` keep Blue glow (the server reads the old value).
  `renderers.METER_THEMES` becomes the list of themes from `static/wax-design/themes/`.
- A light theme is possible but needs care (scrims, shadows on light, the `dark` class, cover overlays); the plan
  makes it possible, the first new themes would be dark ones.

### 4.1 The newer themes (2026-12-20): a light one, two-tone ones, faces of their own

Six themes now (Warm and Ember were removed in 2026.7; a new installation begins with Wax, one from before it keeps Black hifi): Wax, Blue glow, and four the owner chose from a plan with mock-ups:
- **Wax** (2026-12-29): the icon's black and white, greys without a tint. The one theme with two faces, white or black after the device's
  own setting (`prefers-color-scheme`); the player is black in both.
- **Silver hifi** (light) and **Black hifi**: one 1970s receiver in two finishes, aluminium or black, walnut, wide square
  lettering (Michroma). Silver is light all over, its meters too (`silver`); Black plays on smoked glass lit yellow, with the amber
  meters and a play button in gold.
- **Graphite**: a modern streamer, a black screen in a grey metal case, Montserrat, pale blue for the time played, two meter
  faces to choose from (dark or light: Settings > Appearance, `appearance.meters()`, `data-meters` on `<html>`).
- **Pixel**: charcoal and white, Press Start 2P at three quarters of the size (`--wx-theme-scale`), square corners, white keys,
  a waveform in blocks, a needle meter in big pixels.

What the design system gained for them:
- **Parts** (`data-wx-part`): `chrome` (the top bar, a phone's tabs), `bar` (the player bar), `now` (the Now Playing screen).
  A theme can give a part roles of its own: `[data-theme="graphite"] [data-wx-part="chrome"] { ... }`. The app's component
  tokens are declared on `[data-wx-part]` too, so they follow the part's roles, and the app's touches per theme are written
  `[data-theme="x"], [data-theme="x"] [data-wx-part]`. The lab's theme panels inline each part's tokens (`Lab.isolateParts`),
  as a page theme's part rules would otherwise reach into a panel of another theme.
- **Light**: `--wx-color-scheme: light`, softer brown shadows (`--wx-elevation-*`), deeper status and chart colours,
  `--wx-browser-bar` for the browser's own bar, `--wx-status-band` for a band under a phone's status bar (its text is white). Safari on a phone does not read the first:
  it takes the page's colour from what appears at its edges, so `WaxDesign.lookAgain()` puts a thin strip there for a moment, after another theme and when
  a dialog closed.
- **A theme may set** its radii and elevation, `--wx-theme-scale`, `--wx-font-synthesis` (none: a one-weight display font is
  never smeared into bold or italic) and `--wx-font-headline-adjust` (`font-size-adjust` for a wide headline face).
- **Component tokens** for the player's look: `--wx-knob-*` (the play button), `--wx-key-shadow` and `--wx-key-lift`, `--wx-part-image`,
  `--wx-head-edge`, `--wx-bar-edge`, `--wx-now-side`, `--wx-wave-block`, `--wx-wave-pointer`, `--wx-cast`, `--wx-round`, `--wx-nav-idle`,
  `--wx-count-idle`, `--wx-badge-ink`, `--wx-chip-border`, `--wx-ghost-border`, `--wx-card-edge`, `--wx-icon-size`. Each defaults to
  today's look: Warm, Blue glow and Ember draw as before, but for the blue meters' glass panel, which now grows outwards so that
  every face has the same frame.
- **Meter faces** in `static/js/meter-faces.js` (amber, light, dark, pixel), on the same scale and needle as warm and blue.

**Particles** (2026-12-21, `static/wax-design/particles.js`): a small engine of our own for effects that answer something the person
did. First use: hearts when an album or a track is liked, and one that cracks in two when it no longer is. One canvas over the page, there only while something moves; nothing with
reduced motion. `--wx-particle-shape: pixel` draws them in big pixels.

Contrast: every visible text of the app, measured in the page on its real background (library, album, stats, settings pages,
the queue drawer, toasts, the device picker, Now Playing and its details), at the smallest and largest text sizes, on a phone and
a desktop, reaches WCAG AA in the four new themes. Not yet: the source line under an album's text (`text-outline-v`, a border colour)
is below AA in every theme, the old ones included.

## 5. Naming and documentation: the lab becomes the showcase

- **Components** keep their CSS class names (renaming 500 uses brings nothing). Shared ones move to
  `wax-design/components.css` with a `wx-` prefix only for new ones; existing shared names (`btn-primary-new`,
  `app-modal`, `app-toast`, `wall-card`, `nav-link-top`, `bottom-nav-item`) keep their names, with an alias where
  a clearer name helps. App-specific components stay in each app's `styles.css`, which then holds no raw colour.
- **Rule, enforced by a unittest**: no hex or `rgb()` literal in `static/styles.css` or `static/js/` outside
  `static/wax-design/` (an allowlist for the meter drawings until they move to component tokens).
- **Lab** (`static/lab/`), each page loads the real `wax-design` files and the app's CSS, with a theme switcher in its
  header:
  - `tokens.html`: palette, roles and component tokens as swatches, per theme side by side, with contrast ratios
    of text on surfaces (flags anything under 4.5:1);
  - `themes.html`: the same app pieces (header, cover wall, album row, player bar, Now Playing, a modal, a toast)
    in every theme at once: the page to design a new theme on;
  - one page per shared component: buttons, chips, modal, toast, nav, wall card, sliders; then the app ones
    (player bar, Now Playing, queue drawer, stats charts) as they are touched. Each page: what it is, its states,
    the tokens it reads, a code snippet. Its own chrome uses the tokens (no hex).
  - The shared components' pages belong to `wax-design` (they travel with it); app pages stay in the app.

## 6. Sharing between wax-player and More'Wax

Both apps are stdlib Python with vanilla JS and no build step, so the system must be plain files served as is.

| Option | How | For | Against |
|---|---|---|---|
| **A. Separate public repo, vendored by a script** (recommended) | `eboudrant/wax-design`, tagged `v1.0.0`. Each app has `static/wax-design/` (a copy) and `tools/sync_design.py VERSION` (stdlib: downloads the tag's tarball from GitHub, replaces the folder, writes `VERSION`). CI checks the folder matches its tag. | Each app pins a version and upgrades in its own PR with its own screenshot diffs; Docker, Pages and zip downloads just work; no git tricks. | Two places to edit: a change to the system is a PR in `wax-design`, a tag, then a sync PR in each app. The check keeps local edits from creeping in. |
| B. git subtree | `git subtree pull --prefix static/wax-design ...` | No new tool. | Easy to get wrong, history noise, still a separate repo to push to. |
| C. git submodule | `static/wax-design` is a submodule | Exact pin. | Breaks plain clones, Docker build context and GitHub zip downloads unless everyone remembers `--recursive`; Pages builds need extra steps. |
| D. Load from a CDN at run time | `cdn.jsdelivr.net/gh/eboudrant/wax-design@1.0.0/...` | No copy at all. | Local edits and the lab need a network round trip; an offline NAS UI breaks harder; screenshot tests depend on a CDN. |

**Recommendation: A, in two steps.** Build the system inside wax-player first, in `static/wax-design/`, written so it
knows nothing about wax-player (no app selectors, its own README, VERSION and lab pages). When it has settled
(after the theme work), move that folder to `eboudrant/wax-design` and add the sync script; More'Wax adopts it
later in its own PRs (out of scope here). Edits during the move: the rule "change wax-design only in its repo" plus the
CI check.

## 7. Migration: small PRs, each visually unchanged

Each PR: a branch, a `CHANGES/` note, screenshot tests green with no new PNG unless the PR says so, `demo/` and
the lab working.

1. **`chore/wax-design-tokens`**: `static/wax-design/` with `tokens.css` (roles = today's values), `tailwind-preset.js`,
   the inline config removed from `index.html` (and lab, demo). The old `:root` aliases (`--accent`...) point
   to the tokens. Screenshot tests: zero pixel change. Also this doc.
2. **`chore/wax-design-styles-colors`**: every colour in `styles.css` becomes a token (`#fddcb1` → `rgb(var(--wx-primary))`,
   the 24 black shadows → `--wx-shadow-*` / scrim). The 10 stray Tailwind palette classes too. The unittest that
   forbids raw colours. Zero pixel change.
3. **`chore/wax-design-canvas-colors`**: `waveform.js` and the meter faces read component tokens; `isBlue()` goes.
   Zero pixel change.
4. **`chore/wax-design-scale`**: type scale, radii, elevation, motion, z-index tokens in place of literals, only where
   the value is the same. Zero pixel change.
5. **`feat/lab-design-system`**: lab chrome on tokens, `tokens.html`, `themes.html`, shared component pages,
   theme switcher in the lab. New lab screenshots (intended).
6. **`chore/blue-glow-theme`**: `data-theme` plumbing and `theme.js`; Blue glow rewritten as
   `themes/blue-glow.css` applied to the Now Playing subtree; the ~70 override rules deleted. Blue screenshots
   identical (or the few pixels that move, shown and explained in the PR).
7. **`feat/app-themes`**: Settings > Appearance (app theme), per-device Now Playing look with "Same as the app",
   server setting + `demo/fake-api.js` + the screenshot mock, `theme-color` meta. New screenshots: the library,
   an album and Now Playing in Blue glow app-wide (intended).
8. Then the new themes, one PR each: a theme file, its lab page check, a few screenshots.
9. Later, separate work: move `static/wax-design/` to `eboudrant/wax-design`, add `tools/sync_design.py` and the CI
   check here; More'Wax adopts it (its own plan and PRs).

## Decisions for the owner
1. Sharing: separate repo `eboudrant/wax-design` vendored by a script (recommended), built inside wax-player first?
2. Blue glow: app theme global in Settings, and per device a Now Playing look defaulting to "Same as the app"?
3. Names: prefix `--wx-` and folder `static/wax-design/` (or another name you prefer)?

## The cover's colour (2026-12-25)
What plays takes a hint of its cover's hue, over any theme: `static/js/cover-colors.js`. The background of the player bar and of Now Playing
(a flat tint, in the place of the blurred cover) and the text of the album's details; the buttons, the progress, the volume, the meters and the heart
keep the theme's roles. Lightness stays the theme's, so a dark theme stays dark, and text keeps 4.5:1. The tint is set as `--wx-` roles on the part itself:
a component needs nothing more than its roles. Off, Slight (at first) or More, for each profile. A black and white cover has none.
