# Multi-disc albums: one album per release, at import; covers again at re-sync

## Intent
The owner asked: "we need to address the multicd ... 1 album can have 2 cd, one boxset can have multiple cd". Offered an
automatic disc merge plus a manual box set grouping, they answered: "I want this to be done during the import process
first", and asked that "re-sync library" also look for covers of albums without one, Apple first.

## Design
- Discs were already one album when they sit in `Album/CD1`, `Album/CD2`. Now these become one album too, at every
  scan (import and re-sync):
  - a disc marker at the end of the album title: "Anthology [CD1]", "Their Law (CD2)", "Logical Progression (2 of 2)";
  - sibling folders with a disc marker in their name, at the end or in the middle: "Alive - CD1",
    "Live in London Disc 2", "Singles 93-03 (CD1 - Virgin, 50999)".
  Such discs are grouped by their parent folder, the album title without the marker, and the album artist (spaces,
  case and a leading "The" ignored), so another artist's album of the same title stays apart, and two editions in
  their own folders stay two albums. The disc number comes from the marker first: discs ripped one at a time are
  often all tagged "disc 1". "Vol. 4", catalog numbers such as "ZENCD160E" and "XLCD" are not discs.
- A library whose files did not change is regrouped once after this upgrade: `scanner.GROUPING_VERSION` is kept in
  `library.db` (`PRAGMA user_version`); a scan regroups when it differs. Bump it when the grouping rules change.
- The album keeps a real folder (the first disc's) for its art and path; the other discs' folders are searched for art
  as before.
- The owner's data follows a merge: tags, likes, plays and a cover the owner picked move to the new album key.
  Online lookups that found something move too; misses and automatic cover picks are dropped, so the merged album is
  looked up again under its clean title.
- Box sets made of several albums (Headz II Part A and B, Ninja Tune XX) are not grouped: nothing in the files says
  they belong together. Each of their parts gets its discs merged.
- Covers: the automatic pick tries Apple first, then MusicBrainz, then Deezer. A re-sync from the UI
  (`POST /api/scan`) also retries albums where nothing was found before (normally retried after 30 days). A cover
  the owner removed is never looked for again.

## Changes
- `server/scanner.py`: `strip_disc`, `album_group`, `DISC_SUFFIX`, `DISC_IN_NAME`, `_artist_key`; `rebuild_albums`
  groups discs, numbers them, and moves the owner's data of changed keys.
- `server/userdata.py`: `move_album_keys`.
- `server/covers.py`: Apple first; `request_retry`, `albums_without_cover(retry)`.
- `server/handler.py`: `POST /api/scan` asks for the cover retry.

## Verification
- `tests/test_tags.py`: disc markers in names (and what is not a disc), grouping of folders and titles.
- `tests/test_multidisc.py` (new): a real scan of split discs (sibling folders all tagged disc 1, disc titles in one
  folder) gives one album with discs 1 and 2; volumes stay separate; tags, likes, plays and the owner's cover follow
  a merge, a lookup miss is dropped.
- `tests/test_multidisc.py`: an unchanged library is regrouped once after an upgrade, not at every scan.
- `tests/test_covers.py`: Apple first; a re-sync retries "nothing found" but not a removed cover.
- Dry run on a copy of the real library: 1338 albums become 1312 (26 multi-disc releases merged), no tag left on a
  missing album.

## Files modified
- `server/scanner.py`, `server/userdata.py`, `server/covers.py`, `server/handler.py`
- `tests/test_tags.py`, `tests/test_multidisc.py`, `tests/test_covers.py`
