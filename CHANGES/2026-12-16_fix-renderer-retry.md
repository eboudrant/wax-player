# fix: the device chosen last is asked for until it answers

## Intent
After a restart of the computer, the server asked for the Evo once, at its own start, got "No route to host", and did
not ask again: the Evo was missing from the device list until a search by hand.

Prompts summary:
- "I think the server is down because mac restart?", then "Yes, fix it" to the question about the missed device.

## Design
- The search at the start happens once. After it, while the device saved in the settings has not been found, the server
  asks its known address every 15 s. That is one small request, and it stops as soon as the device is found or another
  one is chosen.
- In case the device has a new address, the whole network is searched again after 5 minutes, then at double the interval
  each time, up to once an hour.
- A location that could not be loaded was ignored for 10 minutes, even when the device announced itself in between. That
  now lasts 10 seconds. A location that did answer but is not a renderer for us is still left alone for 10 minutes.

## Changes
- `server/renderers.py`: `keep_looking`, `_saved_missing`, separate holds for unreachable and not matching.

## Verification
- `tests/test_renderer_retry.py` (6): found later at the same address, searches for a new address, nothing to look for,
  another device chosen meanwhile, an announcement after a failure, not a renderer. Five of them fail on the old code.
- Full Python suite: 348 OK. ruff clean.
- Seen live before the fix: the device was found, with its queue, as soon as a search was asked for by hand.

## Files modified
- `server/renderers.py`, `tests/test_renderer_retry.py`
