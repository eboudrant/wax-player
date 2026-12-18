# fix: the VU meters show the music's own level, never the volume

**Date:** 2026-12-18
**Type:** Fix

## Intent

The needles of the Now Playing meters were often at the end of the dial. The streamer's own digital meters do not move
with the volume and stay around the middle: the meters should show the level of the music, not the level after the
device's volume.

### Prompts summary

1. The owner: "vu meter is often in the max, we should not add volume in the vu meter equation. On my Cambridge Evo there
   are some digital VU meters and they don't change with the volume, they kind of stay in the middle."
2. The task: find out why the needles pin (the volume offset, a reference level that is too low, or the ballistics),
   make "signal level, volume ignored" the default with a reference that puts mastered music in the middle and its
   peaks short of the end, check it on albums of different loudness, and keep or remove the follow-the-volume option
   (say which and why).

## Design

- **Why they pinned.** The reading was `level - REF_DB + volume gain + range`. `REF_DB` was -14 dBFS RMS at 0 dB, and on
  these faces (even steps of dB, -40 to +3) 0 dB sits at 93% of the swing. Most records have loud passages at -12 to
  -6 dBFS RMS, so at the max volume they read 0 to +8: in the red or on the peg. Lower volumes moved the needles down,
  then the range switch (10 to 40 dB more sensitive) moved them back up so that loud passages sat between -13 and -3,
  near the top again. A volume above the learned "full scale" pushed them further. The ballistics were not the cause
  (the spring works on dB, which reads lower than a power average, never higher).
- **Measured.** The needle (the same spring as the page) was run over 178 tracks whose levels were already measured, in
  three groups by average level (numbers only, no titles). At the max volume with the old reference, the loud group
  sat on the end 68% of the time and in the red 85%; the typical group 21% and 53%.
- **Reference: 0 dB on the dial = 0 dBFS RMS** (`static/js/meter-scale.js`, `REF_DBFS`). The needle shows the level in
  the file in dB below digital full scale (a full-scale sine reads -3). The usual 0 VU at -18 or -14 dBFS is for a real
  VU scale, where 0 VU sits at about 70% of the swing; on this scale it pins. With 0 dBFS, on the warm face: loud group
  -9.5 dB median, -6.9 at the 95th percentile; typical -14.2 / -9.9; quiet -20.6 / -14.6; never on the end or in the
  red. -3 dBFS put the loud group at -6.6 / -3.9, -6 dBFS put it in the red 3% of the time. The blue face reads the
  same levels on its -60 to +3 scale, so a little higher on the dial, still short of the red.
- **Follow the volume: removed, not kept as an option.** The owner asked for the volume to stay out of the meters, and
  a streamer's own meters ignore it. The option needed a learned full scale (estimated until the device played at its
  max volume) and the range switch, which kept loud passages near the top whatever the music; both go with it, and so
  does a setting that would mostly have been a way back to the old problem. Saved settings lose `follow_volume` at start
  (`renderers.forget_old_meter_settings`); the delay, the rated power, the old per-device theme and the volume curve
  (volume levelling uses it) are kept. A page that still sends `follow_volume` changes nothing.
- The faces, their themes, the needle's swing, the peak lamp, the timing and its calibration are unchanged. The blue
  face's watts scale stays: the rated power at 0 dB.

## Changes

- `static/js/meter-scale.js` (new): the reference and the dB to needle mapping, pure, for the page and the tests.
- `static/js/nowplaying.js`: the needle is `MeterScale.needle(level)`; no volume gain, no range switch (and no
  "range -N" on the faces); `data-travel` on each meter for the screenshot tests.
- `server/renderers.py`: `meter_settings` is `{delay_ms, power_w}`; `full_scale_db`, `full_db`, `full_volume`,
  `full_measured` and `follow_volume` are gone; `forget_old_meter_settings` at start. `server/handler.py` no longer
  passes `follow_volume` on. `server/player.py`: comments.
- `static/js/settings.js`: Settings > Devices > Meters without "Follow the volume" and "Full scale"; one line says the
  needles show the music's own level; "Meters and the volume" in Find a setting.
- `demo/fake-api.js`, `demo/fake-data.js`, `tests/screenshots/views.spec.js`: meter settings without the volume.
- `README.md`, `CLAUDE.md`: what the meters read.

## Verification

- `tests/meter-scale.test.js` (new, in the CI JavaScript job): the reference, the mapping on both faces, and pretend
  loud, typical and quiet tracks run through the needle: in the middle part of the dial, louder ones higher, peaks short
  of the red, never on the end; the old reference pins the loud one.
- `tests/test_meters_sync.py`: settings without the volume, `follow_volume` dropped from saved settings with the rest
  kept, the volume curve tests now on `db_at_step`. `tests/demo.test.js`: the demo's meters ignore the volume.
- Screenshot test: turned well down (volume 12, -40 dB) the needle still swings around the middle, no range switch
  (`meter-quiet-volume.png` replaces `meter-range.png`); the Now Playing and Settings pictures updated.
- `ruff format`, `ruff check`, `python -m unittest discover -s tests` (432 tests), `node --test tests/*.test.js`.
- Not tried on the Evo itself (no command sent to the owner's devices).

## Files modified

- `static/js/meter-scale.js`, `static/js/nowplaying.js`, `static/js/settings.js`, `static/index.html`
- `server/renderers.py`, `server/handler.py`, `server/player.py`
- `demo/fake-api.js`, `demo/fake-data.js`
- `tests/meter-scale.test.js`, `tests/test_meters_sync.py`, `tests/demo.test.js`, `tests/screenshots/views.spec.js`,
  `tests/screenshots/{desktop,mobile}/*.png`
- `.github/workflows/ci.yml`, `README.md`, `CLAUDE.md`, `CHANGES/2026-12-18_fix-meters-no-volume.md`
