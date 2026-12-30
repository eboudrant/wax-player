# The browser runs our own files only

## Intent
Safer pages: if a text from outside ever got into the page as code, the browser would not run it. Prompts summary: the header that names the scripts
the page may run, as a change of its own.

## Design
- The page is sent with `Content-Security-Policy: script-src 'self'; object-src 'none'; base-uri 'none'`, at home and at the port for outside. Not with
  `STYLE_SCRIPT=1`, where Tailwind's script makes the style.
- Such a page may have no `onclick="..."`. About 310 of them are `data-on-click="..."` now, nearly word for word. `static/js/acts.js` reads those words itself, without
  `eval`: calls with plain values, the element's value and data, the event, and nothing else.
- Only what a file has named with `Acts.add` can be called.
- The element itself listens, as before, so the order of things and what stops an event did not change.
- What was more than a call (some forty) is a function with a name now.
- Pictures, sound and connections are not limited by it.

## Changes
- `static/js/acts.js`, and every page file that draws a button. Nothing looks or works in another way.
- `server/pagefiles.py` `may`, sent by `server/handler.py` and `server/door.py`.

## Verification
- `tests/acts.test.js`: what can be said, and some forty things that cannot. No page or script of ours has a script in an attribute.
- Each page test looks at every button it meets, and at whatever the browser refused.
- The demo's pages with the header, on a computer's and a phone's size: 477 presses, nothing refused, no fault.

## Files modified
- `static/js/`, `static/index.html`, `static/lab/`, `server/pagefiles.py`, `server/handler.py`, `server/door.py`, `CLAUDE.md`
- `tests/acts.test.js`, `tests/shared.test.js`, `tests/test_page_files.py`, `tests/test_outside.py`, `tests/screenshots/`
