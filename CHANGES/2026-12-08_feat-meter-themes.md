# feat: meter looks: Warm (default) and Blue glow, the power meters of a classic high-end amplifier

**Date:** 2026-12-08
**Type:** Feature

## Intent

Themes for the Now Playing meters, starting with the blue backlit power meters of classic high-end amplifiers, kept as
realistic as possible: the owner sent a photo of the face to match.

### Prompts summary

1. "Can we try theme for vu meter and add a first theme (current is default), create the McIntosh vu meter theme." The
   plan (a theme system, a blue theme in that style without the brand's name or logo, per device, a palette button) was
   approved: "Yes, build it".
2. "But keep super realistic for McIntosh vu meter", then a photo of the face: "here the style I want".

## Design

- **Themes per device**, in the meter settings (`theme`: warm, blue; `power_w`: the amplifier's rated power per
  channel, 150 W by default), chosen in Settings > Devices > Meters (Look, Rated power) or with the palette button on
  the meters, which switches at once and saves for the device (the choice is kept on the page until the server reports
  it, so a poll in flight does not flip it back).
- **Warm**: the face as before.
- **Blue glow**, after the owner's photo: an even electric blue window in black glass (dim when paused, as the warm
  lamps); one thick shallow scale band in dark navy, broken every 10 dB; watts above it (the rated power at 0 dB and
  its tenths each 10 dB, milliwatts written "m": .15m 1.5m 15m .15 1.5 15 150, twice the power at +3 along the end),
  decibels below (-60 to 0); "WATTS" and "DECIBELS" in a thin geometric type; a fine black needle on a pivot well below
  the window, with its shadow; LEFT / RIGHT engraved in the glass; a soft reflection. The scale reads down to -60 dB.
- No brand name or logo on the face: the repo is public; the look is "in the style of".

## Changes

- `server/renderers.py`: `METER_THEMES`, `theme` and `power_w` in `meter_settings` / `set_meter_settings`;
  `server/handler.py` accepts them.
- `static/js/nowplaying.js`: `THEMES`, `_theme`, `_scaleMin` (the travel follows the look), `_drawBlue`, `_watts`,
  `cycleTheme`, `_showTheme`; `static/index.html` the palette button; `static/styles.css` the black glass panel.
- `static/js/settings.js`: Look and Rated power in the device's Meters row.
- Demo: both settings in `demo/fake-api.js`.
- README, CLAUDE.md.

## Verification

- `tests/test_meters_sync.py`: defaults, theme and power saved per device, bad values refused.
  `tests/demo.test.js`: the demo's settings.
- Screenshot tests: `meters-blue.png` (desktop, mobile), the palette button switching and saving, the Settings row; the
  whole suite three times in a row without retries.
- `ruff`, `bandit`, the full unittest suite.

## Files modified

- `server/renderers.py`, `server/handler.py`
- `static/js/nowplaying.js`, `static/js/settings.js`, `static/index.html`, `static/styles.css`
- `demo/fake-api.js`, `tests/demo.test.js`, `tests/test_meters_sync.py`, `tests/screenshots/views.spec.js`, screenshots
- `README.md`, `CLAUDE.md`
