# Player bar shows what the device plays, from any source

## Intent
The owner: "the evo is selected and is playing something, the UI should reflect the device state". The bar only said
"Playing from another source / Evo" whenever the device played something wax-player did not send.

## Design
- Over UPnP the Evo answers `NOT_IMPLEMENTED` for the metadata of other sources, and nothing at all for Spotify
  Connect or the radio. Cambridge devices have a local StreamMagic API (`/smoip/zone/play_state`) that reports the
  device's own playback for every source: state, position, title, artist, album, cover URL, source name, length.
- `server/streammagic.py`: checks once per device that it answers `/smoip/system/info`, reads the play state, sends
  play / pause / next / previous (`/smoip/zone/play_control`). Only asked when the renderer is not playing one of our
  URLs, so our own playback still goes through UPnP only.
- Player state: `now` (title, artist, album, source, length, play state, a cover key) when another source plays;
  `playing` follows the device's own state, so the button shows pause when the radio plays; next / previous enabled.
- Pause, resume, next and previous go to the device through StreamMagic while another source plays (UPnP cannot
  control Spotify or the radio). Seeking stays for our own tracks.
- `GET /api/player/art`: the cover of that source, fetched by the server (images only, 5 MB at most, the current one
  kept), so the browser still only talks to wax-player.
- The bar: cover, title, "artist · source", the progress when the source has a length; a live source with no length
  hides the empty line (its place is kept in the one-row layout). Devices without StreamMagic keep the old
  "Playing from another source" label.
- The WiimKnob fork also uses the StreamMagic API; reads and the same play controls do not interfere with it.

## Changes
- New `server/streammagic.py`. `server/player.py`: other source state and controls. `server/handler.py`: cover route.
- `static/js/player.js`, `static/styles.css`: the bar for another source.

## Verification
- `tests/test_player_logic.py`, `OtherSourceTest` against a fake StreamMagic device: a radio is shown with its
  metadata, position and cover (through the server), pause / play / next / previous go to the device and not to
  UPnP, an idle device is not "another source", and playing our queue again takes over.
- Screenshot test "another source on the device" (mobile and desktop), with invented radio data.
- Read the real Evo's play state (read only); the controls were not tried on the Evo, nothing was sent to it.

## Files modified
- `server/streammagic.py`, `server/player.py`, `server/handler.py`, `static/js/player.js`, `static/styles.css`
- `tests/test_player_logic.py`, `tests/screenshots/fixtures.js`, `tests/screenshots/views.spec.js`,
  `tests/screenshots/{mobile,desktop}/another-source.png`, `CHANGES/2026-12-04_feat-device-now-playing.md`
