# Radio in the web app: the tab, adding a station, the switch

## Intent
The web app's part of the radio, an experiment. What plays, in the player bar and on Now Playing, follows in a change of its own.

## Design
- Settings > Experimental: "Radio", off at first. On, the library has a tab "Radio" after Podcasts.
- A tile for each station: its image, or the first letter of its name on a color with rings. A click plays it, another one stops it; "Live" stands under the one that plays.
- "Add a station": the address is tried as soon as it is typed, and says what it plays, or why not. Then a name, and an image if one likes.
- An admin gets a menu on each tile: Edit and Remove.

## Changes
- `static/js/radio.js`; the tab in `browse.js`, `router.js`, `init.js`, `order.js`; `/api/status` says `radio` (Kotlin server only). The demo has invented stations, without sound.

## Verification
- `tests/demo.test.js`, and page tests on a phone's and a desktop's size.
- Not tested: a real phone, a screen reader, a real station.

## Files modified
- `static/`, `demo/fake-api.js`, `server-kotlin/`, tests
