# Less work for the catalog and for long lists

## Intent
Two answers made far more work than they gave, in large libraries most of all.

## Design
- `GET /api/catalog`: a client that keeps the library asks for it after each time it reads the albums, and mostly has it already. The whole answer was made to
  find that out. Now the server remembers what the last one was made from (the count of changes of the library, which library it is, whether there can be smaller
  copies) and its name, and says "not modified" before a track is read. What it goes by is looked at before the tracks are, so a change meanwhile counts.
- `GET /api/tracks`: likes, plays and the last play were looked up for every row before the page too, and thrown away. Now the page's numbers come first, then
  all about these only. Sorted by plays or by the last play, that one value is looked up for all, as it has to be.
- The answers are the same: all sorts, both ways, first, middle and last page were compared with those of before.

## Verification
- `tests/test_catalog.py` counts how often the tracks are read; `tests/test_track_order.py`.

## Files modified
- `server/handler.py`, `server/database.py`, tests
