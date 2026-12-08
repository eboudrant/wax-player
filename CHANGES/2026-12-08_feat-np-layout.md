# feat: the Now Playing screen laid out to one spacing on every screen

## Intent
Make the Now Playing screen look balanced on every form factor: the cover level with the text, the waveform level with
the volume, one spacing everywhere.

Prompts summary:
- "the center of the wave form should be aligned with the volume bar, top of the cover aligned with top of the text"
- "try harder to make sure elements are aligned and spacing are uniform and work on all form factor, take your time,
  ui need to look perfectly balanced"
- "With playlist and without", "with cover and without"

## Design
- A probe rendered the screen at 21 sizes (phones upright and on their side, tablets, laptops, 1080p to 3440x1440),
  with the cover and the big meters, with the Up next drawer open and closed, with a short title and a two-line one, and
  measured every gap. With CSS alone it found a squashed cover (tablets upright, a laptop with the drawer open), gaps of
  up to 273 px around the small meters on large screens, side edges of 253 px for a 78 px spacing, and big meters 68 px
  high at 1366x1024 and 1920x1080. CSS cannot do it: the right column's height depends on the title, one line or two.
- `static/js/np-layout.js` decides the layout from what `nowplaying.js` measures (the title block at a given width, the
  buttons, the volume row, the waveform): one column or two, whichever gives the larger cover (or big meters), one
  spacing for the edges, the gaps and the two columns, the cover as large as the room allows.
- Two columns: the right column as tall as the cover and its waveform, the title level with the top of the cover, the
  volume row's middle level with the waveform's; the small meters take what the text and the controls leave, as wide as
  the column. No room for meters: the cover keeps its size and the buttons stay with the volume, the rest between the
  text and the buttons (or, for a gap or less, a slightly smaller cover).
- One column: the text as wide as the cover; small meters only in room the cover cannot use.
- Big meters: beside the rest or across the top, whichever makes them larger.
- Nothing fits (a long title on a small screen): the spacing goes down to three quarters, then half, before anything
  overflows. The layout runs again on a resize, the drawer, the cover/meters switch and any change of the title block's
  height (fonts, another title, the album's story).

## Changes
- `static/js/np-layout.js` (new): the layout, pure; `tests/np-layout.test.js` (new) for node.
- `static/js/nowplaying.js`: `_fit` measures and applies (classes `npf-wide`, `npf-across`, `npf-aligned`, `npf-split`,
  `npf-small-meters`; sizes `--npf-gap`, `--npf-art`, `--npf-panel`, `--npf-meters`, `--npf-big`, `--npf-panel-h`, `--npf-pad`).
- `static/styles.css`: the container-query layout replaced by those classes and sizes; times 18 px; 32 px waveform on short screens.
- `static/index.html`: the script.
- `tests/screenshots/views.spec.js`: layout rules checked at 10 sizes x cover/meters x drawer, and with a long title.
- `.github/workflows/ci.yml`: the node test.

## Verification
- Probe: 132 cases (21 sizes, cover/meters, drawer, short/long title), every gap equal to the spacing, edges centred,
  cover square, nothing outside the screen, title and volume aligned with the cover and the waveform.
- `node --test tests/np-layout.test.js`: 10 passed. Screenshot tests: 147 passed (36 layout cases, 3 times under load).

## Files modified
- static/js/np-layout.js, static/js/nowplaying.js, static/styles.css, static/index.html
- tests/np-layout.test.js, tests/screenshots/views.spec.js, tests/screenshots/{desktop,mobile}/*.png
- .github/workflows/ci.yml, CLAUDE.md, CHANGES/2026-12-08_feat-np-layout.md
