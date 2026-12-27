# Settings keep what is typed

## Intent
Small faults of the page, found by reading its code and shown by running it.
**Prompts summary:** with nothing else to do, look at the code for real faults, each with a case, and correct the small ones.

## Design
- **An hour could not be typed.** The browser tells a change at each digit: the first one was saved, and the field was drawn again without the focus. Now an hour is saved when it stays as it is for a moment (0.8 s), when the
  field is left, or when the page goes (one left empty shows again what is saved), and nothing is drawn again but the texts that name it. A card that another setting drew meanwhile is drawn again with what was saved. The same for the sliders of the meters with the arrow keys.
- **What is typed in Backup stays** when another setting is saved, and when the server refuses it. Only the field that was saved shows the server's answer. After leaving
  Settings, it shows what is saved.
- **One lost answer** about the folders left all pages of Settings empty. Now only the folders say it.
- **The first list of albums lost** (the server just started, the network just back): the wall stayed empty until the page was loaded again. Now it is asked for with the next status.
- **First launch:** a double click on Next went past the choice of the device, and each "Search again" added a search that went on by itself.

## Changes
- `static/js/helpers.js`: `saveSoon`; `backup.js`, `updates.js`, `settings.js`, `init.js`, `setup.js`, `static/index.html`

## Verification
- Page tests for each but the update's hour (its test was there and still holds) and the sliders.

## Files modified
- `static/js/`: `helpers.js`, `backup.js`, `updates.js`, `settings.js`, `init.js`, `setup.js`; `static/index.html`; `tests/screenshots/views.spec.js`
