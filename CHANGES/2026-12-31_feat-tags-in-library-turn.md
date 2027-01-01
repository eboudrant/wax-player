# A tag is told to the other devices

## Intent
A client reads the list of albums again when `library_turn` is another number. The list has the albums' tags too, and nothing told of them: a tag given on
one device stayed unseen on another.

## Design
Each tag that is added or taken away counts into `library_turn`, by hand or told later (`POST /api/outbox`), and is told at once. Likes are told by
themselves (`likes`). The loudness of an album, which comes by itself in the background, is not told.

## Changes
- `server/userdata.py`: `tags_count`; `server/news.py`.
- `shared/README.md`: this, and that the `n` of `likes` only goes up.

## Verification
- `tests/test_news.py`.

## Files modified
- `server/userdata.py`, `server/news.py`, `shared/README.md`, `demo/fake-api.js`, `tests/test_news.py`
