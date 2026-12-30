# Podcasts in the page

## Intent
The last step to podcasts on the server: people can use them. A tab in the Library, a podcast's page with its episodes, adding one from a link, and a player
that fits an episode.

Prompts summary: podcasts: paste a link, see the episodes, play, go on where one stopped, played or not. No search and no notifications yet. The drawing was
approved before; 30 seconds back and forward are part of it.

## Design
- The tab stands after "Playlists". On top "Go on", with the episode begun last; then the podcasts, with how many episodes are new.
- "Add a podcast" takes the link of its page or of its feed, and shows what was found before anything is added. It is there at home only.
- A podcast's page has one large button (go on, or the newest), its episodes with the newest first, and "All" or "New". A tap on an episode plays it from where
  this person stopped.
- While an episode plays, 30 seconds back and forward stand where previous and next are; shuffle, repeat and the heart go away. The bar is plain, and the
  right time says what is left. There are no meters: the server keeps nothing of an episode, so
  there are no levels. Whoever has the big meters sees the cover meanwhile. An episode's title has two lines.
- Titles and notes are a stranger's words: plain text, and a link says where it really leads.

## Changes
- `static/js/podcasts.js` (new), the tab, the page and two dialogs in `index.html`, styles from tokens only.
- The queue, the sleep timer ("this episode"), the shortcuts menu, the keys of the system's media controls and the question before a sleeping device wakes
  know episodes.
- `"podcasts"` in what `/api/hello` says the server can do; `/api/podcasts` in `shared/api.json` with examples.
- A look for new episodes that somebody asks for begins at once, and goes on until each podcast that is due was read.
- The demo has four invented podcasts, and a fifth to add.
- The component lab shows an episode's row, "Go on" and the 30-second buttons.

## Verification
- `node --test tests/*.test.js`, `python3 tools/run_tests.py podcast hello shared`, page tests with pictures ("podcasts").
- Not tried with a real podcast, a real device or a real phone.

## Files modified
`static/js/podcasts.js`, `static/index.html`, `static/styles.css`, `static/js/{album,asleep,browse,browser-player,library,nowplaying,player,profiles,router,shortcuts,sleep,waveform}.js`,
`static/lab/components.html`, `server/hello.py`, `server/podcasts.py`, `demo/`, `shared/`, `tests/`, `docs/using.md`, `docs/configuration.md`, `skills/set-up-wax-player/SKILL.md`, `CLAUDE.md`
