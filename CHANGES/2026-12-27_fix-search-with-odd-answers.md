# The search for devices goes on past an odd answer

## Intent
**Prompts summary:** read the server's code for faults, each with a test, and correct the small ones. This one is from the search for devices.

## Design
- Some streamers keep quiet when a search calls, so the server also asks every address of the home network one question that only they understand. Something else in the house, a lamp or a printer, may answer it with anything.
  An answer in JSON but of another shape ended the whole search with an error: no device was found by it, and at the start of the server the one chosen last was not asked for again either.
- Such an answer is now passed over, as one that is no JSON was already.

## Changes
- `server/renderers.py`: `streammagic_location`

## Verification
- `tests/test_renderer_retry.py`: a search among ten odd answers finds the one device; it fails on the code before.

## Files modified
- `server/renderers.py`, `tests/test_renderer_retry.py`
