# An album's track titles from MusicBrainz, by hand

## Intent
Some files have a wrong or an empty title in their tags. Prompts summary: "For this album could we propose a re-match option that would try to match the
album online?"; the drawing was shown first and said yes to.

## Design
- Edit album > Find the track titles online: the editions of the album, those with the most tracks that are as long first; editions with the very same
  titles are one line. One is picked, old and new titles stand side by side, and what is ticked is used. A track whose length does not fit is not ticked at first.
- Nothing runs by itself. One request for an album that is matched already, two or three for another one. Sent are its title, artist and number of tracks,
  or its number at MusicBrainz. The lengths are compared here. From outside the door stays closed for it.
- Music files are never written. A kept title is a row by the track's path (`u.track_edits`), laid over the tag at each rebuild as `tracks.edit_title`. The tag column
  stays as read: albums, copies and renamed files are compared by it, so nothing that was liked, tagged or played moves.
- It goes along with a renamed folder or file and with another spelling of accents. Undo right after it, and "Back to the files' titles" later.
- What is shown is read through `database.TITLE`. History and Stats show the corrected title for earlier listens too, and for a track that is still there the title
  that the library has now, as they did for its artist.
- The page sends which tracks, never a title: the server takes the titles from its own answer, kept in memory for half an hour.

## Changes
- `server/tracktitles.py`, `POST /api/albums/<id>/titles/find`, `POST /api/albums/<id>/titles`, `titles_edited` in an album's answer.
- `static/js/albumtitles.js`, the window `#titles-modal`, a line in the form Edit album. The demo has invented editions.

## Verification
- `tests/test_tracktitles.py`, `tests/screenshots/views.spec.js` ("Track titles online"), and MusicBrainz itself asked with a well-known album.

## Files modified
- `server/`: `tracktitles.py`, `database.py`, `scanner.py`, `handler.py`, `admins.py`, `moved.py`, `spelling.py`, `userdata.py`, `history.py`, `listenstats.py`, `libstats.py`,
  `playlists.py`, `albumsets.py`, `otherserver.py`, `metadata.py`
- `static/`: `index.html`, `styles.css`, `js/albumtitles.js`, `js/albumedit.js`; `demo/fake-api.js`, `shared/`, tests, `CLAUDE.md`
