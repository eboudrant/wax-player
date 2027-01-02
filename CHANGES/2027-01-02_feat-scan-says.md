# The line under the top bar says what it does

## Intent
Prompts summary: a thin line under the logo shows that a scan goes on, and nothing said so: "we need a status message to know what it's doing".

## Design
- Four parts in plain words: "Looking for new music", "Reading your music: 2,668 of 15,325 files", "Sorting the albums", "Getting the covers". They stand in the badge of the top bar, where the server's own words
  were; where the bar has no room for them (narrower than 960) in a small line under it; and in the middle of an empty library, with the time, and only there.
- With the mouse on the thin line, a tap or the keyboard's focus it also says about how long the reading still takes. The line itself stays 2 pixels high; the place to touch is 24 at least, where nothing else lies.
- The time is measured in the page, from the files it saw being read: none in the first 10 seconds. Nothing new from the server, and no more questions to it.
- Nothing of it in the first 3 seconds: the hourly look at the folders shows nothing.
- The end is told for 6 seconds ("Your music is up to date: 90 albums") to whoever opened the words, or when the scan took a minute or more. Why a scan stopped is told once, also when it stopped at once (a folder that is not there), and again after a scan that somebody asked for. While the server does not answer nothing is said of a scan.
- A backup or a restore does not show this line.

## Changes
- `static/js/scan-says.js`: new; `init.js` gives it each answer of `/api/status`; Settings > Folders and scans uses its words.
- The line no longer moves the page by 2 pixels when it comes and goes.

## Verification
- `tests/scan-says.test.js`; five page tests, on a phone and on a desktop, one of them at eight widths.

## Files modified
`static/index.html`, `static/js/init.js`, `static/js/scan-says.js`, `static/js/settings.js`, `static/styles.css`, `tests/`
