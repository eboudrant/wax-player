# feat: typography: fonts per theme, a text size per browser

## Intent
Make the typography changeable like the colours: a theme can bring its own fonts, and each screen can have bigger or
smaller text.

Prompts summary:
- "btw I'd like to be able to update typography", then, after the plan, "Yes, build it" and "and implements it".

## Design
- **Fonts per theme.** The font roles (`--wx-font-headline`, `-body`, `-label`, `-mono`) and where their web fonts come
  from (`--wx-font-source`, Google Fonts families) are tokens a theme may set. `theme.js` asks Google Fonts for the
  shown theme's fonts only, before the first paint, and once per source; the fixed Google Fonts link is gone from the
  page and the showcase. Warm, Blue glow and Ember keep Noto Serif and Manrope. The showcase's Themes page loads each
  panel's fonts.
- **Text size, per browser** (an iPad in the hand and a screen across the room need different sizes): Small, Default,
  Large, Larger (0.9, 1, 1.15, 1.3), in Settings > Appearance. `WaxDesign.setTextSize()` sets `--wx-text-scale` on
  `<html>`, kept in localStorage, nothing sent to the server. Every size of the scale is times it (the type tokens are
  now re-derived on `[data-theme]` too, so a part of a page can show another size), and the Now Playing screen lays
  itself out again when it changes.
- **Showcase** (Tokens page): the fonts of every theme, and the type scale with a text-size slider that changes only
  that card.
- A theme file may now set the font tokens as well as the roles (`tests/test_appearance.py`).

Known: at Larger on a phone, the Now Playing top bar is tight (the device name touches the icons beside it).

## Changes
- `static/wax-design/theme.js`: `loadFonts`, `apply(id, { save })`, `textSizes`, `textSize`, `setTextSize`.
- `static/wax-design/tokens.css`: `--wx-font-source`; `--wx-text-scale` on `:root`; the type scale on `:root, [data-theme]`.
- `static/index.html`: no fixed fonts link; Settings > Appearance: Text size. `static/js/settings.js`, `static/js/nowplaying.js`.
- `static/lab/*.html`, `static/lab/lab.js` (the lab's theme through `WaxDesign.apply`), `static/lab/tokens.html`, `static/lab/themes.html`.
- `CLAUDE.md`: wax-design's typography.
- Tests: `tests/test_appearance.py`; screenshot tests: the text size (this browser only, nothing sent; the library and
  Now Playing at Larger), fonts per theme (asked for once, used), the showcase's type scale and fonts.

## Verification
- Screenshot tests: new `text-larger-library.png`, `text-larger-now-playing.png` (mobile and desktop), looked at;
  changed on purpose: desktop `settings.png` and `blue-glow-settings.png` (the Appearance section). No other PNG changed.
- Python suite, node tests, ruff clean.

## Files modified
- `static/wax-design/theme.js`, `static/wax-design/tokens.css`
- `static/index.html`, `static/js/settings.js`, `static/js/nowplaying.js`
- `static/lab/index.html`, `static/lab/components.html`, `static/lab/themes.html`, `static/lab/tokens.html`, `static/lab/lab.js`
- `CLAUDE.md`
- `tests/test_appearance.py`, `tests/screenshots/views.spec.js`, `tests/screenshots/{desktop,mobile}/*.png`
- `CHANGES/2026-12-14_feat-typography.md`
