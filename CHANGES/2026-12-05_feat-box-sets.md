# Box sets and multi-CD releases recognised on MusicBrainz

## Intent
The owner asked why "some massive attack boxset" (Singles 90-98), The Clash (The Singles) and "les inrocks 20 ans"
were not grouped, then: "you need to also look at metadata website, like discogs to see if this is a boxset or multi
cd album", and "please do this right, this is critical feature".

## Design
- Same-title discs side by side, from the tags alone: album folders in one parent folder with the same album title
  and artist, each with its own disc numbers, are one album ("Les Inrocks - 20 ans/1986-1990" disc 1 ...
  "/2004-2006" disc 6; "London Calling/LP" and "/The Vanilla Tapes").
- Box sets, online: a folder of singles looks exactly like a folder of studio albums, so the files cannot tell.
  A folder holding 2 to 40 albums of one artist is looked up on MusicBrainz:
  - searches: releases of that artist with as many CDs as the folder has discs, and releases named like the folder
    ("Massive Attack – Singles 90-98" -> "Singles 90-98") with that many CDs;
  - a release is kept only when its CDs have the same track counts as the folder's discs, and the track titles of
    at least 70% of the discs look alike (each disc is paired with the CD whose titles fit best). A discography
    folder (Blue Lines, Mezzanine, ...) matches no single release and stays as it is.
  - the folder's albums then become one album named after the release ("Singles 90/98"), with the box's disc order;
    each disc keeps its own title, shown on the album page ("Disc 7 Karmacoma"), and the page shows "11 discs".
- Discogs: its search API needs a personal token; MusicBrainz needs none and lists these boxes, so it is used alone.
- Results are stored per folder in user.db (`u.box_sets`, with a signature of the folder's albums and track counts):
  a folder is looked up again only when its albums change, after 30 days when nothing was found, or at a re-sync
  asked from the UI. The lookups run in the background after each scan, before the album info pass, at most one
  request per second (the MusicBrainz rule shared with the album info).
- The tag's disc number is no longer overwritten: grouping writes the disc in its album to a new `album_disc`
  column (added to existing libraries at startup). Box sets renumber discs there; the box lookup keys on the
  folder and its own disc, which stay the same after grouping, so a box does not undo itself at the next pass.
- The owner's tags, likes, plays and hand-picked covers follow the albums into the box (`move_album_keys`).
- Settings, re-sync progress: a "Box sets and multi-CD releases (MusicBrainz)" step.
- `GROUPING_VERSION` 3: an existing library is regrouped once.

## Changes
- `server/boxsets.py` (new): candidates, MusicBrainz lookup and matching, stored results, background pass, state.
- `server/scanner.py`: `track_disc`, `_same_title_discs`; `rebuild_albums` applies box sets and same-title discs and
  writes `album_disc`.
- `server/database.py`: `album_disc` column (and its migration), `u.box_sets`; album tracks carry `disc_title`.
- `server/metadata.py`: the background pass runs the box set pass first and regroups when one is found.
- `server/handler.py`: `box_sets` in `/api/status`; a re-sync retries box sets.
- `server/covers.py`: art order by `album_disc`.
- `static/js/album.js`: disc titles and the disc count; `static/js/settings.js`, `static/js/init.js`: progress step.

## Verification
- `tests/test_boxsets.py` (new): disc to CD pairing; other releases refused (fewer CDs, other counts, other songs);
  folder names; a scan of a box of singles next to a discography and same-title discs: the box becomes one album in
  the box's order with disc titles, the tags' disc numbers are kept, the discography stays, a second pass looks
  nothing up and changes nothing, a re-sync retries only what was not found; an existing library gets the column.
- Real run on a copy of the library (real MusicBrainz): 61 folders looked up, 5 found, all right: Massive Attack
  Singles 90/98 (11 CDs), The Clash The Singles (19), Les Inrocks 20 ans (6), London Calling expanded (2), Prodigy
  Music for the Jilted Generation (Avex, 2; its "CD2" tag has a Cyrillic C). Discographies (The Doors, Madonna,
  The Clash, Massive Attack) not matched. 1312 albums become 1276; tags checked album by album, none lost.
- Screenshot tests: new `album-box-set.png`; `settings-sync.png` has the new step.

## Files modified
- `server/boxsets.py`, `server/scanner.py`, `server/database.py`, `server/metadata.py`, `server/handler.py`, `server/covers.py`
- `static/js/album.js`, `static/js/settings.js`, `static/js/init.js`
- `tests/test_boxsets.py`, `tests/screenshots/fixtures.js`, `tests/screenshots/views.spec.js`, screenshot baselines
