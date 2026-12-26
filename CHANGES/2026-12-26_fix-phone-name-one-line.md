# The name stays on one line on a phone

## Intent
On a phone, while no device was chosen, "Choose a device" took the room in the top bar and the app's name broke into "wax-" and "player". That is the first page somebody sees.
**Prompts summary:** the name stays on one line at 360 and 390 wide, in every theme and with larger text, and the device's name gives way.

## Design
- The rule was there already, for a home with several profiles only. Now it holds for everybody: the device's name is cut with "…", the name is not.
- On a phone the app's name does not grow with the text size: it is a name, and the room goes to the device beside it.
- The README said that nothing is uploaded. Titles and artists are sent when somebody turns on information from the internet, so it now speaks of the files only.

## Changes
- The top bar's rule for phones, and a sentence at the top of the README.

## Verification
- Measured in a browser: five themes, four text sizes, 320, 360 and 390 wide, with one profile and with several, also with incognito on and a sleeping device. The name is on one line and nothing leaves the bar.
- A page test for 360 and 390 wide, in every theme, with the default and the largest text.

## Files modified
`static/styles.css`, `README.md`, `tests/screenshots/views.spec.js` and four phone pictures
