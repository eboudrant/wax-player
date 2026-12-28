# Albums whose title is only a sign

## Intent
**Prompts summary:** read the server's code for faults, each with a test, and correct the small ones. This one is from the album info and the search for missing covers.

## Design
- Titles are compared without their signs, so that "Some Title!" and "Some title" are the same. Of a title like "+" nothing was left, and it was the same as "=" or any other of that kind: an album called "+" without a cover
  could be given the cover of the same artist's "=".
- When one of the two has no words, their signs are now compared, however they are written: "( )" is still "()", and "…" is "...".

## Changes
- `server/metadata.py`: `_similar` (used for the album info, the covers, the Discogs links and the box sets)

## Verification
- `tests/test_covers.py`: of three such titles only the right one is taken; it fails on the code before.

## Files modified
- `server/metadata.py`, `tests/test_covers.py`
