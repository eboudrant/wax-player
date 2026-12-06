# Compilations no longer matched to another artist's album of the same name

## Intent

Prompt summary: "issue when matching album metadata, this one is linked to another album artist" (a "Various Artists"
album, "On The Way Home" from "fabric presents Laurent Garnier - On The Way Home", showed Buffalo Springfield's 1992
album of the same name).

## Design

- For a compilation (album artist empty or "Various Artists"), MusicBrainz was searched by title alone and any release
  group with a close title was accepted: whoever made it.
- Now a compilation only matches a release group credited to Various Artists (searched with `arid:` so other albums
  of that name do not crowd it out), or one credited to an artist the album's folder names: the folder
  "fabric presents Laurent Garnier - On The Way Home" finds Laurent Garnier's mix, titled
  "Fabric Presents Laurent Garnier: On the Way Home". The folder name is compared too, underscores read as spaces.
  The artist the folder names wins over a Various Artists series volume; the album's year (or a year in the folder
  name) picks between several compilations sharing a title.
- Albums with an artist are matched as before.
- Results now carry a match version. Compilations found by the old matching are looked up once more by the
  background pass; a wrong match becomes the right one or "not found".
- When a lookup changes the release, a cover picked automatically from the old release is dropped and the cover pass
  looks again. A cover the owner chose stays.
- Dry run over the 44 compilations of the owner's library: 27 keep their match, the rest are corrected or dropped
  (the fabric mixes now find Laurent Garnier, "Artificial Intelligence" the 1992 Warp compilation, "Foundations" 2021).

## Changes

- `server/metadata.py`: `find_release_group(title, artist, folder, year)`, `MATCH_VERSION`, `albums_to_fetch`
  includes compilations matched by an older version, `enrich` passes folder and year and drops a stale automatic cover.
- `server/covers.py`: `forget_auto_musicbrainz()`; the cover picker's MusicBrainz search passes the folder.

## Verification

- `tests/test_metadata.py`: compilation not matched to another artist's album, found through the DJ named in the
  folder, year picks between same-titled compilations, older matches looked up again, automatic cover dropped on a
  new match (the owner's choice kept).
- Live MusicBrainz checks of the albums above. `ruff`, unittest (108), bandit.

## Files modified

- `server/metadata.py`, `server/covers.py`, `tests/test_metadata.py`
