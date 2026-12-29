# feat: whether the admin PIN has 4 digits, and no easy new ones

## Intent
A client can draw a box for each digit of the admin PIN, and needs to know whether there are 4. New PINs that are easy to guess are refused. **Prompts summary:** the owner wants typing the PIN to be simpler, and said yes to the server noting whether it has 4 digits and refusing easy new ones.

## Design
- `admin` in the answers has `four_digits`, at home only: true when the PIN is known to have exactly 4 digits. Longer, not known yet and no PIN are all false. The length itself is neither kept nor said.
- It is noted in `data/admin.json` when a PIN is set, and when the right one is typed. A wrong one notes nothing. A PIN from before is known once it was typed again.
- Four times the same digit, or a row up or down, is refused as a new PIN: "That one is easy to guess. Choose another." It is looked at before the PIN in use, so it is no try of that one, and says nothing about it.
- A PIN in use goes on working, an easy one too. 4 to 12 digits are taken as before, and the wait after wrong ones is the same.
- A server from before reads the file and keeps what is noted; when it sets a PIN, nothing is noted.
- The page asks for the new PIN again after a refusal, not for the old one too.

## Changes
- `server/admins.py`, `server/handler.py`, `static/js/admins.js`, `demo/fake-api.js`
- `shared/`: `api.json`, the examples, `cases/admin-pin.json`, README

## Verification
- `tests/test_admins.py`: every case on the real server; not said outside; a file from before; a wrong PIN notes nothing; an easy new one costs no try; an easy one in use goes on working. `tests/shared.test.js` runs the same cases on the demo's API.
- A page test: an easy PIN refused when setting and when changing.
- The released 26.31.0 and this version took turns on one `admin.json`: every right PIN was taken by both.

## Files modified
- the files above, `tests/test_admins.py`, `tests/test_door.py`, `tests/test_outside.py`, `tests/test_outside_switch.py` (their PINs were easy ones), `tests/shared.test.js`, `tests/screenshots/views.spec.js`
