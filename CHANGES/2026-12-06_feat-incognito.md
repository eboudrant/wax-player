# feat: incognito mode

**Date:** 2026-12-06
**Type:** Feature

## Intent

Play something without it ending up in the history, the play counts or the statistics (music for guests, a sleep
playlist, a test).

### Prompts summary

1. Suggested an incognito mode, a toggle in the top bar or under a menu.

## Design

- **Server** (`server/player.py`): `incognito` is kept in `settings.json`, so it survives a restart, and is part of
  the player state. While it is on, the listen counter records nothing: no history row, no play, so no resume point
  and nothing in the statistics. Turning it on closes the current listen where it is (what was heard before stays,
  as stopped). The track playing when it is turned off is not recorded either (it would start part way); the next one
  is. `POST /api/player/incognito {"on": true|false}`.
- **Top bar**: an incognito icon next to the device. While on it is a lit pill with the word Incognito (the icon only
  on a phone), so it is hard to forget; a toast says what it does. The History tab says it at the top too.
- **Demo**: the same switch in `demo/fake-api.js`.

## Changes

- `server/player.py`: `incognito`, `_quiet_entry`, `set_incognito()`, the state field; `server/handler.py`: the command.
- `static/index.html`, `static/js/player.js` (`toggleIncognito`, `_applyIncognito`), `static/js/history.js`,
  `static/styles.css`.
- `demo/fake-api.js`, `demo/fake-data.js` (player state field).
- Tests: `test_13_incognito_records_nothing`, an incognito test in `tests/demo.test.js`, screenshot `incognito.png`
  (the other screenshots with the top bar changed for the new icon).
- README features.

## Verification

- Unit tests (134), ruff, bandit, `node --test tests/demo.test.js` (10), screenshot tests updated and looked at
  (desktop and mobile).
- Not tried on the Evo yet: needs the live server restarted.

## Files modified

- `server/player.py`, `server/handler.py`
- `static/index.html`, `static/js/player.js`, `static/js/history.js`, `static/styles.css`
- `demo/fake-api.js`, `demo/fake-data.js`
- `tests/test_history.py`, `tests/demo.test.js`, `tests/screenshots/views.spec.js`, `tests/screenshots/{desktop,mobile}/*.png`
- `README.md`
