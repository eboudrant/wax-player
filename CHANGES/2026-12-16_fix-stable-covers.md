# fix: the cover of a multi-disc album no longer changes by itself

## Intent
When each disc folder has an image of its own, the album's cover could change at each restart of the server.

Prompts summary:
- "Yes, fix it", to the question left open after the sets of albums (found while checking the live server)

## Design
- The disc folders were gone through as a Python set, whose order for text changes with each process: the first image
  found was another disc's after a restart, and the cover was made again from it.
- They are now taken in disc order, then by folder name: the first disc with an image gives the cover, always the same.
  Covers the owner picked were never affected.

## Changes
- `server/scanner.py`: `_art_source` orders the disc folders.

## Verification
- `tests/test_albumsets.py` `DiscImageTest`: six discs with an image each, named out of order; run with five hash seeds
  it always passes, and failed with four of them before the fix.
- On a copy of a real library: only albums whose cover came from a later disc change, once, to their first disc's.

## Files modified
- `server/scanner.py`, `tests/test_albumsets.py`
