# feat: edit an album's details

## Intent
Correct an album's title, artist, year, genres and cover in the app, without touching the music files.

Prompts summary:
- "send an agent to be able to edit album metadata, ex change artist, title, artwork, etc..."
- "I like what Roon did for this feature"
- The design plan with a form to try first; then "Build step 1"

This is step 1: one album at a time. Several albums at once, then track titles and the choice of the MusicBrainz match, come
later.

## Design
- **Three layers, as in Roon**: what the owner writes, the files' tags, and what MusicBrainz says. The files stay the default;
  MusicBrainz is offered field by field. A field that is not what the files say is marked, and goes back with one tap.
- **The music files are never written.** A correction is a row of `u.album_edits` in user.db, so it goes with a backup.
- **Nothing the owner has is lost.** An album's key is its folder and the title in its tags, and never comes from a
  correction. Likes, tags, plays, history, loudness, covers and sets stay where they are when an album is corrected,
  scanned, corrected again and undone. A key that changes (retagged files, accents spelled another way) takes the
  correction along, as it takes the likes.
- **A layer over the scanner's grouping**, like the sets: the tracks are grouped by their tags, then the corrections are laid
  over the result. The tag columns are kept and the names to show are beside them: a place that forgets to read them shows
  an old name, it cannot move an album.
- **Tracks**: a track by the album's artist follows the new name. Guests and the artists of a compilation keep theirs.
- **Everywhere**: wall, artist and genre pages, sorting, search, player, queue, statistics and history. The stored listens are
  not rewritten: a track in the library shows the names it has now.
- **Two spellings of one artist**: the form suggests the artists of the library, and says when another spelling has albums.
- **Two albums by one name** stay two; the form says so and offers to group them.
- **A set** keeps its form (Edit set), which has genres now.
- **Looked up again**: with another title or artist, the album's info, its Discogs link and a missing cover are looked for in
  the background. A cover the owner chose stays.
- **A picture of one's own** in the cover picker: JPEG, PNG or WebP, 15 MB and 60 megapixels at most. The server checks how the
  file starts and lets ffmpeg read it as that format only. Only the thumbnails are kept, without the photo's location.
- **Who may edit**: whoever can open the app, as for likes, tags, covers and sets. Every correction can be undone.

## Changes
- `server/albumedits.py` (new), `GET` and `POST /api/albums/<id>/details`, `POST /api/albums/<id>/cover/upload`.
- `server/scanner.py` lays the corrections; `server/database.py`: `tracks.edit_*`, `albums.file_values`, the search table
  reads what is shown. Libraries made by earlier versions are brought up to date when they are opened.
- Searching an artist's name (their own tracks first) goes by the corrected name.
- `server/metadata.py` keeps MusicBrainz's title and artist, and looks a corrected album up before the others.
- `static/js/albumedit.js` (new): the form, opened by Edit on an album's page.
- Demo site, showcase, README, CLAUDE.md.

## Verification
- `tests/test_albumedits.py`: correct, scan, correct again, undo, with every table of the owner's compared; files tagged again;
  a backup opened with a new library; accents; sets; search, lists, statistics and history; a library from an earlier
  version; refused input and pictures; the API.
- On a copy of a real library (1,271 albums): 60 albums corrected and undone, then the albums, the owner's data and the
  statistics identical to before. One correction takes 0.7 s.
- With invented files and the real MusicBrainz: an album with a bad title was corrected, then its info, year, genres and cover
  were found. A picture was uploaded, the corrections undone, and the files' checksums were unchanged.
- A rotated phone photo with a location in it: upright and without the location, with the ffmpeg of the Docker image too.

## Limits
- The streamer's own screen shows the new names from the next track it is sent: a next track it already has is not sent
  again, as some devices would play it twice.
- A renamed folder leaves the corrections behind, as it does the likes, tags and plays today.

## Files modified
- `server/`: `albumedits.py` (new), `scanner.py`, `database.py`, `albumsets.py`, `metadata.py`, `covers.py`, `art.py`, `handler.py`,
  `history.py`, `userdata.py`, `listenstats.py`, `libstats.py`, `player.py`, `spelling.py`
- `static/`: `js/albumedit.js` (new), `js/album.js`, `js/albumsets.js`, `js/covers.js`, `js/init.js`, `index.html`, `styles.css`,
  `lab/components.html`
- `demo/fake-api.js`, `tests/`, `README.md`, `CLAUDE.md`
