# feat: the discs of a set as one disc (the server's part)

## Intent

A folder of singles, each file tagged with the single it came from, shows as many albums of one track. Grouped, they were as many discs of one track.

Prompts summary: "in the group disc could we have a way to flatten/merge the discs in 1 disc, maybe we'll need a way to set the track number too." The owner
approved the drawings, one volume level for the whole album, and its new name in History and Stats. This is the server; the page follows in a change of its own.

## Design

- A set made one disc is a set as before with one thing more: a list of its files with a number each, 1 to n (`u.album_set_tracks`). The files, their tags and all that
  the owner gave a track or an album stay where they are. Ungrouping takes the layer away, and Undo brings it back with its numbers.
- The order it begins with: the numbers in the files' names, else disc and track number of the tags, each only when every track has one and none is there twice,
  else album after album as chosen.
- One album alone can be made one disc when it has several.
- One level for the whole: worked out from the levels of the albums inside, by length. Nothing is measured again.
- Made one disc, or taken apart, while it plays: the volume stays as it is until the next album.
- The disc of a track is the one its page shows (folder, title, tag or a box set), not the tag alone.
- A file that is away keeps its number, until its album is taken out of the set. One that came since goes to the end. Renamed files keep theirs.
- The API only gets additions (`"one_disc"` in `can`). A client that says nothing of it leaves such a set as it is.
- An older server on the same data shows a set of discs in the order they were chosen, and deletes nothing of this.

## Changes

- `albumsets.py`: the numbers, `merged`, `order_from` and `tracks` in the draft, `alone` for one album, saving them.
- `scanner.py`: the numbers laid over the albums (`tracks.set_no`). All albums are worked out once after the update, no file is read again.
- `loudness.py`, `player.py`: one level. `history.py`, `userdata.py`, `listenstats.py`: the album's name, and "start to finish" for the whole of it.
- `moved.py`, `spelling.py`, `userdata.py`: the numbers follow renamed files.

## Verification

- `tests/test_albumsets.py` (orders, by hand and back, older clients, one album, files gone, new and renamed, the level, History and Stats, and that working out
  only these albums says the same as the whole library), `tests/test_moved.py`, `tests/test_spelling.py`, `tests/test_shared.py`.
- Tried with real servers on invented music: this version, then 26.33.0 on the same data, then this version again; and a backup brought back.

## Files modified

- `server/albumsets.py`, `server/covers.py`, `server/database.py`, `server/handler.py`, `server/hello.py`, `server/history.py`, `server/listenstats.py`, `server/loudness.py`,
  `server/levelling.py`, `server/moved.py`, `server/player.py`, `server/playlists.py`, `server/scanner.py`, `server/spelling.py`, `server/userdata.py`
- `shared/api.json`, `shared/README.md`, `shared/cases/one-disc.json`, `CLAUDE.md`, and the tests above
