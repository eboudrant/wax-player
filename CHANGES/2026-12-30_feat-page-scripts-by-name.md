# The browser runs our own files only

## Intent
Safer pages: if a text from outside ever got into the page as code, the browser would not run it. Prompts summary: the header that names the scripts
the page may run, as a change of its own.

## Design
- The page is sent with `Content-Security-Policy: script-src 'self'; object-src 'none'; base-uri 'none'; form-action 'none'`, at home and at the port for outside,
  there with `frame-ancestors 'none'` too. Not at home with `STYLE_SCRIPT=1`, where Tailwind's script makes the style.
- Such a page may have no `onclick="..."`. About 310 of them are `data-on-click="..."` now, nearly word for word. `static/js/acts.js` reads those words itself, without
  `eval`: calls with plain values, the element's value and data, the event, and nothing else. All of it is read first: one thing it does not know, and nothing is done.
- Only the names that a file gives one by one can be called, and none of them takes an address, a selector or HTML.
- Numbers and words of ours stand in the text. What comes from anywhere else goes into `data-x`.
- Only what a person does is listened to. A picture that does not come says so with `data-broken`, one of three words.
- The element itself listens, as before, so the order of things and what stops an event did not change.
- A page file under `/static/` is not sent as a plain file any more: a page goes out as a page, with its header. The component lab stays, at home only.
- Pictures, sound and connections are not limited by it.

## Changes
- `static/js/acts.js`, and every page file that draws a button. Nothing looks or works in another way.
- `server/pagefiles.py` `may`, sent by `server/handler.py` and `server/door.py`.

## Verification
- `tests/acts.test.js`: what can be said, and some sixty things that cannot. It reads every button in our files: each can be read, each name is given, each name is used.
- Each page test looks at every button it meets, and at whatever the browser refused. One puts scripts into the page as text: none runs.
- `tests/test_outside.py`: no page leaves without the header, and nothing outside of `/static/` can pass for a script.
- The demo's pages with the header, on a computer's and a phone's size: 467 presses, no fault.

## Files modified
- `static/js/`, `static/index.html`, `static/lab/`, `server/pagefiles.py`, `server/handler.py`, `server/door.py`, `CLAUDE.md`
- `tests/acts.test.js`, `tests/shared.test.js`, `tests/test_page_files.py`, `tests/test_outside.py`, `tests/screenshots/`
