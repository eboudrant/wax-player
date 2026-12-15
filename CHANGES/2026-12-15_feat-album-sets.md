# feat: group several albums into one multi-disc album

## Intent
Sets whose discs have titles of their own (a box of albums, "Part 1" and "Part 2", an album and its bonus disc) show as
several albums. The owner can now join them by hand into one album with discs, and take it apart again.

Prompts summary:
- "next feature, group multiple album in 1 ... multi disc, find a good ux"
- The design plan with mockups first; then "Yes, build it"
- "I'd like to have this too": selecting covers on the wall, left out of the plan at first

## Design
- Three ways in, one grouping step. An album's page says "Disc 7 of a set of 18?" when its folder shows it, and has
  "Group with other discs" otherwise; the wall has a Select mode (a button, or a long press on a phone); Settings >
  Library lists the likely sets. The step comes filled in: title, artist, year, cover, discs in order with their names.
  Discs are dragged (or moved with the arrow keys), renamed, taken out, or added from a search.
- Likely sets come from folders: disc subfolders that make several albums, or a folder holding nothing but folders
  numbered as discs or parts. Never from equal titles: in a real library most albums with the same artist and title
  are copies. Albums sharing half their songs are never suggested. Volumes of a series are only offered in the step.
- A set is a layer over the scanner's grouping, kept in user.db by album key. The scanner works out each track's album
  as before (`tracks.home_key`), then lays the sets over it. The other merges rewrite plays, tags and likes
  (`move_album_keys`), which cannot be undone: a set rewrites nothing. A disc keeps its tags, like, cover, info, Discogs
  link, loudness, plays and listens under its own key, and its album id.
- The set has tags, a like, a cover and info of its own. It starts with its discs' tags, and liked if one of them was.
  What is added to the set goes to its discs when they leave it. An ungrouped set is kept, so Undo brings it back.
- Volume levelling stays per disc: the discs of a box can be 7 dB apart. Levelling now follows the album key instead of
  the album id, so grouping what plays never moves the volume.
- A disc whose folder is gone keeps its place and is back with it; a new disc in the folder is suggested, not added. A
  retagged disc follows. A set is never listed as a duplicate, and its folder is not looked up as a box set.
- The history keeps the disc's own title; albums played start to finish count per disc.

## Changes
- `server/albumsets.py`: the sets, the suggestions, grouping, changing, ungrouping, Undo.
- `server/scanner.py`: `_lay_sets`, covers of sets and of the discs inside; `GROUPING_VERSION` 5 (one regroup at the
  next scan, the albums stay the same).
- API: `GET /api/sets/suggestions`, `GET /api/sets/draft?albums=`, `POST /api/sets`, `/api/sets/<id>`,
  `/api/sets/<id>/ungroup`, `/api/sets/<id>/restore`, `/api/sets/refuse`, `/api/sets/allow`; `set`, `set_hint`, `discs`
  and `disc_names` on albums. A link to a grouped album opens its set.
- Every multi-disc album: buttons to play or queue one disc, numbers to jump to a disc from four discs, "3 discs" on
  the wall, disc headings in Up next for sets and box sets, and the library finds a set by the name of a disc.
- Demo site, showcase (`static/lab/components.html`), README, CLAUDE.md.

## Verification
- `tests/test_albumsets.py`: grouping, order, names, refused input; grouping then ungrouping leaves the owner's data
  and the albums identical; rescans, a rebuilt library, a disc gone and back, a retagged disc; suggestions; the API.
- `tests/demo.test.js`, and screenshot tests for the hint, the grouping step (three themes, the largest text), the
  grouped album, the Select mode, the review list; drag, arrow keys, long press and Undo driven in the browser.
- On a copy of a real library: the regroup changes no album, the likely sets found are all real ones, a set
  saved in half a second, all of them grouped then ungrouped with every album and the owner's data as before.

## Files modified
- `server/`: `albumsets.py` (new), `scanner.py`, `database.py`, `userdata.py`, `history.py`, `listenstats.py`, `libstats.py`,
  `duplicates.py`, `boxsets.py`, `covers.py`, `loudness.py`, `levelling.py`, `player.py`, `handler.py`
- `static/`: `js/albumsets.js` (new), `js/album.js`, `js/library.js`, `js/browse.js`, `js/search.js`, `js/player.js`,
  `js/nowplaying.js`, `js/settings.js`, `js/init.js`, `index.html`, `styles.css`, `lab/components.html`
- `demo/`, `tests/`, `README.md`, `CLAUDE.md`
