# Re-sync progress in Settings

## Intent
The owner asked: "if a resync is in progress I should have a progress indicator in settings".

## Design
- A re-sync is three steps: the scan of the music files, then in the background the album info lookups
  (MusicBrainz, Wikipedia) and the search for missing covers (Apple, MusicBrainz, Deezer). The scan alone used to be
  shown, as one line written when Settings opened.
- Settings, under Library, now shows a panel while any step runs: one row per step with a spinner or a check, a
  count ("25 / 69 · 7 found") and a progress bar. It updates every 1.5 s from `/api/status`, which already reported
  the three steps. When the re-sync ends the panel says "Re-sync finished" and the scan summary line is refreshed.
- "Rescan now" is disabled while a re-sync runs. Right after it is pressed the status is polled quickly for a few
  seconds, as the scan thread may not have started yet.

## Changes
- `static/index.html`: `#settings-sync` panel, id on the Rescan button.
- `static/js/settings.js`: `renderSyncProgress`, `_syncStep`.
- `static/js/init.js`: `syncRunning`; status polls fast while any step runs; the status calls the settings panel.
- `static/styles.css`: progress bars.

## Verification
- Live, during the cover retry after the multi-disc merge: the panel showed the three steps and the cover count.
- Screenshot test `settings: re-sync progress` (fake status with the cover search running): text, disabled button,
  new `settings-sync.png`.

## Files modified
- `static/index.html`, `static/js/settings.js`, `static/js/init.js`, `static/styles.css`
- `tests/screenshots/fixtures.js`, `tests/screenshots/views.spec.js`, new screenshot baselines
