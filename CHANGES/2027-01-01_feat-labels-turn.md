# The open connection says when record labels were found

## Intent
Prompts summary: how far the search for record labels is changes in the background, and nothing told it. A client that shows it stood still, or had to ask on a timer.

## Design
- `labels_turn` in `/api/player`, and so in `/api/events`: another number when labels were found or the search for them began. At its beginning, once a minute
  at most while it goes on, and always at its end: a search for a whole library takes an hour or more, and one word for each album would be far too many.
- A number of its own: with another `library_turn` every client would read all the albums again.
- It is counted in memory where the search goes on, and made with the key of this start like the others. No table is read.
- An addition to the API only. The page and clients that do not know it go on as before.

## Changes
- `labels.progress`, `news._labels_turn`. `shared/` and the demo know the field.

## Verification
- `tests/test_news.py`: a search of twenty minutes looked at four times a second says twenty words and one for its end, a short one that nobody saw, a look in the middle
  of a change, and the albums' number stays. `tests/test_labels.py`: a real pass over a pretend MusicBrainz counts its beginning, its albums and its end.

## Files modified
`server/labels.py`, `server/news.py`, `server/hello.py`, `shared/`, `demo/fake-api.js`, `CLAUDE.md`, `tests/test_news.py`, `tests/test_labels.py`, `tests/test_door.py`
