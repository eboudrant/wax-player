# The line under the top bar says what it does

## Intent
Prompts summary: a thin line under the logo shows that a scan goes on, and nothing said so: "we need a status message to know what it's doing".

## Design
- With the mouse on the line, a tap or the keyboard's focus it says in words which part of the scan goes on, how many files are read, and about how long it still takes. The line itself stays 2 pixels high; the place to touch is 24, where nothing else lies.
- The time is measured in the page, from the files it saw being read: none in the first 10 seconds. Nothing new from the server, and no more questions to it.
- The end is told for 6 seconds ("Your music is up to date: 90 albums") to whoever opened the words, or when the scan took a minute or more: the hourly look at the folders ends without a word. Why a scan broke off is told once.
- A backup or a restore does not show this line.

## Changes
- `static/js/scan-says.js`: new; `init.js` gives it each answer of `/api/status`.
- The line no longer moves the page by 2 pixels when it comes and goes.

## Verification
- `tests/scan-says.test.js`; two page tests, on a phone and on a desktop.

## Files modified
`static/index.html`, `static/js/init.js`, `static/js/scan-says.js`, `static/styles.css`, `tests/`
