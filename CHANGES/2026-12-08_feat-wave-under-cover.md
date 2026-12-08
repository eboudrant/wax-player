# feat: the waveform under the cover on the Now Playing screen

## Intent
Try the Now Playing waveform under the cover instead of in the controls panel.

Prompts summary:
- "can we try to put the waveform under the cover?"
- "increase the space between waveform and cover", then "spacing should be uniform everywhere on the screen"
- The space under the cover the same as between the cover and the text; the meters fit the panel; a smaller play button
- "double the gap, okay to reduce size of cover, gap edge to cover should be the same"

## Design
- The waveform and its times move into a `#npf-scrub` block, placed right under the cover, at the cover's width.
- With the big meters, the meters take the cover's place: `_placeMeters` moves the block back above the volume row,
  where it was (a waveform under two meters side by side would look stretched), and under the cover again on the way back.
- The cover gives up about the waveform's height so the screen still fits without scrolling; a phone on its side gets
  a lower waveform (32 px) so the cover stays large.
- One vertical spacing for the whole screen, `--npf-gap` on `.npf-body` (clamp 14 to 40 px, 10 px on short screens):
  cover to waveform, cover to text (the two columns), waveform to title, text, meters, buttons and volume are all the same distance apart.
- The small meters take the panel's full width where the height allows; the transport buttons are smaller (main 64 to 84 px, the others 48 to 64 px).
- The gap doubled on wide screens (`clamp(16px, min(5cqw, 7.2cqh), 80px)`, about 58 px at 1280x800) and also used for the
  screen's edges, so the edge to the cover is the same as the cover to the waveform and to the text; the cover is smaller
  to make room. Upright screens keep about 30 px (`min(8cqw, 3.4cqh)`), a phone's room.
- To fit the doubled gap: the album's story shows on wide screens taller than 900 px only (the Album tab has it), the
  small meters size from the height left, and the big meters go across the top only from 1000 px high (beside the text below that).
- Hover time, hold-to-seek and the Warm and Blue glow colours are unchanged.

## Changes
- `static/index.html`: `#npf-scrub` (seek + times) under `#npf-art`; `id="npf-actions"` on the actions row.
- `static/js/nowplaying.js`: `_placeMeters` also places the waveform.
- `static/styles.css`: the stage is a column, `.npf-scrub`, cover sizes, the sideways phone layout, `--npf-gap` for the body, stage, panel and big-meters gaps.
- `tests/screenshots/views.spec.js`: the waveform is under the cover and as wide as it, moves with the big meters;
  a phone on its side fits.

## Verification
- Screenshot tests (desktop and mobile): 111 passed; Now Playing PNGs regenerated and looked at.

## Files modified
- static/index.html, static/js/nowplaying.js, static/styles.css
- tests/screenshots/views.spec.js, tests/screenshots/{desktop,mobile}/now-playing*.png, meter-range.png
- CHANGES/2026-12-08_feat-wave-under-cover.md
