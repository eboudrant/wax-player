# An episode of a podcast can be liked, and the page says what its file is

## Intent
Asked for by the owner: a like for episodes, as for tracks, and the sound quality of an episode on the page. Decided with a drawing.

## Design
- A like is each profile's own and stands beside the places in episodes: `u.podcast_likes`, by the episode's number. A podcast's row, and a liked episode, stay as long as somebody's
  like can come back, so the number does. A like goes as the places do: 30 days after its profile stopped following the podcast.
- Who follows the podcast can like its episodes. Taking a like back works for whoever has it.
- `POST /api/like` and the line `like` of the outbox take the kind `episode`; other pages of the same person hear of it as of any like.
- Nothing about a like is told to anybody else. From outside each person has their own ones.
- In the page: the heart in the bar and in Now Playing, "Like" in the three dots, a red heart on the row of a liked one, and "Liked" on the Podcasts tab, with those of all podcasts.
- "MP3 128 kbit/s" stands where an album has its format, and in "About this episode". Not known yet: nothing.

## Changes
- `server/podcasts.py`: the table, `like`, `like_at`, `liked`, `likes`; the clean-up spares what is liked.
- `userdata.set_like`, `outbox.py`, `player.py`, `profiles.py`, `hello.py` (`episode_likes`), `door.py`, `handler.py` (`GET /api/podcasts/liked`).
- `static/js/podcasts.js`, `album.js`, `library.js`, `player.js`, `nowplaying.js`, `styles.css`; the demo and `shared/` know it too.

## Verification
- `tests/test_episode_likes.py`: who may like, two people, 30 days and back, off and on, the outbox, the other pages, the order of the list.
- `tests/test_outside.py`, `tests/demo.test.js`, a page test with a picture; looked at on a phone's size and a desktop's.
- Not tried: a real device.

## Files modified
See Changes; also `CLAUDE.md` and `shared/README.md`.
