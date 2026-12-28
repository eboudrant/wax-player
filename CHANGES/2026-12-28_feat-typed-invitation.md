# feat: an invitation without a camera

## Intent
Prompts summary: a device without a camera cannot scan the square code of an invitation. Let a person type a short code instead. The owner saw a drawing and approved it.

## Design
- **8 digits below the square code**, for the same invitation: 15 minutes, once, and over with it. Typed at home only.
- **The invitation's secret is told to nobody.** The device makes one of its own, as it makes its key, and sends the hashes of both with the digits (`/api/outside/reserve` with `code`).
  From then on all is as after a scan at home: it comes in outside once, within 30 days, by https. What goes over the Wi-Fi is worth nothing afterwards.
- **Five wrong codes in all**, whoever sends them, end the typed code. The square code stays good. The page offers a new one.
  The very same wrong request again is no new try: its answer may have got lost.
- A device is told what is wrong: not the code, and how many tries there are; too many; too old or used, only for exactly the last code; nothing open.
- The right code uses up the square one too, and the page says which device came in, with "Remove", as it does today.
- The port for outside refuses it. The code is told once, and is in no other answer, file or log.
- An addition: without `code` the request is what it was. `typed_code` in `/api/hello` says that the server can do it. Nothing changes in what is stored.

## Changes
- `server/invitation.py`: `take_typed`; what it shares with `reserve` is in `_taking` and `_take`. `server/handler.py`, `server/hello.py`.
- `static/js/invite.js`, `static/styles.css`: the digits, and what stands there after five wrong ones.
- `shared/cases/invitation.json` (`typed`), `shared/README.md`: for other clients.

## Verification
- `TypedTest`: in at home and then outside, the same request again, five tries, twenty at once, what is no try, what ends it, home only, told once.
- Page tests with new pictures.

## Files modified
- the files above, `tests/test_invitation.py`, `tests/screenshots/`, `CLAUDE.md`
